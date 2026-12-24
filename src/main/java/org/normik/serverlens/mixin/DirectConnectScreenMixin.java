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

package org.normik.serverlens.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.normik.serverlens.ServerDataUpdater;
import org.normik.serverlens.ServerDataUpdater.PingState;
import org.normik.serverlens.ServerLens;
import org.normik.serverlens.logic.DirectConnectLogic;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Mixin(DirectJoinServerScreen.class)
@Implements(@Interface(iface = ServerDataUpdater.class, prefix = "serverlensUpdater$"))
public abstract class DirectConnectScreenMixin extends Screen {

    @Unique
    private static final Logger SERVERLENS$LOGGER = LogManager.getLogger(DirectConnectScreenMixin.class);
    @Unique
    private static final String SERVERLENS$MOD_ID = "serverlens";
    @Unique
    private static final String SERVERLENS$SERVER_LIST_TEXTURE_PATH = "textures/gui/serverlist/";
    @Unique
    private static final ResourceLocation SERVERLENS$DYNAMIC_ICON_ID = new ResourceLocation(SERVERLENS$MOD_ID, "dynamic/direct_connect_icon");
    @Unique
    private static final String SERVERLENS$PLAYER_COUNT_SEPARATOR = "/";
    @Unique
    private static final Component SERVERLENS$SLASH_COMPONENT = new TextComponent(SERVERLENS$PLAYER_COUNT_SEPARATOR);
    @Unique
    private static final Component SERVERLENS$PINGING_COMPONENT = new TranslatableComponent("multiplayer.status.pinging");

    @Unique
    private static final ResourceLocation[] SERVERLENS$PING_TEXTURES = {
            serverlens$texture("ping_1"),
            serverlens$texture("ping_2"),
            serverlens$texture("ping_3"),
            serverlens$texture("ping_4"),
            serverlens$texture("ping_5")
    };
    @Unique
    private static final ResourceLocation[] SERVERLENS$PINGING_TEXTURES = {
            serverlens$texture("pinging_1"),
            serverlens$texture("pinging_2"),
            serverlens$texture("pinging_3"),
            serverlens$texture("pinging_4"),
            serverlens$texture("pinging_5")
    };
    @Unique
    private static final ResourceLocation SERVERLENS$UNREACHABLE = serverlens$texture("unreachable");
    @Unique
    private static final ResourceLocation SERVERLENS$INCOMPATIBLE = serverlens$texture("incompatible");
    @Unique
    private static final ResourceLocation SERVERLENS$DEFAULT_ICON = serverlens$texture("default_icon");

