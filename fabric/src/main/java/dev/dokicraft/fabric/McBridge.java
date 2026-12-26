package dev.dokicraft.fabric;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Method;

/**
 * ВСЕ вызовы Minecraft, чьи имена менялись между версиями, собраны здесь.
 * Если после обновления игры что-то не компилируется — чинить нужно, как правило, только этот файл.
 */
final class McBridge {
    /** В 26.3 управление экранами перенесено в объект Gui. */
    static void showScreen(Minecraft mc, Screen screen) { mc.gui.setScreen(screen); }

    static void quitGame(Minecraft mc) { mc.stop(); }

    /** Explicitly returns to the vanilla Minecraft title screen and prevents reinjection. */
    static void showMinecraftTitle(Minecraft mc) {
        DokiRuntime.markVanillaTitleSelected();
        mc.gui.setScreen(new TitleScreen());
    }

    /** Dismiss the DokiCraft screen to resume the world; without a world, show vanilla title. */
    static void returnToMinecraftWorld(Minecraft mc) {
        if (mc.level != null) {
            mc.gui.setScreen(null);
            showResumeHint(mc);
        } else {
            showMinecraftTitle(mc);
            showResumeHint(mc);
        }
    }

    /** Shows a non-blocking hint; reflection keeps this bridge compatible with GUI name changes. */
    private static void showResumeHint(Minecraft mc) {
        try {
            Method method = mc.gui.getClass().getMethod("setOverlayMessage", Component.class, boolean.class);
            method.invoke(mc.gui, Component.literal("DokiCraft paused — press O to resume"), false);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // The session remains resumable through the O shortcut even if this optional hint API changes.
        }
    }

    private McBridge() {}
}
