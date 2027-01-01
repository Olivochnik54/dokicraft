package dev.dokicraft.fabric;

import dev.dokicraft.engine.VnKey;
import dev.dokicraft.engine.VnSession;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;

public final class DokiScreen extends Screen {
    private final VnSession session;
    private final FabricRenderBackend backend;
    private long lastNanos = System.nanoTime();

    public DokiScreen(VnSession session) {
        super(Component.literal("DokiCraft"));
        this.session = session;
        this.backend = new FabricRenderBackend(DokiRuntime.textures());
        this.backend.prewarm(session.menu().theme().font());
        this.session.markStartupPresentationReady();
        Minecraft.getInstance().getSoundManager().stop(null, SoundSource.MUSIC);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        long now = System.nanoTime();
        double dt = Math.max(0.0, (now - lastNanos) / 1e9);
        lastNanos = now;
        backend.begin(g, this.font, this.width, this.height, session.menu().theme().font());

        session.render(backend, dt);
        DokiRuntime.setNativeCursorHidden(session.customCursorVisible());
        session.mouseMoved(mouseX, mouseY);
        syncTextInput(session.textInputActive());
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT) {
            session.mousePressed((float) event.x(), (float) event.y(), 0);
        } else if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
            session.mousePressed((float) event.x(), (float) event.y(), 1);
        }
        return true;
    }
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        boolean handled = session.mouseScrolled(verticalAmount);
        return handled || session.mode() == VnSession.Mode.GAME;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) session.mouseReleased();
        return true;
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            session.mouseDragged((float) event.x(), (float) event.y());
        }
        return true;
    }

    private boolean textInput;

    private void syncTextInput(boolean wanted) {
        if (wanted == textInput) return;
        textInput = wanted;
        if (wanted) Minecraft.getInstance().textInputManager().startTextInput(this);
        else Minecraft.getInstance().textInputManager().stopTextInput(this);
    }

    @Override public boolean charTyped(CharacterEvent event) {
        if (!session.textInputActive()) return false;
        session.textTyped(event.codepoint());
        return true;
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (session.textInputActive()) {
            int typed = event.key();
            if (typed == InputConstants.KEY_ESCAPE) session.key(VnKey.MENU);
            else if (typed == InputConstants.KEY_RETURN || typed == InputConstants.KEY_NUMPADENTER) session.key(VnKey.ADVANCE);
            else if (typed == InputConstants.KEY_BACKSPACE) session.textBackspace();
            return true;
        }
        if (DokiRuntime.handleToggleShortcut(Minecraft.getInstance(), event,
                DokiCraftClient.toggleKeyMapping())) return true;
        int key = event.key();
        if (key == InputConstants.KEY_H) {
            session.toggleInterfaceHidden();
            return true;
        }
        if (key == InputConstants.KEY_ESCAPE) {
            session.key(VnKey.MENU);
        } else if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER
                || key == InputConstants.KEY_SPACE || key == InputConstants.KEY_RIGHT) {
            if (!heldAdvanceKeys.add(key)) session.advanceKeyRepeat();
            else session.key(VnKey.ADVANCE);
        } else if (key == InputConstants.KEY_DOWN) {
            session.key(VnKey.DOWN);
        } else if (key == InputConstants.KEY_UP) {
            session.key(VnKey.UP);
        } else if (key == InputConstants.KEY_TAB) {
            session.toggleSkipping();
        } else if (key == InputConstants.KEY_LCONTROL || key == InputConstants.KEY_RCONTROL) {
            session.setSkipping(true);
        }
        return true;
    }

    private final java.util.Set<Integer> heldAdvanceKeys = new java.util.HashSet<>();

    @Override public boolean keyReleased(KeyEvent event) {
        int key = event.key();
        if (heldAdvanceKeys.remove(key)) session.setSkipping(false);
        if (key == InputConstants.KEY_LCONTROL || key == InputConstants.KEY_RCONTROL) {
            session.setSkipping(false);
        }
        return true;
    }

    @Override public void removed() {
        DokiRuntime.setNativeCursorHidden(false);
        syncTextInput(false);
        backend.close();
        super.removed();
    }

    @Override public boolean shouldCloseOnEsc() { return false; }
    @Override public boolean isPauseScreen() { return true; }
}