    @Unique
    private static final int SERVERLENS$MAX_ROW_WIDTH = 305;
    @Unique
    private static final int SERVERLENS$MIN_ROW_WIDTH = 200;
    @Unique
    private static final int SERVERLENS$SIDE_PADDING = 20;
    @Unique
    private static final int SERVERLENS$FALLBACK_PREVIEW_Y_OFFSET = 30;
    @Unique
    private static final int SERVERLENS$PREVIEW_TOP_PADDING = 8;
    @Unique
    private static final int SERVERLENS$PREVIEW_BOTTOM_PADDING = 8;
    @Unique
    private static final int SERVERLENS$SCREEN_BOTTOM_MARGIN = 8;
    @Unique
    private static final int SERVERLENS$JOIN_BUTTON_Y_OFFSET = 108;
    @Unique
    private static final int SERVERLENS$ICON_SIZE = 32;
    @Unique
    private static final int SERVERLENS$FAVICON_DIMENSION = 64;
    @Unique
    private static final int SERVERLENS$TEXT_ICON_GAP = 3;
    @Unique
    private static final int SERVERLENS$TEXT_WIDTH_PADDING = 2;
    @Unique
    private static final int SERVERLENS$MOTD_Y_OFFSET = 10;
    @Unique
    private static final int SERVERLENS$MAX_MOTD_LINES = 2;
    @Unique
    private static final int SERVERLENS$PING_X_OFFSET = 15;
    @Unique
    private static final int SERVERLENS$PING_WIDTH = 10;
    @Unique
    private static final int SERVERLENS$PING_HEIGHT = 8;
    @Unique
    private static final int SERVERLENS$PLAYER_COUNT_GAP = 5;
    @Unique
    private static final int SERVERLENS$RIGHT_TEXT_GAP = 8;
    @Unique
    private static final int SERVERLENS$PING_ANIMATION_INTERVAL_MS = 100;
    @Unique
    private static final int SERVERLENS$PING_ANIMATION_FRAME_COUNT = 8;
    @Unique
    private static final int SERVERLENS$PING_ANIMATION_PEAK_FRAME = 4;
    @Unique
    private static final int SERVERLENS$MIN_PING_BARS = 1;
    @Unique
    private static final int SERVERLENS$POOR_PING_BARS = 1;
    @Unique
    private static final int SERVERLENS$SLOW_PING_BARS = 2;
    @Unique
    private static final int SERVERLENS$OK_PING_BARS = 3;
    @Unique
    private static final int SERVERLENS$GOOD_PING_BARS = 4;
    @Unique
    private static final int SERVERLENS$EXCELLENT_PING_BARS = 5;
    @Unique
    private static final int SERVERLENS$GOOD_PING_MS = 150;
    @Unique
    private static final int SERVERLENS$OK_PING_MS = 300;
    @Unique
    private static final int SERVERLENS$SLOW_PING_MS = 600;
    @Unique
    private static final int SERVERLENS$BAD_PING_MS = 1_000;
    @Unique
    private static final int SERVERLENS$COLOR_WHITE = 0xFFFFFFFF;
    @Unique
    private static final int SERVERLENS$COLOR_MOTD = 0xFF808080;
    @Unique
    private static final int SERVERLENS$COLOR_PLAYER_COUNT = 0xFFAAAAAA;
    @Unique
    private static final int SERVERLENS$COLOR_PLAYER_COUNT_SLASH = 0xFF555555;
    @Unique
    private static final float SERVERLENS$TEXTURE_U = 0.0F;
    @Unique
    private static final float SERVERLENS$TEXTURE_V = 0.0F;
    @Unique
    private static final long SERVERLENS$UNKNOWN_PING = -1L;
    @Unique
    private static final long SERVERLENS$MIN_KNOWN_PING = 0L;

    @Shadow
    private Button selectButton;
    @Shadow
    private EditBox ipEdit;

    @Unique
    private boolean serverlens$initialized;
    @Unique
    private String serverlens$lastAddress = "";
    @Unique
    private String serverlens$serverName = "";
    @Unique
    private Component serverlens$motdText = TextComponent.EMPTY;
    @Unique
    private String serverlens$playerCount = "";
    @Unique
    private long serverlens$pingValue = SERVERLENS$UNKNOWN_PING;
    @Unique
    private PingState serverlens$serverState = PingState.INITIAL;
    @Unique
    private DynamicTexture serverlens$serverIcon;
    @Unique
    private byte[] serverlens$lastFavicon;

    @Unique
    private int serverlens$cachedNameWidth = -1;
    @Unique
    private Component serverlens$cachedNameComponent = TextComponent.EMPTY;
    @Unique
    private int serverlens$cachedMotdWidth = -1;
    @Unique
    private List<FormattedCharSequence> serverlens$cachedMotdLines = Collections.emptyList();
    @Unique
    private Component serverlens$cachedPlayersComponent;
    @Unique
    private Component serverlens$cachedMaxPlayersComponent;
    @Unique
    private int serverlens$cachedPlayersWidth;
    @Unique
    private int serverlens$cachedSlashWidth;
    @Unique
    private int serverlens$cachedTotalPlayerCountWidth;

    protected DirectConnectScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void serverlens$onInit(CallbackInfo ci) {
        serverlens$adjustButtonLayout();
        if (!serverlens$initialized) {
            serverlens$initialized = true;
            serverlens$updateAddressPreview(true);
        }
    }

