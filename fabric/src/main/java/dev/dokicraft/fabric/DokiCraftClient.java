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

/** Client entry point: registers the DokiCraft key mapping and title-screen button. */
public final class DokiCraftClient implements ClientModInitializer {
    private static KeyMapping openDokiCraftKey;

    static KeyMapping toggleKeyMapping() { return openDokiCraftKey; }

    @Override public void onInitializeClient() {
        // Minecraft 26.3 uses KeyMappingHelper + SDL key constants. The older
        // KeyBindingHelper/GLFW_KEY_O API belongs to pre-26.3 mappings.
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
            // Vanilla's Options... / Quit Game row is centered and near the lower
            // end of the main button stack. Avoid the corner language/accessibility widgets.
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
            // Stop only vanilla's MUSIC category. DokiCraft's soundtrack uses its own
            // OpenAL backend and is unaffected. Repeating this each tick prevents the
            // vanilla MusicManager from starting another title-screen track mid-session.
            mc.getSoundManager().stop(null, SoundSource.MUSIC);
            return;
        }
        if (mc.level != null || mc.gui.overlay() != null) return;     // don't touch the world or loading screen
        if (mc.gui.screen() instanceof TitleScreen && DokiRuntime.shouldInjectDokiMenu() && DokiRuntime.available())
            McBridge.showScreen(mc, new DokiScreen(DokiRuntime.session()));
    }
}
