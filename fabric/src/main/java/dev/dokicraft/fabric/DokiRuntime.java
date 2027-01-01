package dev.dokicraft.fabric;

import dev.dokicraft.engine.DokiConfig;
import dev.dokicraft.engine.VnSession;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.input.KeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.IntBuffer;
import java.lang.reflect.Method;

final class DokiRuntime {
    static final Logger LOG = LoggerFactory.getLogger("dokicraft");
    private static VnSession session;
    private static TextureCache textures;
    private static boolean failed;
    private static boolean cursorWarpWarningLogged;
    private static boolean cursorWarpLogged;
    private static boolean mouseSyncWarningLogged;
    private static boolean vanillaTitleSelected;

    static VnSession session() {
        if (session == null && !failed && !needsSetup()) {
            try {
                Path dataDir = FabricLoader.getInstance().getGameDir().resolve("dokicraft");
                DokiConfig cfg = DdlcSetup.prepare(configFile(), LOG);
                removeLegacyPack(dataDir);
                session = new VnSession(cfg, dataDir, new OpenAlAudioBackend(LOG::warn),
                        new VnSession.Host() {
                            @Override public void quit() { McBridge.quitGame(Minecraft.getInstance()); }

                            @Override public String toggleKeyLabel() {
                                try {
                                    KeyMapping key = DokiCraftClient.toggleKeyMapping();
                                    return key == null ? "O" : key.getTranslatedKeyMessage().getString();
                                } catch (RuntimeException ex) {
                                    return "O";
                                }
                            }

                            @Override public void setMousePosition(double guiX, double guiY) {
                                try {
                                    var mcWindow = Minecraft.getInstance().getWindow();
                                    long handle = glfwHandle(mcWindow);
                                    if (handle == 0L) {
                                        if (!cursorWarpWarningLogged) {
                                            cursorWarpWarningLogged = true;
                                            LOG.warn("RigMouse: Window.handle() returned 0; cannot move the cursor");
                                        }
                                        return;
                                    }
                                    if (warpWithSdl(mcWindow, handle, guiX, guiY)) {
                                        if (!cursorWarpLogged) {
                                            cursorWarpLogged = true;
                                            LOG.info("RigMouse: SDL_WarpMouseInWindow active, window=0x{}, gui target {},{}",
                                                    Long.toHexString(handle), Math.round(guiX), Math.round(guiY));
                                        }
                                        return;
                                    }
                                    try (MemoryStack stack = MemoryStack.stackPush()) {
                                        IntBuffer windowWidth = stack.mallocInt(1);
                                        IntBuffer windowHeight = stack.mallocInt(1);
                                        Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW");
                                        Method getWindowSize = glfw.getMethod(
                                                "glfwGetWindowSize", long.class, IntBuffer.class, IntBuffer.class);
                                        getWindowSize.invoke(null, handle, windowWidth, windowHeight);
                                        int guiWidth = Math.max(1, mcWindow.getGuiScaledWidth());
                                        int guiHeight = Math.max(1, mcWindow.getGuiScaledHeight());
                                        double scaleX = Math.max(1, windowWidth.get(0)) / (double) guiWidth;
                                        double scaleY = Math.max(1, windowHeight.get(0)) / (double) guiHeight;
                                        Method setCursorPos = glfw.getMethod(
                                                "glfwSetCursorPos", long.class, double.class, double.class);
                                        setCursorPos.invoke(null, handle, guiX * scaleX, guiY * scaleY);
                                    }
                                } catch (ReflectiveOperationException | RuntimeException ex) {
                                    if (!cursorWarpWarningLogged) {
                                        cursorWarpWarningLogged = true;
                                        LOG.warn("Ren'Py requested cursor positioning, but the cursor warp failed", ex);
                                    }
                                }
                            }
                            @Override public void playMinecraft() {
                                vanillaTitleSelected = true;
                                McBridge.showMinecraftTitle(Minecraft.getInstance());
                            }
                            @Override public void returnToMinecraftWorld() {
                                McBridge.returnToMinecraftWorld(Minecraft.getInstance());
                            }
                            @Override public boolean isFullscreen() {
                                return DokiRuntime.isFullscreen(Minecraft.getInstance());
                            }
                            @Override public void setFullscreen(boolean fullscreen) {
                                DokiRuntime.setFullscreen(Minecraft.getInstance(), fullscreen);
                            }
                        }, LOG::info, true);
                textures = new TextureCache(session.resources(), LOG::warn);
            } catch (RuntimeException e) {
                failed = true;
                LOG.error("DokiCraft failed to start; vanilla UI stays", e);
            }
        }
        return session;
    }

