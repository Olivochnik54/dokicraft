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

/** Полноэкранный экран визуальной новеллы: вся логика — в VnSession, здесь только ввод и рисование. */
public final class DokiScreen extends Screen {
    private final VnSession session;
    private final FabricRenderBackend backend;
    private long lastNanos = System.nanoTime();

    public DokiScreen(VnSession session) {
        super(Component.literal("DokiCraft"));
        this.session = session;
        this.backend = new FabricRenderBackend(DokiRuntime.textures());
        // Build and upload the TTF glyph atlases before the first disclaimer frame.
        this.backend.prewarm(session.menu().theme().font());
        // Startup system labels (notably splashscreen/Team Salvato) must not consume
        // their timeline while font atlases are still being uploaded.
        this.session.markStartupPresentationReady();
        // Silence the already-playing title-screen track immediately; DokiCraft music
        // is played by its own OpenAL backend, not through Minecraft's MUSIC category.
        Minecraft.getInstance().getSoundManager().stop(null, SoundSource.MUSIC);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        long now = System.nanoTime();
        double dt = Math.max(0.0, (now - lastNanos) / 1e9);
        lastNanos = now;
        backend.begin(g, this.font, this.width, this.height, session.menu().theme().font());

        // The real Ren'Py system labels (before_main_menu -> splashscreen) own startup.
        // Never replay the old Java-authored logo/warning sequence after those labels
        // return; session.render() naturally switches from their scene to DDLCMenu.
        session.render(backend, dt);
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
        // Средняя и дополнительные кнопки не имеют действий в движке новеллы.
        return true;
    }
    // Minecraft 26.x dispatches the four-argument wheel event to Screen.
    // Deliberately omit @Override for minor mapping compatibility; the identical
    // signature overrides it on targets which expose the modern wheel callback.
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        boolean handled = session.mouseScrolled(verticalAmount);
        // Consume otherwise-unused wheel input while the novel is active so Minecraft
        // cannot route it to a parent screen or interpret it as a rollback gesture.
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

    /** Minecraft 26.3 (SDL3) sends typed characters only while a screen has asked for text input. */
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
        // While the name is being typed, letters (including H and the toggle key) are text, not shortcuts.
        if (session.textInputActive()) {
            int typed = event.key();
            if (typed == InputConstants.KEY_ESCAPE) session.key(VnKey.MENU);
            else if (typed == InputConstants.KEY_RETURN || typed == InputConstants.KEY_NUMPADENTER) session.key(VnKey.ADVANCE);
            else if (typed == InputConstants.KEY_BACKSPACE) session.textBackspace();
            return true;
        }
        // Screen.keyPressed is dispatched before client tick key-mapping polling.
        // Test the live configurable DokiCraft binding here so O (or the user's
        // remapped key) suspends the VN immediately from every novel sub-screen.
        if (DokiRuntime.handleToggleShortcut(Minecraft.getInstance(), event,
                DokiCraftClient.toggleKeyMapping())) return true;
        int key = event.key(); // В 26.3 это SDL scancode, не GLFW keycode.
        if (key == InputConstants.KEY_H) {
            session.toggleInterfaceHidden();
            return true;
        }
        if (key == InputConstants.KEY_ESCAPE) {
            session.key(VnKey.MENU);
        } else if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER
                || key == InputConstants.KEY_SPACE || key == InputConstants.KEY_RIGHT) {
            // OS auto-repeat of a held key is not a fresh press: it is a skip attempt in Act 3 and
            // otherwise ignored, so holding Space can never fast-forward around the lock.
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
        return true; // Поглощаем остальные клавиши, чтобы Minecraft не реагировал.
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
        syncTextInput(false);
        backend.close();
        super.removed();
    }

    @Override public boolean shouldCloseOnEsc() { return false; }
    /** Keep a single-player world paused for the entire time the VN owns the screen. */
    @Override public boolean isPauseScreen() { return true; }
}
