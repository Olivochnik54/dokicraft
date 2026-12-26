package dev.dokicraft.fabric;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Method;

final class McBridge {
    static void showScreen(Minecraft mc, Screen screen) { mc.gui.setScreen(screen); }

    static void quitGame(Minecraft mc) { mc.stop(); }

    static void showMinecraftTitle(Minecraft mc) {
        DokiRuntime.markVanillaTitleSelected();
        mc.gui.setScreen(new TitleScreen());
    }

    static void returnToMinecraftWorld(Minecraft mc) {
        if (mc.level != null) {
            mc.gui.setScreen(null);
            showResumeHint(mc);
        } else {
            showMinecraftTitle(mc);
            showResumeHint(mc);
        }
    }

    private static void showResumeHint(Minecraft mc) {
        try {
            Method method = mc.gui.getClass().getMethod("setOverlayMessage", Component.class, boolean.class);
            method.invoke(mc.gui, Component.literal("DokiCraft paused — press O to resume"), false);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private McBridge() {}
}