    @Unique
    private void serverlens$adjustButtonLayout() {
        if (ipEdit == null || selectButton == null || this.font == null) {
            return;
        }

        int editorBottom = ipEdit.y + ipEdit.getHeight();
        int desiredPreviewHeight = Math.max(
                SERVERLENS$ICON_SIZE,
                SERVERLENS$MOTD_Y_OFFSET + SERVERLENS$MAX_MOTD_LINES * this.font.lineHeight
        );
        int desiredButtonTop = editorBottom + SERVERLENS$PREVIEW_TOP_PADDING + desiredPreviewHeight + SERVERLENS$PREVIEW_BOTTOM_PADDING;
        int defaultButtonTop = selectButton.y;
        int neededShift = desiredButtonTop - defaultButtonTop;
        if (neededShift <= 0) {
            return;
        }

        int lowestBottom = defaultButtonTop + selectButton.getHeight();
        for (GuiEventListener child : this.children()) {
            if (child instanceof AbstractWidget) {
                AbstractWidget widget = (AbstractWidget) child;
                if (widget != ipEdit && widget.y >= defaultButtonTop) {
                    lowestBottom = Math.max(lowestBottom, widget.y + widget.getHeight());
                }
            }
        }

        int maxSafeShift = Math.max(0, (this.height - SERVERLENS$SCREEN_BOTTOM_MARGIN) - lowestBottom);
        int shiftY = Math.min(neededShift, maxSafeShift);
        if (shiftY <= 0) {
            return;
        }

        for (GuiEventListener child : this.children()) {
            if (child instanceof AbstractWidget) {
                AbstractWidget widget = (AbstractWidget) child;
                if (widget != ipEdit && widget.y >= defaultButtonTop) {
                    widget.y += shiftY;
                }
            }
        }
    }

    @Inject(method = "removed", at = @At("TAIL"))
    private void serverlens$onRemoved(CallbackInfo ci) {
        ServerLens.cancelPendingPing();
        serverlens$resetPreview();
    }

    public void serverlensUpdater$updateServerData(String name, Component motd, String players, long ping, PingState state) {
        String normalizedName = name != null ? name : "";
        Component normalizedMotd = motd != null ? motd : TextComponent.EMPTY;
        String normalizedPlayers = players != null ? players : "";
        PingState normalizedState = state != null ? state : PingState.INITIAL;

        if (!normalizedName.equals(this.serverlens$serverName)) {
            this.serverlens$serverName = normalizedName;
            this.serverlens$cachedNameWidth = -1;
        }
        if (!normalizedMotd.equals(this.serverlens$motdText)) {
            this.serverlens$motdText = normalizedMotd;
            this.serverlens$cachedMotdWidth = -1;
        }
        boolean playerStateChanged = !normalizedPlayers.equals(this.serverlens$playerCount)
                || normalizedState != this.serverlens$serverState;
        this.serverlens$playerCount = normalizedPlayers;
        this.serverlens$pingValue = ping;
        this.serverlens$serverState = normalizedState;
        if (playerStateChanged) {
            serverlens$rebuildPlayerCountCache();
        }
    }

    public void serverlensUpdater$updateFavicon(byte[] faviconBytes) {
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread()) {
            client.execute(() -> serverlensUpdater$updateFavicon(faviconBytes));
            return;
        }

        if (faviconBytes == null) {
            serverlens$clearServerIcon();
            serverlens$lastFavicon = null;
            return;
        }

        if (serverlens$lastFavicon != null && Arrays.equals(faviconBytes, serverlens$lastFavicon)) {
            return;
        }
        serverlens$lastFavicon = Arrays.copyOf(faviconBytes, faviconBytes.length);

