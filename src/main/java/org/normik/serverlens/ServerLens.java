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

package org.normik.serverlens;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.normik.serverlens.logic.DirectConnectLogic;

import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class ServerLens {

    public static final String MOD_ID = "serverlens";

    private static final Logger LOGGER = LogManager.getLogger(ServerLens.class);
    private static final long PING_DEBOUNCE_MS = 120L;
    private static final String SCHEDULER_THREAD_NAME = "ServerLens-Scheduler";
    private static final boolean DEBUG_MODE = Boolean.getBoolean("serverlens.debug");
    private static final ScheduledExecutorService PING_SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, SCHEDULER_THREAD_NAME);
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicLong PING_REQUEST_ID = new AtomicLong();
    private static final Object PING_LOCK = new Object();

    private static ScheduledFuture<?> pendingDebounce;
    private static DirectConnectLogic.PingHandle activePing;

    private ServerLens() {
    }

    public static void init() {
        DirectConnectLogic.warmUpAsync(isUseNativeTransport());
        LOGGER.info("ServerLens initialized");
    }

    public static void shutdown() {
        cancelPendingPing();
        PING_SCHEDULER.shutdownNow();
        DirectConnectLogic.shutdown();
    }

    public static Optional<DirectConnectLogic.PingResult> getCachedResult(String address) {
        return DirectConnectLogic.getCachedResult(address);
    }

    public static void requestPing(String address, boolean immediate) {
        if (address == null || address.trim().isEmpty() || !DirectConnectLogic.isValidAddress(address)) {
            cancelPendingPing();
            return;
        }

        long requestId = PING_REQUEST_ID.incrementAndGet();
        synchronized (PING_LOCK) {
            cancelLocked();
            if (immediate) {
                startPingLocked(requestId, address);
            } else {
                pendingDebounce = PING_SCHEDULER.schedule(
                        () -> startDebouncedPing(requestId, address),
                        PING_DEBOUNCE_MS,
                        TimeUnit.MILLISECONDS
                );
            }
        }
    }

    public static void cancelPendingPing() {
        PING_REQUEST_ID.incrementAndGet();
        synchronized (PING_LOCK) {
            cancelLocked();
        }
    }

    public static boolean isDebugMode() {
        return DEBUG_MODE;
    }

    private static void startDebouncedPing(long requestId, String address) {
        synchronized (PING_LOCK) {
            if (requestId != PING_REQUEST_ID.get()) {
                return;
            }
            pendingDebounce = null;
            startPingLocked(requestId, address);
        }
    }

    private static void startPingLocked(long requestId, String address) {
        boolean useNativeTransport = isUseNativeTransport();
        activePing = DirectConnectLogic.pingServerAsync(
                address,
                useNativeTransport,
                PING_SCHEDULER,
                result -> handlePingResult(requestId, result)
        );
    }

    private static void cancelLocked() {
        if (pendingDebounce != null) {
            pendingDebounce.cancel(false);
            pendingDebounce = null;
        }
        if (activePing != null) {
            activePing.cancel();
            activePing = null;
        }
    }

    private static boolean isUseNativeTransport() {
        Minecraft client = Minecraft.getInstance();
        return client == null || client.options == null || client.options.useNativeTransport();
    }

    private static void handlePingResult(long requestId, DirectConnectLogic.PingResult result) {
        if (requestId != PING_REQUEST_ID.get()) {
            return;
        }

        if (DEBUG_MODE) {
            logPingResult(result);
        }

        Minecraft client = Minecraft.getInstance();
        client.execute(() -> updateCurrentScreen(client, requestId, result));
    }

    private static void updateCurrentScreen(Minecraft client, long requestId, DirectConnectLogic.PingResult result) {
        if (requestId != PING_REQUEST_ID.get()) {
            return;
        }

        Screen screen = client.screen;
        if (screen instanceof ServerDataUpdater) {
            ServerDataUpdater updater = (ServerDataUpdater) screen;
            updater.updateServerData(
                    result.name(),
                    result.motd(),
                    result.playerCount(),
                    result.ping(),
                    result.state()
            );
            updater.updateFavicon(result.faviconBytes());
        }
    }

    private static void logPingResult(DirectConnectLogic.PingResult result) {
        LOGGER.debug(
                "Server ping result: motd={}, players={}, ping={}, version={}, state={}, final={}",
                result.motd().getString(),
                !result.playerCount().isEmpty() ? result.playerCount() : "0/0",
                result.ping(),
                result.version().getString(),
                result.state(),
                result.finalResult()
        );
    }
}
