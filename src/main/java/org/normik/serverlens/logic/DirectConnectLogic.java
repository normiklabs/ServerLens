/*
 * Copyright 2026 The normik Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.normik.serverlens.logic;

import com.google.common.net.InetAddresses;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelException;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.timeout.ReadTimeoutHandler;
import net.minecraft.SharedConstants;
import net.minecraft.Util;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerRedirectHandler;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.status.ClientStatusPacketListener;
import net.minecraft.network.protocol.status.ClientboundPongResponsePacket;
import net.minecraft.network.protocol.status.ClientboundStatusResponsePacket;
import net.minecraft.network.protocol.status.ServerStatus;
import net.minecraft.network.protocol.status.ServerboundPingRequestPacket;
import net.minecraft.network.protocol.status.ServerboundStatusRequestPacket;
import org.normik.serverlens.ServerDataUpdater.PingState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

public final class DirectConnectLogic {

    private static final Logger LOGGER = LoggerFactory.getLogger(DirectConnectLogic.class);
    private static final int DEFAULT_MINECRAFT_PORT = 25565;
    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final int READ_TIMEOUT_SECONDS = 4;
    private static final long OVERALL_TIMEOUT_MS = 5_000L;
    private static final long SRV_WAIT_CAP_MS = 350L;
    private static final long HAPPY_EYEBALLS_DELAY_MS = 200L;
    private static final int MAX_RACE_CANDIDATES = 2;
    private static final long DNS_CACHE_TTL_MS = 60_000L;
    private static final int MAX_DNS_CACHE_ENTRIES = 64;
    private static final long RESULT_CACHE_TTL_MS = 15_000L;
    private static final int MAX_RESULT_CACHE_ENTRIES = 32;
    private static final long UNKNOWN_PING = -1L;
    private static final int ERROR_COLOR = 0xFFFF0000;
    private static final String PLAYER_COUNT_SEPARATOR = "/";

    private static final Component CANNOT_RESOLVE_MESSAGE = new TranslatableComponent("multiplayer.status.cannot_resolve").withStyle(style -> style.withColor(ERROR_COLOR));
    private static final Component CANNOT_CONNECT_MESSAGE = new TranslatableComponent("multiplayer.status.cannot_connect").withStyle(style -> style.withColor(ERROR_COLOR));
    private static final Component FINISHED_MESSAGE = new TranslatableComponent("multiplayer.status.finished");
    private static final Component CANCELLED_MESSAGE = new TranslatableComponent("multiplayer.status.cancelled");
    private static final Component UNREQUESTED_MESSAGE = new TranslatableComponent("multiplayer.status.unrequested");

    private static final Function<ServerAddress, List<InetSocketAddress>> CACHED_MULTI_RESOLVER = DirectConnectLogic::resolveAllWithCache;
    private static final ConcurrentHashMap<String, CachedAddresses> DNS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CachedResult> RESULT_CACHE = new ConcurrentHashMap<>();
    private static final AtomicInteger DNS_THREAD_COUNTER = new AtomicInteger();
    private static final ExecutorService DNS_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "ServerLens-DNS-" + DNS_THREAD_COUNTER.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean WARMED_UP = new AtomicBoolean(false);

    private static final class ResolverHolders {
        private static final AddressCheck ADDRESS_CHECK = AddressCheck.createFromService();
        private static final ServerRedirectHandler SRV_HANDLER = ServerRedirectHandler.createDnsSrvRedirectHandler();
    }

    private DirectConnectLogic() {
    }

    @FunctionalInterface
    public interface PingHandle {
        void cancel();
    }

    public record PingResult(
            String name,
            Component motd,
            String playerCount,
            long ping,
            PingState state,
            Component version,
            byte[] faviconBytes,
            boolean finalResult
    ) {
    }

    private record CachedAddresses(List<InetSocketAddress> addresses, long expiresAtMillis) {
    }

    private record CachedResult(PingResult result, long expiresAtMillis) {
    }

    /**
     * Pre-warms Netty transport, status protocol codecs, Mojang's AddressCheck blocklist,
     * and the JNDI SRV resolver off the client thread so the very first ping has zero cold-start lag.
     */
    public static void warmUpAsync(boolean useNativeTransport) {
        if (!WARMED_UP.compareAndSet(false, true)) {
            return;
        }
        DNS_EXECUTOR.execute(() -> {
            try {
                getEventLoopGroup(useNativeTransport);
                if (ConnectionProtocol.STATUS == null) {
                    return;
                }
                var unusedCheck = ResolverHolders.ADDRESS_CHECK;
                var unusedSrv = ResolverHolders.SRV_HANDLER;
                if (unusedCheck == null || unusedSrv == null) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public static Optional<PingResult> getCachedResult(String address) {
        if (address == null || address.isBlank()) {
            return Optional.empty();
        }
        String key = normalizeCacheKey(address);
        CachedResult cached = RESULT_CACHE.get(key);
        if (cached == null) {
            return Optional.empty();
        }
        if (cached.expiresAtMillis() <= System.currentTimeMillis()) {
            RESULT_CACHE.remove(key, cached);
            return Optional.empty();
        }
        return Optional.of(cached.result());
    }

    public static PingHandle pingServerAsync(
            String address,
            boolean useNativeTransport,
            ScheduledExecutorService timeoutScheduler,
            Consumer<PingResult> callback
    ) {
        return pingServerAsyncMulti(
                address,
                useNativeTransport,
                timeoutScheduler,
                CACHED_MULTI_RESOLVER,
                SharedConstants.getProtocolVersion(),
                OVERALL_TIMEOUT_MS,
                result -> {
                    cacheIfSuccessful(address, result);
                    callback.accept(result);
                }
        );
    }

    public static PingHandle pingServerAsync(
            String address,
            boolean useNativeTransport,
            ScheduledExecutorService timeoutScheduler,
            Function<ServerAddress, Optional<InetSocketAddress>> addressResolver,
            int expectedProtocolVersion,
            long overallTimeoutMs,
            Consumer<PingResult> callback
    ) {
        Function<ServerAddress, List<InetSocketAddress>> multiResolver =
                raw -> addressResolver.apply(raw).map(List::of).orElse(List.of());
        return pingServerAsyncMulti(
                address,
                useNativeTransport,
                timeoutScheduler,
                multiResolver,
                expectedProtocolVersion,
                overallTimeoutMs,
                callback
        );
    }

    public static PingHandle pingServerAsyncMulti(
            String address,
            boolean useNativeTransport,
            ScheduledExecutorService timeoutScheduler,
            Function<ServerAddress, List<InetSocketAddress>> addressResolver,
            int expectedProtocolVersion,
            long overallTimeoutMs,
            Consumer<PingResult> callback
    ) {
        ServerAddress rawAddress = ServerAddress.parseString(address);
        if (!ServerAddress.isValidAddress(address)) {
            callback.accept(unreachableResult(address, CANNOT_RESOLVE_MESSAGE));
            return () -> {
            };
        }

        PingSession session = new PingSession(
                address,
                rawAddress,
                useNativeTransport,
                timeoutScheduler,
                expectedProtocolVersion,
                addressResolver == CACHED_MULTI_RESOLVER,
                callback
        );

        session.start(addressResolver, overallTimeoutMs);
        return session::cancel;
    }

    private static EventLoopGroup getEventLoopGroup(boolean useNativeTransport) {
        if (Epoll.isAvailable() && useNativeTransport) {
            return Connection.NETWORK_EPOLL_WORKER_GROUP.get();
        }
        return Connection.NETWORK_WORKER_GROUP.get();
    }

    private static Class<? extends Channel> getChannelClass(boolean useNativeTransport) {
        if (Epoll.isAvailable() && useNativeTransport) {
            return EpollSocketChannel.class;
        }
        return NioSocketChannel.class;
    }

    public static void clearCaches() {
        DNS_CACHE.clear();
        RESULT_CACHE.clear();
    }

    public static void shutdown() {
        clearCaches();
        DNS_EXECUTOR.shutdownNow();
    }

    private static String normalizeCacheKey(String address) {
        return address.trim().toLowerCase(Locale.ROOT);
    }

    private static String dnsCacheKey(ServerAddress rawAddress) {
        return rawAddress.getHost().toLowerCase(Locale.ROOT) + ":" + rawAddress.getPort();
    }

    private static void cacheIfSuccessful(String address, PingResult result) {
        if (result.state() != PingState.SUCCESSFUL && result.state() != PingState.INCOMPATIBLE) {
            return;
        }
        long now = System.currentTimeMillis();
        if (RESULT_CACHE.size() >= MAX_RESULT_CACHE_ENTRIES) {
            RESULT_CACHE.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= now);
            if (RESULT_CACHE.size() >= MAX_RESULT_CACHE_ENTRIES) {
                RESULT_CACHE.clear();
            }
        }
        RESULT_CACHE.put(normalizeCacheKey(address), new CachedResult(result, now + RESULT_CACHE_TTL_MS));
    }

    private static List<InetSocketAddress> resolveAllWithCache(ServerAddress rawAddress) {
        String cacheKey = dnsCacheKey(rawAddress);
        long now = System.currentTimeMillis();
        CachedAddresses cached = DNS_CACHE.get(cacheKey);
        if (cached != null) {
            if (cached.expiresAtMillis() > now) {
                return cached.addresses();
            }
            DNS_CACHE.remove(cacheKey, cached);
        }

        List<InetSocketAddress> resolved = resolveAllParallel(rawAddress);
        if (!resolved.isEmpty()) {
            cacheResolvedAddresses(cacheKey, resolved, now);
        }
        return resolved;
    }

    private static List<InetSocketAddress> resolveAllParallel(ServerAddress rawAddress) {
        if (!ResolverHolders.ADDRESS_CHECK.isAllowed(rawAddress)) {
            return List.of();
        }

        String host = rawAddress.getHost();
        int port = rawAddress.getPort();

        // Numeric IP literals never have DNS SRV records and don't need system DNS lookup.
        if (InetAddresses.isInetAddress(host)) {
            InetSocketAddress socketAddress = new InetSocketAddress(InetAddresses.forString(host), port);
            return isAllowedSocket(socketAddress) ? List.of(socketAddress) : List.of();
        }

        // Custom ports never use _minecraft._tcp SRV redirects.
        if (port != DEFAULT_MINECRAFT_PORT) {
            return resolveHostAddresses(host, port);
        }

        // Run A/AAAA and SRV lookups in parallel; cap SRV wait once A/AAAA succeeds.
        CompletableFuture<List<InetSocketAddress>> directFuture =
                CompletableFuture.supplyAsync(() -> resolveHostAddresses(host, port), DNS_EXECUTOR);
        CompletableFuture<Optional<ServerAddress>> srvFuture =
                CompletableFuture.supplyAsync(() -> ResolverHolders.SRV_HANDLER.lookupRedirect(rawAddress), DNS_EXECUTOR);

        Optional<ServerAddress> srvTarget = Optional.empty();
        try {
            List<InetSocketAddress> directAddresses = directFuture.join();
            try {
                srvTarget = srvFuture.get(directAddresses.isEmpty() ? OVERALL_TIMEOUT_MS : SRV_WAIT_CAP_MS, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // SRV timed out or failed; fall back immediately to A/AAAA results.
            }

            if (srvTarget.isPresent()) {
                ServerAddress redirected = srvTarget.get();
                if (!ResolverHolders.ADDRESS_CHECK.isAllowed(redirected)) {
                    return List.of();
                }
                List<InetSocketAddress> redirectedAddresses = resolveHostAddresses(redirected.getHost(), redirected.getPort());
                if (!redirectedAddresses.isEmpty()) {
                    return redirectedAddresses;
                }
            }
            return directAddresses;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static List<InetSocketAddress> resolveHostAddresses(String host, int port) {
        try {
            InetAddress[] all = InetAddress.getAllByName(host);
            List<InetSocketAddress> ipv4 = new ArrayList<>(all.length);
            List<InetSocketAddress> ipv6 = new ArrayList<>(all.length);
            for (InetAddress inetAddress : all) {
                InetSocketAddress socketAddress = new InetSocketAddress(inetAddress, port);
                if (!isAllowedSocket(socketAddress)) {
                    continue;
                }
                if (inetAddress instanceof Inet4Address) {
                    ipv4.add(socketAddress);
                } else if (inetAddress instanceof Inet6Address) {
                    ipv6.add(socketAddress);
                }
            }
            // Interleave IPv4 & IPv6 (Happy Eyeballs) so dual-stack hosts with one broken family connect fast.
            List<InetSocketAddress> ordered = new ArrayList<>(ipv4.size() + ipv6.size());
            int max = Math.max(ipv4.size(), ipv6.size());
            for (int i = 0; i < max; i++) {
                if (i < ipv4.size()) {
                    ordered.add(ipv4.get(i));
                }
                if (i < ipv6.size()) {
                    ordered.add(ipv6.get(i));
                }
            }
            return List.copyOf(ordered);
        } catch (UnknownHostException e) {
            return List.of();
        }
    }

    private static boolean isAllowedSocket(InetSocketAddress socketAddress) {
        return ResolverHolders.ADDRESS_CHECK.isAllowed(ResolvedServerAddress.from(socketAddress));
    }

    private static void promoteWinningAddress(ServerAddress rawAddress, InetSocketAddress winner) {
        String key = dnsCacheKey(rawAddress);
        long now = System.currentTimeMillis();
        DNS_CACHE.computeIfPresent(key, (k, existing) -> {
            if (existing.addresses().isEmpty() || existing.addresses().get(0).equals(winner)) {
                return existing;
            }
            List<InetSocketAddress> reordered = new ArrayList<>(existing.addresses().size());
            reordered.add(winner);
            for (InetSocketAddress candidate : existing.addresses()) {
                if (!candidate.equals(winner)) {
                    reordered.add(candidate);
                }
            }
            return new CachedAddresses(List.copyOf(reordered), Math.max(existing.expiresAtMillis(), now + DNS_CACHE_TTL_MS));
        });
    }

    private static void cacheResolvedAddresses(String cacheKey, List<InetSocketAddress> addresses, long now) {
        if (DNS_CACHE.size() >= MAX_DNS_CACHE_ENTRIES) {
            DNS_CACHE.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= now);
            if (DNS_CACHE.size() >= MAX_DNS_CACHE_ENTRIES) {
                DNS_CACHE.clear();
            }
        }
        DNS_CACHE.put(cacheKey, new CachedAddresses(addresses, now + DNS_CACHE_TTL_MS));
    }

    private static Component sanitizeDescription(Component description) {
        return description != null ? description : TextComponent.EMPTY;
    }

    private static byte[] decodeFavicon(String favicon) {
        if (favicon == null || !favicon.startsWith("data:image/png;base64,")) {
            return null;
        }
        try {
            return Base64.getMimeDecoder().decode(favicon.substring("data:image/png;base64,".length()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static PingResult unreachableResult(String address, Component message) {
        return new PingResult(
                address,
                message,
                "",
                UNKNOWN_PING,
                PingState.UNREACHABLE,
                TextComponent.EMPTY,
                null,
                true
        );
    }

    private static final class PingSession {
        private final String displayAddress;
        private final ServerAddress rawAddress;
        private final boolean useNativeTransport;
        private final ScheduledExecutorService scheduler;
        private final int expectedProtocolVersion;
        private final boolean useDnsCache;
        private final Consumer<PingResult> callback;

        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean statusReceived = new AtomicBoolean(false);
        private final AtomicBoolean winnerSelected = new AtomicBoolean(false);
        private final AtomicReference<Connection> activeConnectionRef = new AtomicReference<>();
        private final AtomicReference<Channel> activeChannelRef = new AtomicReference<>();
        private final AtomicReference<ScheduledFuture<?>> timeoutFutureRef = new AtomicReference<>();
        private final AtomicReference<ScheduledFuture<?>> fallbackConnectFutureRef = new AtomicReference<>();
        private final AtomicReference<PingResult> statusSnapshotRef = new AtomicReference<>();
        private final List<ChannelFuture> pendingConnectFutures = new ArrayList<>(MAX_RACE_CANDIDATES);

        private volatile long connectRttMs = UNKNOWN_PING;
        private volatile long statusRequestSentAt;
        private volatile long pingStart;

        private PingSession(
                String displayAddress,
                ServerAddress rawAddress,
                boolean useNativeTransport,
                ScheduledExecutorService scheduler,
                int expectedProtocolVersion,
                boolean useDnsCache,
                Consumer<PingResult> callback
        ) {
            this.displayAddress = displayAddress;
            this.rawAddress = rawAddress;
            this.useNativeTransport = useNativeTransport;
            this.scheduler = scheduler;
            this.expectedProtocolVersion = expectedProtocolVersion;
            this.useDnsCache = useDnsCache;
            this.callback = callback;
        }

        private void start(
                Function<ServerAddress, List<InetSocketAddress>> addressResolver,
                long overallTimeoutMs
        ) {
            if (overallTimeoutMs > 0L) {
                timeoutFutureRef.set(scheduler.schedule(this::onTimeout, overallTimeoutMs, TimeUnit.MILLISECONDS));
            }

            if (useDnsCache) {
                CachedAddresses cached = DNS_CACHE.get(dnsCacheKey(rawAddress));
                if (cached != null && cached.expiresAtMillis() > System.currentTimeMillis() && !cached.addresses().isEmpty()) {
                    connectCandidatesAsync(cached.addresses());
                    return;
                }
            }

            DNS_EXECUTOR.execute(() -> {
                if (isTerminated()) {
                    return;
                }
                List<InetSocketAddress> resolved;
                try {
                    resolved = addressResolver.apply(rawAddress);
                } catch (RuntimeException e) {
                    if (!isTerminated()) {
                        completeWithFailure(CANNOT_RESOLVE_MESSAGE);
                    }
                    return;
                }

                if (isTerminated()) {
                    return;
                }

                if (resolved == null || resolved.isEmpty()) {
                    completeWithFailure(CANNOT_RESOLVE_MESSAGE);
                    return;
                }

                connectCandidatesAsync(resolved);
            });
        }

        private void connectCandidatesAsync(List<InetSocketAddress> candidates) {
            if (isTerminated()) {
                return;
            }
            int raceCount = Math.min(candidates.size(), MAX_RACE_CANDIDATES);
            AtomicInteger remainingFailures = new AtomicInteger(raceCount);

            if (raceCount == 1) {
                startCandidateConnect(candidates.get(0), remainingFailures, null);
                return;
            }

            // Happy Eyeballs: start candidate 0 immediately; launch candidate 1 after 200ms or immediately if candidate 0 fails.
            AtomicBoolean secondStarted = new AtomicBoolean(false);
            Runnable launchSecond = () -> {
                if (secondStarted.compareAndSet(false, true) && !isTerminated() && !winnerSelected.get()) {
                    startCandidateConnect(candidates.get(1), remainingFailures, null);
                }
            };

            ScheduledFuture<?> staggerFuture = scheduler.schedule(launchSecond, HAPPY_EYEBALLS_DELAY_MS, TimeUnit.MILLISECONDS);
            fallbackConnectFutureRef.set(staggerFuture);
            startCandidateConnect(candidates.get(0), remainingFailures, launchSecond);
        }

        private void startCandidateConnect(
                InetSocketAddress socketAddress,
                AtomicInteger remainingFailures,
                Runnable onEarlyFailure
        ) {
            if (isTerminated() || winnerSelected.get()) {
                return;
            }

            long attemptStartMs = Util.getMillis();
            Connection connection = new Connection(PacketFlow.CLIENTBOUND);

            Bootstrap bootstrap = new Bootstrap()
                    .group(getEventLoopGroup(useNativeTransport))
                    .channel(getChannelClass(useNativeTransport))
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MS)
                    .handler(new ChannelInitializer<>() {
                        @Override
                        protected void initChannel(Channel channel) {
                            try {
                                channel.config().setOption(ChannelOption.TCP_NODELAY, true);
                            } catch (ChannelException ignored) {
                            }
                            ChannelPipeline pipeline = channel.pipeline();
                            pipeline.addLast("timeout", new ReadTimeoutHandler(READ_TIMEOUT_SECONDS))
                                    .addLast("splitter", new Varint21FrameDecoder())
                                    .addLast("decoder", new PacketDecoder(PacketFlow.CLIENTBOUND))
                                    .addLast("prepender", new Varint21LengthFieldPrepender())
                                    .addLast("encoder", new PacketEncoder(PacketFlow.SERVERBOUND))
                                    .addLast("packet_handler", connection);
                            pipeline.addLast("serverlens_lifecycle", new ChannelInboundHandlerAdapter() {
                                @Override
                                public void channelActive(ChannelHandlerContext ctx) throws Exception {
                                    super.channelActive(ctx);
                                    Channel ch = ctx.channel();
                                    if (isTerminated() || !winnerSelected.compareAndSet(false, true)) {
                                        closeChannelQuietly(ch);
                                        return;
                                    }
                                    connectRttMs = Math.max(0L, Util.getMillis() - attemptStartMs);
                                    activeConnectionRef.set(connection);
                                    activeChannelRef.set(ch);
                                    cancelFallbackConnect();
                                    closeOtherPendingConnects(ch);
                                    if (useDnsCache) {
                                        promoteWinningAddress(rawAddress, socketAddress);
                                    }
                                    ch.closeFuture().addListener((ChannelFutureListener) closeFuture -> onChannelClosed());
                                    ch.eventLoop().execute(() -> sendStatusRequest(connection, ch, socketAddress));
                                }
                            });
                        }
                    });

            ChannelFuture connectFuture = bootstrap.connect(socketAddress.getAddress(), socketAddress.getPort());
            synchronized (pendingConnectFutures) {
                pendingConnectFutures.add(connectFuture);
            }

            if (isTerminated() || (winnerSelected.get() && activeConnectionRef.get() != connection)) {
                closeFutureOrChannel(connectFuture);
                return;
            }

            connectFuture.addListener((ChannelFutureListener) future -> {
                if (isTerminated()) {
                    closeFutureOrChannel(future);
                    return;
                }

                if (!future.isSuccess()) {
                    if (onEarlyFailure != null && !winnerSelected.get()) {
                        cancelFallbackConnect();
                        onEarlyFailure.run();
                    }
                    if (remainingFailures.decrementAndGet() <= 0 && !winnerSelected.get()) {
                        completeWithFailure(CANNOT_CONNECT_MESSAGE);
                    }
                }
            });
        }

        private void sendStatusRequest(Connection connection, Channel channel, InetSocketAddress socketAddress) {
            if (isTerminated()) {
                closeChannelQuietly(channel);
                return;
            }

            ClientStatusPacketListener listener = createStatusListener(connection);
            try {
                statusRequestSentAt = Util.getMillis();
                connection.setListener(listener);
                connection.send(new ClientIntentionPacket(
                        rawAddress.getHost(),
                        rawAddress.getPort(),
                        ConnectionProtocol.STATUS
                ));
                connection.send(new ServerboundStatusRequestPacket());
            } catch (RuntimeException e) {
                closeChannelQuietly(channel);
                completeWithFailure(CANNOT_CONNECT_MESSAGE);
            }
        }

        private ClientStatusPacketListener createStatusListener(Connection connection) {
            return new ClientStatusPacketListener() {
                private boolean receivedStatus;

                @Override
                public void handleStatusResponse(ClientboundStatusResponsePacket packet) {
                    if (isTerminated()) {
                        closeChannelQuietly(activeChannelRef.getAndSet(null));
                        return;
                    }
                    if (receivedStatus) {
                        closeChannelQuietly(activeChannelRef.getAndSet(null));
                        return;
                    }
                    receivedStatus = true;

                    ServerStatus status = packet.getStatus();
                    Component motd = sanitizeDescription(status.getDescription());

                    ServerStatus.Players players = status.getPlayers();
                    String playerCount = players != null
                            ? players.getNumPlayers() + PLAYER_COUNT_SEPARATOR + players.getMaxPlayers()
                            : "";

                    ServerStatus.Version version = status.getVersion();
                    Component versionName = version != null && version.getName() != null
                            ? new TextComponent(version.getName())
                            : new TranslatableComponent("multiplayer.status.old");
                    int protocol = version != null ? version.getProtocol() : 0;
                    PingState state = protocol == expectedProtocolVersion
                            ? PingState.SUCCESSFUL
                            : PingState.INCOMPATIBLE;

                    byte[] faviconBytes = decodeFavicon(status.getFavicon());

                    // Emit full preview immediately on RTT 2 using the measured TCP SYN-ACK RTT,
                    // then silently refine ping with the exact Minecraft pong RTT on RTT 3.
                    long initialPing = connectRttMs >= 0L ? connectRttMs : Math.max(0L, Util.getMillis() - statusRequestSentAt);
                    PingResult partial = new PingResult(
                            displayAddress,
                            motd,
                            playerCount,
                            initialPing,
                            state,
                            versionName,
                            faviconBytes,
                            false
                    );
                    statusSnapshotRef.set(partial);
                    statusReceived.set(true);

                    if (!isTerminated()) {
                        callback.accept(partial);
                    }

                    pingStart = Util.getMillis();
                    connection.send(new ServerboundPingRequestPacket(pingStart));
                }

                @Override
                public void handlePongResponse(ClientboundPongResponsePacket packet) {
                    long rtt = Math.max(0L, Util.getMillis() - pingStart);
                    closeChannelQuietly(activeChannelRef.getAndSet(null));
                    completeWithPong(rtt);
                }

                @Override
                public void onDisconnect(Component reason) {
                    onChannelClosed();
                }

                @Override
                public Connection getConnection() {
                    return connection;
                }
            };
        }

        private void onChannelClosed() {
            if (isTerminated()) {
                return;
            }
            if (statusReceived.get()) {
                long fallbackRtt = connectRttMs >= 0L ? connectRttMs : Math.max(0L, Util.getMillis() - statusRequestSentAt);
                completeWithPong(fallbackRtt);
            } else {
                completeWithFailure(CANNOT_CONNECT_MESSAGE);
            }
        }

        private void onTimeout() {
            if (finished.get() || cancelled.get()) {
                return;
            }
            cleanupResources();
            if (statusReceived.get()) {
                long fallbackRtt = connectRttMs >= 0L ? connectRttMs : Math.max(0L, Util.getMillis() - statusRequestSentAt);
                completeWithPong(fallbackRtt);
            } else {
                completeWithFailure(CANNOT_CONNECT_MESSAGE);
            }
        }

        private void completeWithPong(long pingMs) {
            if (!finished.compareAndSet(false, true) || cancelled.get()) {
                return;
            }
            cancelTimers();
            PingResult snapshot = statusSnapshotRef.get();
            if (snapshot != null) {
                callback.accept(new PingResult(
                        snapshot.name(),
                        snapshot.motd(),
                        snapshot.playerCount(),
                        pingMs,
                        snapshot.state(),
                        snapshot.version(),
                        snapshot.faviconBytes(),
                        true
                ));
            }
        }

        private void completeWithFailure(Component message) {
            if (!finished.compareAndSet(false, true) || cancelled.get()) {
                return;
            }
            cancelTimers();
            callback.accept(unreachableResult(displayAddress, message));
        }

        private void cancel() {
            if (!cancelled.compareAndSet(false, true)) {
                return;
            }
            finished.set(true);
            cancelTimers();
            cleanupResources();
        }

        private boolean isTerminated() {
            return cancelled.get() || finished.get();
        }

        private void cancelTimers() {
            ScheduledFuture<?> timeout = timeoutFutureRef.getAndSet(null);
            if (timeout != null) {
                timeout.cancel(false);
            }
            cancelFallbackConnect();
        }

        private void cancelFallbackConnect() {
            ScheduledFuture<?> fallback = fallbackConnectFutureRef.getAndSet(null);
            if (fallback != null) {
                fallback.cancel(false);
            }
        }

        private void closeOtherPendingConnects(Channel winningChannel) {
            synchronized (pendingConnectFutures) {
                for (ChannelFuture future : pendingConnectFutures) {
                    if (future.channel() != winningChannel) {
                        closeFutureOrChannel(future);
                    }
                }
            }
        }

        private void cleanupResources() {
            activeConnectionRef.set(null);
            closeChannelQuietly(activeChannelRef.getAndSet(null));
            synchronized (pendingConnectFutures) {
                for (ChannelFuture future : pendingConnectFutures) {
                    closeFutureOrChannel(future);
                }
                pendingConnectFutures.clear();
            }
        }

        private static void closeFutureOrChannel(ChannelFuture future) {
            if (!future.isDone()) {
                future.cancel(false);
            }
            closeChannelQuietly(future.channel());
        }

        private static void closeChannelQuietly(Channel channel) {
            if (channel != null && channel.isOpen()) {
                channel.close();
            }
        }
    }
}