    private static Boolean ddlcMissing;

    static boolean needsSetup() {
        if (ddlcMissing == null) ddlcMissing = DdlcSetup.locate(configFile()).isEmpty();
        return ddlcMissing;
    }

    static boolean started() { return session != null; }

    static void finishSetup() { ddlcMissing = false; }

    static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("dokicraft.json");
    }

    private static void removeLegacyPack(Path dataDir) {
        Path pack = dataDir.resolve("pack");
        try {
            Files.deleteIfExists(pack.resolve("menu-theme.example.json"));
            Files.deleteIfExists(pack);
        } catch (IOException e) {
            LOG.info("Keeping {} because it contains other files", pack);
        }
    }

    private static boolean warpWithSdl(com.mojang.blaze3d.platform.Window window, long handle, double guiX, double guiY)
            throws ReflectiveOperationException {
        Class<?> mouse, video;
        try {
            mouse = Class.forName("org.lwjgl.sdl.SDLMouse");
            video = Class.forName("org.lwjgl.sdl.SDLVideo");
        } catch (ClassNotFoundException e) { return false; }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1), height = stack.mallocInt(1);
            video.getMethod("SDL_GetWindowSize", long.class, IntBuffer.class, IntBuffer.class)
                    .invoke(null, handle, width, height);
            float x = (float) (guiX * Math.max(1, width.get(0)) / Math.max(1, window.getGuiScaledWidth()));
            float y = (float) (guiY * Math.max(1, height.get(0)) / Math.max(1, window.getGuiScaledHeight()));
            mouse.getMethod("SDL_WarpMouseInWindow", long.class, float.class, float.class).invoke(null, handle, x, y);
            syncMouseHandler(x, y);
            return true;
        }
    }

    private static void syncMouseHandler(float windowX, float windowY) {
        try {
            Object handler = Minecraft.getInstance().mouseHandler;
            for (String name : new String[]{"xpos", "ypos"}) {
                java.lang.reflect.Field field = handler.getClass().getDeclaredField(name);
                field.setAccessible(true);
                field.setDouble(handler, name.equals("xpos") ? windowX : windowY);
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            if (!mouseSyncWarningLogged) {
                mouseSyncWarningLogged = true;
                LOG.warn("RigMouse: MouseHandler position could not be updated", ex);
            }
        }
    }

    private static boolean setFullscreenOption(Minecraft mc, boolean fullscreen) {
        try {
            Object options = mc.options;
            Object option = options.getClass().getMethod("fullscreen").invoke(options);
            option.getClass().getMethod("set", Object.class).invoke(option, fullscreen);
            options.getClass().getMethod("save").invoke(options);
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOG.warn("Display: the Minecraft fullscreen option is unavailable, toggling the window directly", ex);
            return false;
        }
    }

    static boolean isFullscreen(Minecraft mc) {
        Object window = mc.getWindow();
        for (String name : new String[]{"isFullscreen", "isFullScreen"}) {
            try {
                Method method = window.getClass().getMethod(name);
                Object value = method.invoke(window);
                if (value instanceof Boolean result) return result;
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        return false;
    }

    static void setFullscreen(Minecraft mc, boolean fullscreen) {
        Object window = mc.getWindow();
        if (isFullscreen(mc) == fullscreen) return;
        LOG.info("Display: switching to {}", fullscreen ? "Fullscreen" : "Window");
        setFullscreenOption(mc, fullscreen);
        if (isFullscreen(mc) == fullscreen) return;
        for (String name : new String[]{"toggleFullScreen", "toggleFullscreen"}) {
            try {
                Method method = window.getClass().getMethod(name);
                method.invoke(window);
                return;
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        for (String name : new String[]{"setFullscreen", "setFullScreen"}) {
            try {
                Method method = window.getClass().getMethod(name, boolean.class);
                method.invoke(window, fullscreen);
                return;
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        LOG.warn("Minecraft Window exposes no supported fullscreen toggle method");
    }

    static TextureCache textures() { return textures; }
    static boolean available() { return session() != null; }
    static boolean shouldInjectDokiMenu() {
        if (vanillaTitleSelected) return false;
        VnSession active = session();
        return active == null || active.onboardingPending() || active.launchesIntoDdlc();
    }
    static void markVanillaTitleSelected() { vanillaTitleSelected = true; }

    static boolean shouldShowTitleButton() {
        return available() && !shouldInjectDokiMenu();
    }

    static void openFromMinecraft(Minecraft mc) {
        VnSession active = session();
        if (active == null) return;
        if (active.isSuspendedToMinecraft()) active.resumeFromMinecraft();
        vanillaTitleSelected = false;
        McBridge.showScreen(mc, new DokiScreen(active));
    }

    static void pollResumeShortcut(Minecraft mc, KeyMapping keyMapping) {
        if (keyMapping == null) return;
        if (mc.gui.screen() instanceof DokiScreen) return;
        boolean inWorld = mc.level != null && mc.gui.screen() == null;
        if (!inWorld) {
            while (keyMapping.consumeClick()) { }
            return;
        }
        while (keyMapping.consumeClick()) {
            VnSession active = session;
            if (active == null) continue;
            if (!active.isSuspendedToMinecraft()) continue;
            active.resumeFromMinecraft();
            vanillaTitleSelected = false;
            McBridge.showScreen(mc, new DokiScreen(active));
        }
    }


    static boolean handleToggleShortcut(Minecraft mc, KeyEvent event, KeyMapping keyMapping) {
        if (mc == null || event == null || keyMapping == null || !(mc.gui.screen() instanceof DokiScreen))
            return false;
        if (!matchesConfiguredKey(keyMapping, event)) return false;
        while (keyMapping.consumeClick()) { }
        VnSession active = session;
        if (active == null) return false;
        active.returnToMinecraft();
        return true;
    }

    private static boolean matchesConfiguredKey(KeyMapping mapping, KeyEvent event) {
        for (Method method : mapping.getClass().getMethods()) {
            if (!method.getName().equals("matches") || method.getParameterCount() != 1) continue;
            Class<?> parameter = method.getParameterTypes()[0];
            if (!parameter.isAssignableFrom(event.getClass())) continue;
            try {
                Object result = method.invoke(mapping, event);
                if (result instanceof Boolean matched) return matched;
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        try {
            Object bound = null;
            for (String accessor : new String[]{"key", "getKey"}) {
                try { bound = mapping.getClass().getMethod(accessor).invoke(mapping); break; }
                catch (NoSuchMethodException ignored) { }
            }
            if (bound == null) return false;
            Object value = null;
            for (String accessor : new String[]{"getValue", "value"}) {
                try { value = bound.getClass().getMethod(accessor).invoke(bound); break; }
                catch (NoSuchMethodException ignored) { }
            }
            if (!(value instanceof Number n)) return false;
            return n.intValue() == event.key();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean cursorHidden;

    static void setNativeCursorHidden(boolean hidden) {
        if (!hidden && !cursorHidden) return;
        cursorHidden = hidden;
        try {
            try {
                Class.forName("org.lwjgl.sdl.SDLMouse")
                        .getMethod(hidden ? "SDL_HideCursor" : "SDL_ShowCursor").invoke(null);
            } catch (ClassNotFoundException noSdl) {
                Class.forName("org.lwjgl.glfw.GLFW").getMethod("glfwSetInputMode", long.class, int.class, int.class)
                        .invoke(null, glfwHandle(Minecraft.getInstance().getWindow()), 0x00033001,
                                hidden ? 0x00034002 : 0x00034001);
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOG.debug("Native cursor visibility could not be changed", ex);
        }
    }

    private static long glfwHandle(Object window) throws ReflectiveOperationException {
        for (String methodName : new String[]{"getWindow", "handle", "getHandle"}) {
            try {
                Method method = window.getClass().getMethod(methodName);
                Object value = method.invoke(window);
                if (value instanceof Number number) return number.longValue();
            } catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException("Minecraft Window exposes no GLFW handle accessor");
    }

    private DokiRuntime() {}
}
