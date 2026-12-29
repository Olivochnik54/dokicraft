package dev.dokicraft.fabric;

import dev.dokicraft.engine.DokiConfig;
import dev.dokicraft.resources.DdlcLocator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;

final class DdlcBrowserScreen extends Screen {
    private final Screen parent;
    private final Consumer<String> onSelected;
    private final Runnable onCancel;
    private final boolean persist;
    private final List<Path> entries = new ArrayList<>();
    private FolderPicker picker;
    private CompletableFuture<FolderPicker.Result> pending;
    private EditBox field;
    private Path current;
    private String typed;
    private String notice = "";
    private int page;
    private boolean opened;
    private boolean browsing;

    DdlcBrowserScreen(Screen parent, boolean persist, Consumer<String> onSelected, Runnable onCancel) {
        super(Component.literal("Select the DDLC folder"));
        this.parent = parent;
        this.onSelected = onSelected;
        this.onCancel = onCancel;
        this.persist = persist;
        open(Paths.get(System.getProperty("user.home", ".")).toAbsolutePath());
    }

    private void open(Path folder) {
        List<Path> found = new ArrayList<>();
        if (folder == null) {
            for (File root : File.listRoots()) found.add(root.toPath());
        } else {
            try (Stream<Path> children = Files.list(folder)) {
                children.filter(Files::isDirectory)
                        .filter(child -> !String.valueOf(child.getFileName()).startsWith("."))
                        .sorted((a, b) -> a.toString().compareToIgnoreCase(b.toString()))
                        .forEach(found::add);
            } catch (IOException | RuntimeException e) {
                notice = "That folder cannot be opened.";
                return;
            }
        }
        current = folder;
        typed = folder == null ? "" : folder.toString();
        entries.clear();
        entries.addAll(found);
        page = 0;
        notice = "";
    }

    private int rows() {
        return Math.max(2, (height - 150) / 22);
    }

    @Override protected void init() {
        int wide = Math.min(360, width - 20);
        int left = (width - wide) / 2;
        int quarter = (wide - 12) / 4;

        if (!browsing) {
            int half = (wide - 4) / 2;
            if (pending == null && opened)
                button("Try again", left, height / 2 + 16, half, () -> {
                    launchSystemDialog();
                    rebuildWidgets();
                });
            button("Cancel", left + half + 4, height / 2 + 16, half, this::onClose);
            if (!opened) {
                opened = true;
                launchSystemDialog();
            }
            return;
        }

        field = new EditBox(font, left, 24, wide - 44, 20, Component.literal("Folder path"));
        field.setMaxLength(2048);
        field.setValue(typed);
        field.setResponder(value -> typed = value);
        addRenderableWidget(field);
        button("Go", left + wide - 40, 24, 40, this::goToTyped);

        int half = (wide - 4) / 2;
        button("Up", left, 48, half, () -> {
            if (current != null) open(current.getParent());
            rebuildWidgets();
        });
        button("Drives", left + half + 4, 48, half, () -> {
            open(null);
            rebuildWidgets();
        });

        int rows = rows();
        int pages = Math.max(1, (entries.size() + rows - 1) / rows);
        page = Math.min(page, pages - 1);
        for (int i = 0; i < rows && page * rows + i < entries.size(); i++) {
            Path entry = entries.get(page * rows + i);
            Path name = current == null ? null : entry.getFileName();
            String label = name == null ? entry.toString() : name.toString();
            button(shorten(label, wide - 16), left, 74 + i * 22, wide, () -> {
                open(entry);
                rebuildWidgets();
            });
        }

        int bottom = height - 28;
        button("< Page", left, bottom, quarter, () -> {
            if (page > 0) page--;
            rebuildWidgets();
        });
        button("Page >", left + quarter + 4, bottom, quarter, () -> {
            if (page < pages - 1) page++;
            rebuildWidgets();
        });
        button("Select Folder", left + (quarter + 4) * 2, bottom, quarter, () -> accept(typed));
        button("Cancel", left + (quarter + 4) * 3, bottom, quarter, this::onClose);
    }

    private void button(String label, int x, int y, int w, Runnable action) {
        addRenderableWidget(Button.builder(Component.literal(label), pressed -> action.run())
                .bounds(x, y, w, 20).build());
    }

    private String shorten(String text, int limit) {
        String shown = text;
        while (shown.length() > 8 && font.width(shown) > limit) shown = "..." + shown.substring(8);
        return shown;
    }

    private void launchSystemDialog() {
        if (pending != null) return;
        picker = new FolderPicker();
        pending = picker.pick(DokiRuntime.LOG);
        notice = "Choose the folder in the system window.";
    }

    private static Optional<Path> parse(String text) {
        String cleaned = text.trim();
        if (cleaned.length() > 1 && cleaned.startsWith("\"") && cleaned.endsWith("\""))
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        if (cleaned.isEmpty()) return Optional.empty();
        try {
            return Optional.of(Paths.get(cleaned).toAbsolutePath().normalize());
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }

    private void goToTyped() {
        Optional<Path> path = parse(typed).filter(Files::isDirectory);
        if (path.isPresent()) {
            open(path.get());
            rebuildWidgets();
        } else notice = "That is not a folder.";
    }

    private boolean accept(String text) {
        Optional<Path> game = parse(text).flatMap(DdlcLocator::resolve);
        if (game.isEmpty()) {
            notice = "No DDLC files there. Choose the DDLC folder or its game folder.";
            return false;
        }
        String path = game.get().toString();
        if (persist && !DdlcSetup.save(DokiRuntime.configFile(),
                DokiConfig.load(DokiRuntime.configFile()).withDdlcPath(path), DokiRuntime.LOG)) {
            notice = "Could not save the config file.";
            return false;
        }
        stopDialog();
        onSelected.accept(path);
        McBridge.showScreen(Minecraft.getInstance(), parent);
        return true;
    }

    private void stopDialog() {
        if (picker != null) picker.stop();
        picker = null;
        pending = null;
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (pending != null && pending.isDone()) {
            FolderPicker.Result result = pending.join();
            pending = null;
            if (result.status() == FolderPicker.Status.CANCELLED) {
                onClose();
                return;
            }
            if (result.status() == FolderPicker.Status.FAILED) {
                browsing = true;
                notice = "The system dialog is unavailable. Browse below or paste the path.";
                rebuildWidgets();
            } else {
                typed = result.path();
                if (field != null) field.setValue(typed);
                if (!accept(typed)) rebuildWidgets();
                else return;
            }
        }
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        centered(g, "Select your DDLC folder", browsing ? 9 : height / 2 - 30, 0xFFFFFFFF);
        centered(g, shorten(notice, width - 16), browsing ? height - 42 : height / 2 - 10, 0xFFFFFF55);
        if (!browsing && pending != null)
            centered(g, "Press Alt+Tab if you cannot see it.", height / 2 + 2, 0xFFA0A0A0);
    }

    private void centered(GuiGraphicsExtractor g, String text, int y, int color) {
        g.text(font, text, (width - font.width(text)) / 2, y, color, true);
    }

    @Override public void onClose() {
        stopDialog();
        onCancel.run();
        McBridge.showScreen(Minecraft.getInstance(), parent);
    }
}
