package dev.dokicraft.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;

public final class DokiCraftClient implements ClientModInitializer {
    private static KeyMapping openDokiCraftKey;

    static KeyMapping toggleKeyMapping() { return openDokiCraftKey; }

    @Override public void onInitializeClient() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("dokicraft", "dokicraft"));
        openDokiCraftKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.dokicraft.toggle",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_O,
                category));

        ScreenEvents.AFTER_INIT.register(DokiCraftClient::addTitleScreenButton);
        ClientTickEvents.END_CLIENT_TICK.register(DokiCraftClient::onTick);
    }

    private static void addTitleScreenButton(Minecraft client, Screen screen, int scaledWidth, int scaledHeight) {
        if (!(screen instanceof TitleScreen) || !DokiRuntime.shouldShowTitleButton()) return;

        int bottomOfOptionsQuitRow = -1;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            int centerX = widget.getX() + widget.getWidth() / 2;
            int y = widget.getY();
            if (Math.abs(centerX - scaledWidth / 2) <= 190
                    && y >= scaledHeight / 2 - 30 && y < scaledHeight - 28) {
                bottomOfOptionsQuitRow = Math.max(bottomOfOptionsQuitRow, y + widget.getHeight());
            }
        }
        int y = bottomOfOptionsQuitRow >= 0 ? bottomOfOptionsQuitRow + 6 : scaledHeight / 2 + 76;
        if (y + 20 > scaledHeight - 12) y = Math.max(8, scaledHeight - 42);
        int x = (scaledWidth - 200) / 2;
        Button button = Button.builder(Component.translatable("title.dokicraft.open"),
                        ignored -> DokiRuntime.openFromMinecraft(client))
                .bounds(x, y, 200, 20)
                .build();
        Screens.getWidgets(screen).add(button);
    }

    private static void onTick(Minecraft mc) {
        DokiRuntime.pollResumeShortcut(mc, openDokiCraftKey);
        if (mc.gui.screen() instanceof DokiScreen) {
            mc.getSoundManager().stop(null, SoundSource.MUSIC);
            return;
        }
        if (mc.level != null || mc.gui.overlay() != null) return;
        if (mc.gui.screen() instanceof TitleScreen && DokiRuntime.needsSetup()) {
            McBridge.showScreen(mc, new DdlcBrowserScreen(mc.gui.screen(), true, path -> DokiRuntime.finishSetup(),
                    DokiRuntime::finishSetup));
            return;
        }
        if (mc.gui.screen() instanceof TitleScreen && DokiRuntime.shouldInjectDokiMenu() && DokiRuntime.available())
            McBridge.showScreen(mc, new DokiScreen(DokiRuntime.session()));
    }
}