        try {
            NativeImage image = NativeImage.read(new ByteArrayInputStream(faviconBytes));
            if (image.getWidth() != SERVERLENS$FAVICON_DIMENSION || image.getHeight() != SERVERLENS$FAVICON_DIMENSION) {
                image.close();
                serverlens$clearServerIcon();
                return;
            }
            serverlens$clearServerIcon();
            serverlens$serverIcon = new DynamicTexture(image);
            client.getTextureManager().register(SERVERLENS$DYNAMIC_ICON_ID, serverlens$serverIcon);
        } catch (IOException | RuntimeException e) {
            serverlens$clearServerIcon();
            if (ServerLens.isDebugMode()) {
                SERVERLENS$LOGGER.debug("Failed to upload server favicon", e);
            }
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void serverlens$renderExtras(PoseStack poseStack, int mouseX, int mouseY, float a, CallbackInfo ci) {
        serverlens$updateAddressPreview(false);
        if (serverlens$serverState == PingState.INITIAL) {
            return;
        }

        int rowWidth = serverlens$clamp(this.width - SERVERLENS$SIDE_PADDING * 2, SERVERLENS$MIN_ROW_WIDTH, SERVERLENS$MAX_ROW_WIDTH);
        int baseX = (this.width - rowWidth) / 2;
        int editorBottom = ipEdit != null ? ipEdit.y + ipEdit.getHeight() : this.height / 2 + SERVERLENS$FALLBACK_PREVIEW_Y_OFFSET;
        int buttonTop = selectButton != null ? selectButton.y : this.height / 4 + SERVERLENS$JOIN_BUTTON_Y_OFFSET;
        int availableHeight = buttonTop - editorBottom - SERVERLENS$PREVIEW_TOP_PADDING - SERVERLENS$PREVIEW_BOTTOM_PADDING;
        if (availableHeight < this.font.lineHeight) {
            return;
        }

        int baseY = editorBottom + SERVERLENS$PREVIEW_TOP_PADDING;
        int iconSize = Math.min(availableHeight, SERVERLENS$ICON_SIZE);
        int textX = baseX + iconSize + SERVERLENS$TEXT_ICON_GAP;
        int textWidth = rowWidth - (textX - baseX) - SERVERLENS$TEXT_WIDTH_PADDING;
        int nameWidth = serverlens$getNameWidth(baseX, rowWidth, textX);

        serverlens$renderServerIcon(poseStack, baseX, baseY, iconSize);
        serverlens$renderServerText(poseStack, textX, baseY, nameWidth, textWidth, availableHeight);
        serverlens$renderPing(poseStack, baseX, rowWidth, baseY);
    }

    @Unique
    private void serverlens$updateAddressPreview(boolean immediate) {
        if (ipEdit == null) {
            return;
        }

        String address = ipEdit.getValue().trim();
        if (address.isEmpty() || !DirectConnectLogic.isValidAddress(address)) {
            if (!serverlens$lastAddress.isEmpty() || serverlens$serverState != PingState.INITIAL) {
                ServerLens.cancelPendingPing();
                serverlens$resetPreview();
            }
            return;
        }

        if (address.equals(serverlens$lastAddress)) {
            return;
        }

        boolean pasted = address.length() - serverlens$lastAddress.length() > 1;
        serverlens$lastAddress = address;

        Optional<DirectConnectLogic.PingResult> cached = ServerLens.getCachedResult(address);
        if (cached.isPresent()) {
            DirectConnectLogic.PingResult hit = cached.get();
            serverlensUpdater$updateServerData(address, hit.motd(), hit.playerCount(), hit.ping(), hit.state());
            serverlensUpdater$updateFavicon(hit.faviconBytes());
            ServerLens.requestPing(address, true);
            return;
        }

        serverlensUpdater$updateServerData(address, SERVERLENS$PINGING_COMPONENT, "", SERVERLENS$UNKNOWN_PING, PingState.PINGING);
        serverlensUpdater$updateFavicon(null);
        ServerLens.requestPing(address, immediate || pasted);
    }

    @Unique
    private void serverlens$resetPreview() {
        serverlens$lastAddress = "";
        serverlens$serverName = "";
        serverlens$motdText = TextComponent.EMPTY;
        serverlens$playerCount = "";
        serverlens$pingValue = SERVERLENS$UNKNOWN_PING;
        serverlens$serverState = PingState.INITIAL;
        serverlens$cachedNameWidth = -1;
        serverlens$cachedNameComponent = TextComponent.EMPTY;
        serverlens$cachedMotdWidth = -1;
        serverlens$cachedMotdLines = Collections.emptyList();
        serverlens$cachedPlayersComponent = null;
        serverlens$cachedMaxPlayersComponent = null;
        serverlens$cachedPlayersWidth = 0;
        serverlens$cachedSlashWidth = 0;
        serverlens$cachedTotalPlayerCountWidth = 0;
        serverlens$clearServerIcon();
        serverlens$lastFavicon = null;
    }

    @Unique
    private void serverlens$rebuildPlayerCountCache() {
        serverlens$cachedPlayersComponent = null;
        serverlens$cachedMaxPlayersComponent = null;
        serverlens$cachedPlayersWidth = 0;
        serverlens$cachedSlashWidth = 0;
        serverlens$cachedTotalPlayerCountWidth = 0;

        if (!serverlens$hasVisiblePlayerCount() || this.font == null) {
            return;
        }

        int slashIdx = serverlens$playerCount.indexOf(SERVERLENS$PLAYER_COUNT_SEPARATOR);
        if (slashIdx < 0) {
            return;
        }

        String players = serverlens$playerCount.substring(0, slashIdx);
        String maxPlayers = serverlens$playerCount.substring(slashIdx + 1);
        Font font = this.font;
        serverlens$cachedPlayersComponent = new TextComponent(players);
        serverlens$cachedMaxPlayersComponent = new TextComponent(maxPlayers);
        serverlens$cachedPlayersWidth = font.width(players);
        serverlens$cachedSlashWidth = font.width(SERVERLENS$PLAYER_COUNT_SEPARATOR);
        int maxPlayersWidth = font.width(maxPlayers);
        serverlens$cachedTotalPlayerCountWidth = serverlens$cachedPlayersWidth + serverlens$cachedSlashWidth + maxPlayersWidth + SERVERLENS$PLAYER_COUNT_GAP;
    }

    @Unique
    private void serverlens$renderServerIcon(PoseStack poseStack, int baseX, int baseY, int iconSize) {
        RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        Minecraft.getInstance().getTextureManager().bind(serverlens$serverIcon != null ? SERVERLENS$DYNAMIC_ICON_ID : SERVERLENS$DEFAULT_ICON);
        RenderSystem.enableBlend();
        GuiComponent.blit(poseStack, baseX, baseY, SERVERLENS$TEXTURE_U, SERVERLENS$TEXTURE_V, iconSize, iconSize, iconSize, iconSize);
        RenderSystem.disableBlend();
    }

    @Unique
    private void serverlens$renderServerText(PoseStack poseStack, int textX, int baseY, int nameWidth, int textWidth, int availableHeight) {
        Font font = this.font;
        if (serverlens$cachedNameWidth != nameWidth) {
            serverlens$cachedNameWidth = nameWidth;
            serverlens$cachedNameComponent = new TextComponent(font.plainSubstrByWidth(serverlens$serverName, nameWidth));
        }
        font.drawShadow(poseStack, serverlens$cachedNameComponent, textX, baseY + 1, SERVERLENS$COLOR_WHITE);

        int motdWidth = Math.max(textWidth, font.lineHeight);
        if (serverlens$cachedMotdWidth != motdWidth) {
            serverlens$cachedMotdWidth = motdWidth;
            serverlens$cachedMotdLines = serverlens$motdText.getString().isEmpty()
                    ? Collections.emptyList()
                    : font.split(serverlens$motdText, motdWidth);
        }

        if (!serverlens$cachedMotdLines.isEmpty()) {
            int motdY = baseY + SERVERLENS$MOTD_Y_OFFSET;
            int maxLines = serverlens$clamp((availableHeight - SERVERLENS$MOTD_Y_OFFSET) / font.lineHeight, 0, SERVERLENS$MAX_MOTD_LINES);
            for (int lineIndex = 0; lineIndex < maxLines && lineIndex < serverlens$cachedMotdLines.size(); lineIndex++) {
                font.drawShadow(poseStack, serverlens$cachedMotdLines.get(lineIndex), textX, motdY, SERVERLENS$COLOR_MOTD);
                motdY += font.lineHeight;
            }
        }
    }

    @Unique
    private int serverlens$getNameWidth(int baseX, int rowWidth, int textX) {
        int pingX = baseX + rowWidth - SERVERLENS$PING_X_OFFSET;
        int rightLimit = pingX - SERVERLENS$RIGHT_TEXT_GAP - serverlens$cachedTotalPlayerCountWidth;
        return serverlens$clamp(rightLimit - textX, this.font.lineHeight, rowWidth);
    }

    @Unique
    private static int serverlens$clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }

