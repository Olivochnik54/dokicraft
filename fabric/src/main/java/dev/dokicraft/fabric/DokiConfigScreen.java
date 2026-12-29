package dev.dokicraft.fabric;

import dev.dokicraft.engine.DokiConfig;
import dev.dokicraft.resources.DdlcLocator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;

final class DokiConfigScreen extends Screen {
    private static final Identifier FOLDER_ICON =
            Identifier.fromNamespaceAndPath("dokicraft", "textures/gui/folder_search.png");

    private final Screen parent;
    private String path;
    private String startLabel;
    private String virtualWidth;
    private String virtualHeight;
    private int rpycSlot;
    private String notice = "";

    DokiConfigScreen(Screen parent) {
        super(Component.literal("DokiCraft settings"));
        this.parent = parent;
        DdlcSetup.locate(DokiRuntime.configFile());
        DokiConfig config = DokiConfig.load(DokiRuntime.configFile());
        path = config.ddlcPath();
        startLabel = config.startLabel();
        virtualWidth = Integer.toString(config.virtualWidth());
        virtualHeight = Integer.toString(config.virtualHeight());
        rpycSlot = config.rpycSlot();
        if (!DokiConfig.isReadable(DokiRuntime.configFile()))
            notice = "The config file has errors. Done will overwrite it.";
    }

    private int wide() {
        return Math.min(320, width - 20);
    }

    private int left() {
        return (width - wide()) / 2;
    }

    private int top() {
        return Math.max(0, (height - 220) / 2);
    }

    @Override protected void init() {
        int left = left();
        int wide = wide();
        int half = (wide - 4) / 2;
        int top = top();

        field(left, top + 34, wide - 24, 2048, "DDLC folder", path, value -> path = value);
        addRenderableWidget(Button.builder(Component.literal(""), button ->
                McBridge.showScreen(Minecraft.getInstance(), new DdlcBrowserScreen(this, false, chosen -> {
                    path = chosen;
                    notice = "Press Done to save.";
                }, () -> { }))).bounds(left + wide - 20, top + 34, 20, 20).build());

        field(left, top + 70, wide, 128, "Start label", startLabel, value -> startLabel = value);
        field(left, top + 106, half, 5, "Virtual width", virtualWidth, value -> virtualWidth = value);
        field(left + half + 4, top + 106, half, 5, "Virtual height", virtualHeight, value -> virtualHeight = value);

        addRenderableWidget(Button.builder(slotLabel(), button -> {
            rpycSlot = rpycSlot == 1 ? 2 : 1;
            button.setMessage(slotLabel());
        }).bounds(left, top + 132, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Reset to auto-detect"), button -> {
            path = "";
            notice = "Press Done to save.";
            rebuildWidgets();
        }).bounds(left + half + 4, top + 132, half, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Done"), button -> save())
                .bounds(left, top + 180, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), button -> onClose())
                .bounds(left + half + 4, top + 180, half, 20).build());
    }

    private void field(int x, int y, int w, int limit, String name, String value, Consumer<String> changed) {
        EditBox box = new EditBox(font, x, y, w, 20, Component.literal(name));
        box.setMaxLength(limit);
        box.setValue(value);
        box.setResponder(changed);
        addRenderableWidget(box);
    }

    private Component slotLabel() {
        return Component.literal("RPYC slot: " + rpycSlot);
    }

    private static int size(String text) {
        try {
            int value = Integer.parseInt(text.trim());
            return value >= 320 && value <= 7680 ? value : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void save() {
        int width = size(virtualWidth);
        int height = size(virtualHeight);
        if (width < 0 || height < 0) {
            notice = "Width and height must be numbers from 320 to 7680.";
            return;
        }
        String folder = path.trim();
        if (folder.length() > 1 && folder.startsWith("\"") && folder.endsWith("\""))
            folder = folder.substring(1, folder.length() - 1);
        if (!folder.isEmpty()) {
            Optional<Path> game = DdlcLocator.configured(folder);
            if (game.isEmpty()) {
                notice = "No DDLC files in that folder.";
                return;
            }
            folder = game.get().toString();
        }
        DokiConfig config = new DokiConfig(folder, startLabel.trim(), width, height, rpycSlot);
        if (!DdlcSetup.save(DokiRuntime.configFile(), config, DokiRuntime.LOG)) {
            notice = "Could not save the config file.";
            return;
        }
        DdlcSetup.locate(DokiRuntime.configFile());
        if (!DokiRuntime.started()) DokiRuntime.finishSetup();
        onClose();
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        int left = left();
        int top = top();
        int half = (wide() - 4) / 2;
        g.text(font, "DokiCraft", (width - font.width("DokiCraft")) / 2, top + 6, 0xFFFFFFFF, true);
        label(g, "DDLC folder (empty = auto-detect)", left, top + 24);
        label(g, "Start label", left, top + 60);
        label(g, "Virtual width", left, top + 96);
        label(g, "Virtual height", left + half + 4, top + 96);
        label(g, "Restart to apply. Size is ignored with DDLC.", left, top + 156);
        g.text(font, notice, (width - font.width(notice)) / 2, top + 168, 0xFFFFFF55, true);
        drawFolderIcon(g, left + wide() - 18, top + 36);
    }

    private void label(GuiGraphicsExtractor g, String text, int x, int y) {
        g.text(font, text, x, y, 0xFFA0A0A0, true);
    }

    private void drawFolderIcon(GuiGraphicsExtractor g, int x, int y) {
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(FOLDER_ICON);
        if (texture == null || texture.getTextureView() == null || texture.getSampler() == null) return;
        g.blit(texture.getTextureView(), texture.getSampler(), x, y, x + 16, y + 16, 0f, 1f, 0f, 1f);
    }

    @Override public void onClose() {
        McBridge.showScreen(Minecraft.getInstance(), parent);
    }
}