    @Unique
    private boolean serverlens$hasVisiblePlayerCount() {
        return (serverlens$serverState == PingState.SUCCESSFUL || serverlens$serverState == PingState.INCOMPATIBLE)
                && !serverlens$playerCount.trim().isEmpty()
                && serverlens$playerCount.contains(SERVERLENS$PLAYER_COUNT_SEPARATOR);
    }

    @Unique
    private void serverlens$renderPing(PoseStack poseStack, int baseX, int rowWidth, int baseY) {
        ResourceLocation pingTexture = serverlens$getPingTexture();
        int pingX = baseX + rowWidth - SERVERLENS$PING_X_OFFSET;
        RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        Minecraft.getInstance().getTextureManager().bind(pingTexture);
        RenderSystem.enableBlend();
        GuiComponent.blit(poseStack, pingX, baseY, SERVERLENS$TEXTURE_U, SERVERLENS$TEXTURE_V, SERVERLENS$PING_WIDTH, SERVERLENS$PING_HEIGHT, SERVERLENS$PING_WIDTH, SERVERLENS$PING_HEIGHT);
        RenderSystem.disableBlend();

        serverlens$renderPlayerCount(poseStack, pingX, baseY);
    }

    @Unique
    private void serverlens$renderPlayerCount(PoseStack poseStack, int pingX, int baseY) {
        if (serverlens$cachedPlayersComponent != null && serverlens$cachedMaxPlayersComponent != null) {
            Font font = this.font;
            int playerTextX = pingX - serverlens$cachedTotalPlayerCountWidth;

            font.drawShadow(poseStack, serverlens$cachedPlayersComponent, playerTextX, baseY, SERVERLENS$COLOR_PLAYER_COUNT);
            font.drawShadow(poseStack, SERVERLENS$SLASH_COMPONENT, playerTextX + serverlens$cachedPlayersWidth, baseY, SERVERLENS$COLOR_PLAYER_COUNT_SLASH);
            font.drawShadow(poseStack, serverlens$cachedMaxPlayersComponent, playerTextX + serverlens$cachedPlayersWidth + serverlens$cachedSlashWidth, baseY, SERVERLENS$COLOR_PLAYER_COUNT);
        }
    }

    @Unique
    private ResourceLocation serverlens$getPingTexture() {
        if (serverlens$serverState == PingState.UNREACHABLE) {
            return SERVERLENS$UNREACHABLE;
        }
        if (serverlens$serverState == PingState.INCOMPATIBLE) {
            return SERVERLENS$INCOMPATIBLE;
        }
        if (serverlens$serverState == PingState.PINGING || serverlens$pingValue < SERVERLENS$MIN_KNOWN_PING) {
            long tick = System.currentTimeMillis() / SERVERLENS$PING_ANIMATION_INTERVAL_MS;
            int frame = (int) (tick % SERVERLENS$PING_ANIMATION_FRAME_COUNT);
            if (frame > SERVERLENS$PING_ANIMATION_PEAK_FRAME) {
                frame = SERVERLENS$PING_ANIMATION_FRAME_COUNT - frame;
            }
            return SERVERLENS$PINGING_TEXTURES[frame];
        }
        if (serverlens$pingValue < SERVERLENS$GOOD_PING_MS) {
            return serverlens$pingTexture(SERVERLENS$EXCELLENT_PING_BARS);
        }
        if (serverlens$pingValue < SERVERLENS$OK_PING_MS) {
            return serverlens$pingTexture(SERVERLENS$GOOD_PING_BARS);
        }
        if (serverlens$pingValue < SERVERLENS$SLOW_PING_MS) {
            return serverlens$pingTexture(SERVERLENS$OK_PING_BARS);
        }
        if (serverlens$pingValue < SERVERLENS$BAD_PING_MS) {
            return serverlens$pingTexture(SERVERLENS$SLOW_PING_BARS);
        }
        return serverlens$pingTexture(SERVERLENS$POOR_PING_BARS);
    }

    @Unique
    private static ResourceLocation serverlens$texture(String name) {
        return new ResourceLocation(SERVERLENS$MOD_ID, SERVERLENS$SERVER_LIST_TEXTURE_PATH + name + ".png");
    }

    @Unique
    private static ResourceLocation serverlens$pingTexture(int bars) {
        return SERVERLENS$PING_TEXTURES[bars - SERVERLENS$MIN_PING_BARS];
    }

    @Unique
    private void serverlens$clearServerIcon() {
        if (serverlens$serverIcon != null) {
            Minecraft.getInstance().getTextureManager().release(SERVERLENS$DYNAMIC_ICON_ID);
            serverlens$serverIcon.close();
            serverlens$serverIcon = null;
        }
    }
}
