package dev.dokicraft.engine;

import dev.dokicraft.engine.audio.AudioBackend;
import dev.dokicraft.engine.audio.AudioMixer;
import dev.dokicraft.renderer.*;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;

public final class VnSession implements DDLCMenu.Listener, DDLCMenu.SlotProvider, AutoCloseable {
    public interface Host {
        void quit();
        default void setMousePosition(double guiX, double guiY) { }
        default void playMinecraft() { }
        default void returnToMinecraftWorld() { playMinecraft(); }
        default boolean isFullscreen() { return false; }
        default void setFullscreen(boolean fullscreen) { }
        default String toggleKeyLabel() { return "O"; }
    }
    public enum Mode { MENU, GAME, GAME_MENU }

    private final DokiConfig cfg; private final Host host; private final Consumer<String> log;
    private final boolean releaseSetupRequired;
    private final OnboardingStore onboardingStore;
    private final OnboardingScreen onboardingScreen = new OnboardingScreen();
    private boolean onboardingActive;
    private final boolean ddlcFound;
    private final String ddlcFoundPath;
    public final VnSettings settings = new VnSettings();
    private final DDLCStorage storage;
    private final CompositeProvider resources;
    private final AudioBackend audioBackend; private final AudioMixer audio;
    private final DDLCSceneManager sceneMgr;
    private final RenPyVariables vars = new RenPyVariables();
    private final RenPyContext renpyContext;
    private Script script; private RenPyInterpreter interp;
    private final DDLCDialogue dialogue; private final DDLCMenu menu;
    private final DDLCBackgroundRenderer bgRenderer = new DDLCBackgroundRenderer();
    private final DDLCCharacterRenderer charRenderer = new DDLCCharacterRenderer();
    private final DDLCWordGameRenderer poemRenderer = new DDLCWordGameRenderer();
    private final DDLCPoemReadingRenderer poemReadingRenderer = new DDLCPoemReadingRenderer();
    private final DDLCGameHistory historyRenderer = new DDLCGameHistory();
    private boolean historyOpen;
    private boolean historyReturnToGameMenu;
    private int quickMenuHover = -1;
    private boolean interfaceHidden;
    private boolean autoMode;
    private double autoAdvanceTimer;
    private static final String[] QUICK_MENU_LABELS = {"History", "Skip", "Auto", "Save", "Load", "Settings"};
    private static final float[] QUICK_MENU_WIDTHS = {58f, 42f, 42f, 42f, 42f, 66f};
    private static final float QUICK_MENU_GAP = 12f;
    private static final float QUICK_MENU_Y = 686f;
    private static final float QUICK_MENU_HIT_Y = 678f;
    private static final float QUICK_MENU_HIT_H = 30f;
    private static final String QUICK_MENU_FONT = "gui/font/aller_rg.ttf";
    private record PoemPage(String title, String text, String background, String font, boolean showDismissHint) {}
    private DDLCWordGame poemGame;
    private PoemPage poemPage;
    private int callScreenFocus;
    private static final float CALL_SCREEN_BUTTON_W = 190f;
    private static final float CALL_SCREEN_BUTTON_H = 54f;

    private Mode mode = Mode.MENU;
    private boolean suspendedToMinecraft;
    private boolean initialMenuMusicStarted;
    private final List<String> startupLabels = new ArrayList<>();
    private int startupLabelIndex;
    private boolean startupLabelsActive;
    private double startupStall;
    private boolean startupPresentationReady;
    private boolean startupOverride;
    private String startupOverrideTarget;
    private boolean quickEndingActive;
    private boolean persistentUnlinked;
    private Interaction current;
    private String introReplayLabel;
    private double pauseTimer; private boolean skipping; private double skipAccum;
    private boolean skipProbeActive;
    private boolean skipProbeAdvanceInProgress;
    private Stage stage = Stage.fit(1280, 720, 1280, 720);
    private double mouseVirtualX = 640.0;
    private double mouseVirtualY = 360.0;
    private String loadError;
    private boolean auditUnregisteredComplete;
    private final Map<Integer, DDLCMenu.SlotInfo> slotCache = new HashMap<>();
    private final MemoryProvider thumbnailResources = new MemoryProvider("slot-thumbnails");
    private Path characterWorkspace;
    private Path originalCharacterDirectory;
    private boolean originalCharacterDirectoryPresentAtStartup;
    private boolean rollbackBlocked;
    private boolean rollbackFixed;
    private boolean retainAfterLoadRequested;
    private Map<String, Object> retainAfterLoadBaseline;
    private Object rollbackCheckpointData;
    private boolean rollbackCheckpointKeepsHistory;
    private long rollbackCheckpointSerial;
    private DDLCMenu.Screen lastScreen = DDLCMenu.Screen.MAIN;

    public VnSession(DokiConfig cfg, Path dataDir, AudioBackend audioBackend, Host host, Consumer<String> log) {
        this(cfg, dataDir, audioBackend, host, log, false);
    }

    public VnSession(DokiConfig cfg, Path dataDir, AudioBackend audioBackend, Host host,
                     Consumer<String> log, boolean requireLocalRpa) {
        this.cfg = cfg; this.host = host; this.log = log; this.audioBackend = audioBackend;
        vars.setWarningSink(log);
        storage = new DDLCStorage(dataDir);
        storage.loadSettings(settings);

        Path ddlc = cfg.ddlcPath() == null || cfg.ddlcPath().isBlank() ? null : Paths.get(cfg.ddlcPath());
        DDLCResourceLoader.Result rr = DDLCResourceLoader.open(ddlc, SampleAssets.provider());
        prepareDebugDir(dataDir);
        helpGameDir = rr.gameDir();
        releaseSetupRequired = requireLocalRpa && !rr.validRpaFound();
        ddlcFound = rr.validRpaFound();
        ddlcFoundPath = rr.gameDir() == null ? "" : rr.gameDir().toString();
        onboardingStore = new OnboardingStore(dataDir);
        onboardingActive = requireLocalRpa && !onboardingStore.done();
        resources = rr.provider();
        if (resources instanceof CompositeProvider composite) composite.providers().add(0, thumbnailResources);
        rr.notes().forEach(log);
        initializeRenPyConfig(rr.gameDir(), dataDir);
        installCharacterFilesystemProbes();

        audio = new AudioMixer(audioBackend, settings, resources, log);
        sceneMgr = new DDLCSceneManager(resources, audio, log, vars);
        sceneMgr.setKeepOnHide(tag -> interp != null && interp.runningInLabelPrefix("ch5_main")
                && Set.of("exception_bg", "fake_exception", "fake_exception2").contains(tag));
        sceneMgr.setDerivedResources(thumbnailResources);
        renpyContext = new RenPyContext(
                () -> {
                    Map<String, Object> layers = new LinkedHashMap<>();
                    layers.put("master", sceneMgr.scene.sprites());
                    layers.put("sprites", sceneMgr.scene.sprites());
                    return layers;
                },
                () -> interp == null ? null : interp.currentLabelName(),
                () -> interp == null ? List.of() : interp.returnStackSnapshot(),
                stack -> { if (interp != null) interp.setReturnStack(stack); },
                () -> interp == null ? null : interp.popCall(),
                this::clearRetainedScreens,
                (name, value) -> {
                    if (name.equals("rollback")) rollbackBlocked = !Py.truthy(value);
                    else if (name.equals("force_checkpoint")) rollbackFixed = Py.truthy(value);
                });
        registerDdlcPositionPresetValues();
        dialogue = new DDLCDialogue(settings);
        menu = new DDLCMenu(this, this, settings);
        menu.setOriginalButtonSet(requireLocalRpa);
        menu.setStatus(rr.ddlcFound() ? "" : "Test assets only — set the DDLC folder in Mod Menu or config/dokicraft.json");
        if (rr.ddlcFound()) {
            try { ResourceIndexReport.write(resources, debugFile(dataDir, "resource-index.txt")); log.accept("Resource index written: " + debugFile(dataDir, "resource-index.txt")); }
            catch (IOException e) { log.accept("Cannot write resource index: " + e.getMessage()); }
        }
        menu.setTheme(MenuThemeLoader.load(resources, log));
        if (menu.theme().hasDdlcPresentation()
                && (cfg.virtualWidth() != 1280 || cfg.virtualHeight() != 720)) {
            log.accept("DDLC menu uses its native 1280x720 virtual canvas; configured "
                    + cfg.virtualWidth() + "x" + cfg.virtualHeight() + " is ignored for DDLC rendering.");
        }
        menu.setAudioHooks(
                () -> { if (menu.theme().hoverSound() != null) audio.play("menu-ui", menu.theme().hoverSound(), 0, false, false); },
                () -> { if (menu.theme().selectSound() != null) audio.play("menu-ui", menu.theme().selectSound(), 0, false, false); });
        if (rr.ddlcFound()) {
            try {
                MenuResourceInspector.write(resources, debugFile(dataDir, "menu-resource-analysis.txt"));
                log.accept("Menu resource analysis written: " + debugFile(dataDir, "menu-resource-analysis.txt"));
            } catch (IOException e) { log.accept("Cannot write menu resource analysis: " + e.getMessage()); }
        }

        vars.restorePersistent(storage.loadPersistent());
        long initialPlaythrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
        menu.setActTwo(initialPlaythrough == 1L);
        menu.setMonikaVisible(initialPlaythrough != 3L);
        menu.setGlitchNewGame(initialPlaythrough == 1L);
        menu.setGhostMenu(shouldUseGhostMenu(initialPlaythrough, vars.random()));
        installRenPyControlApis();
        registerRenPyErrorApi();
        vars.registerFunction("renpy.notify", (a, k) -> { log.accept("[notify] " + Py.str(a.get(0))); return null; });
        vars.registerFunction("renpy.hide", (a, k) -> { hideRenPyDisplayable("renpy.hide", a, k); return null; });
        vars.registerFunction("renpy.show", (a, k) -> { showRenPyDisplayable(a, k); return null; });
        vars.registerFunction("renpy.hide_screen", (a, k) -> { hideRenPyDisplayable("renpy.hide_screen", a, k); return null; });
        vars.registerFunction("renpy.unlink_save", (a, k) -> {
            Object[] values = bindRenPyAudioArgs("renpy.unlink_save", a, k,
                    new String[]{"name"}, new Object[]{null}, 1);
            int slot = storage.unlinkSave(Py.str(values[0]));
            slotCache.remove(slot);
            return null;
        });
        registerRenPyPersistentApi();
        vars.registerFunction("renpy.pause", (a, k) -> {
            Object[] values = bindRenPyAudioArgs("renpy.pause", a, k,
                    new String[]{"delay", "hard", "predict", "modal"},
                    new Object[]{null, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE}, 0);
            double delay = values[0] == null ? -1.0 : Py.dbl(values[0]);
            if (!Double.isFinite(delay))
                throw new RenPyException("ValueError: renpy.pause() delay must be a finite number or None");
            vars.requestPause(delay, Py.truthy(values[1]));
            return null;
        });
        vars.registerFunction("renpy.music.get_playing", (a, k) -> {
            if (a.size() > 1 || (k.size() > 1) || (!k.isEmpty() && !k.containsKey("channel")))
                throw new RenPyException("TypeError: get_playing() accepts an optional channel argument");
            Object channel = !a.isEmpty() ? a.get(0) : k.getOrDefault("channel", "music");
            if (!a.isEmpty() && k.containsKey("channel"))
                throw new RenPyException("TypeError: get_playing() got multiple values for channel");
            return audio.currentFile(Py.str(channel));
        });
        vars.registerFunction("renpy.music.get_pos", (a, k) -> {
            if (a.size() > 1 || k.size() > 1 || (!k.isEmpty() && !k.containsKey("channel")))
                throw new RenPyException("TypeError: get_pos() accepts an optional channel argument");
            if (!a.isEmpty() && k.containsKey("channel"))
                throw new RenPyException("TypeError: get_pos() got multiple values for channel");
            Object channel = !a.isEmpty() ? a.get(0) : k.getOrDefault("channel", "music");
            return audio.getPos(Py.str(channel));
        });
        installRenPyAudioApi();
        registerRenPyAndExports("play", (a, k) -> {
            playRenPyAudio("sound", false, a, k);
            return null;
        });
        registerRenPyAndExports("scene", (a, k) -> {
            if (a.size() > 1) throw new RenPyException("TypeError: renpy.scene() accepts one layer argument");
            Object image = k.containsKey("image") ? k.get("image") : k.get("name");
            if (!a.isEmpty() && !"master".equalsIgnoreCase(Py.str(a.get(0)))) image = a.get(0);
            Object atValue = k.get("at_list");
            List<String> at = renPyTransformNames(atValue);
            sceneMgr.scene(image == null ? List.of() : renPyImageNameParts(image), at);
            return null;
        });
        installRenPyDisplayApi();
        installRenPyDisplayMenuApi();
        installRenPyCallScreenApi();
        vars.registerFunction("renpy.ui.interact", (a, k) -> {
            capturePoemPageFromPythonScope();
            vars.requestUserInteraction();
            return null;
        });
        PyCallable uiBehavior = (behaviorArgs, behaviorKwargs) -> null;
        vars.registerFunction("renpy.ui.pausebehavior", (a, k) -> uiBehavior);
        vars.registerFunction("renpy.ui.saybehavior", (a, k) -> uiBehavior);
        vars.registerFunction("renpy.list_saved_games", (a, k) -> {
            Object[] values = bindRenPyAudioArgs("renpy.list_saved_games", a, k,
                    new String[]{"regexp", "fast"}, new Object[]{".*", Boolean.FALSE}, 0);
            String regexp = values[0] == null ? null : Py.str(values[0]);
            boolean fast = Py.truthy(values[1]);
            return storage.listSavedGames(regexp, fast);
        });
        vars.registerFunction("renpy.save_persistent", (a, k) -> {
            if (!a.isEmpty() || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.save_persistent() takes no arguments");
            savePersistentFromScript();
            return null;
        });
        registerRenPyPersistentApi();
        vars.registerFunction("renpy.loadable", (a, k) -> {
            if (a.size() != 1 || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.loadable() expects exactly one path");
            return isRenPyResourceLoadable(Py.str(a.get(0)));
        });
        vars.registerFunction("renpy.jump", (a, k) -> {
            if (a.size() != 1)
                throw new RenPyException("TypeError: renpy.jump() expects exactly one label argument");
            String label = Py.str(a.get(0));
            if (label.isBlank()) throw new RenPyException("ValueError: renpy.jump() label must not be empty");
            throw new RenPyJumpSignal(label);
        });
        installRenPyDisplayContextApis();
        vars.vars.putIfAbsent("layout", new LayoutCompat());
        if (!vars.vars.containsKey("_preferences.language")) vars.vars.put("_preferences.language", null);
        vars.registerFunction("renpy.file", (a, k) -> openRenPyFile(a, k));
        vars.registerFunction("open", (a, k) -> openSandboxFile(a, k));
        PyCallable sandboxRemove = (a, k) -> removeSandboxFile(a, k);
        vars.registerFunction("os.remove", sandboxRemove);
        vars.registerFunction("os.unlink", sandboxRemove);
        if (releaseSetupRequired) {
            log.accept("[release] no valid local DDLC .rpa found; showing setup instructions instead of sample scripts");
            return;
        }
        try {
            loadScripts();
            beginStartupLabels();
        } catch (RenPyException e) {
            loadError = e.getMessage();
            rememberQuickEndingRedirect();
            fail(e);
        }
    }


    private record ResolvedAudio(String file, Boolean loopOverride, double startAtSeconds, double loopStartSeconds) {}

    private void registerRenPyPersistentApi() {
        PyCallable unlink = (a, k) -> {
            if (!a.isEmpty() || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.unlink_persistent() takes no arguments");
            try {
                storage.unlinkPersistent();
                vars.persistent.map.clear();
                persistentUnlinked = true;
                log.accept("[persistent] Ren'Py persistent state removed and cleared in memory");
            } catch (IOException e) {
                throw new RenPyException("IOError: could not unlink persistent data: " + e.getMessage());
            }
            return null;
        };
        vars.registerFunction("renpy.unlink_persistent", unlink);
        vars.registerRuntimeFunction("renpy.unlink_persistent", unlink);
        vars.registerFunction("renpy.exports.unlink_persistent", unlink);
        vars.registerRuntimeFunction("renpy.exports.unlink_persistent", unlink);
        vars.registerFunction("renpy.loadsave.location.unlink_persistent", unlink);
        vars.registerRuntimeFunction("renpy.loadsave.location.unlink_persistent", unlink);
        vars.registerFunction("renpy.loadsave.unlink_persistent", unlink);
        vars.registerRuntimeFunction("renpy.loadsave.unlink_persistent", unlink);
    }

    private int physicalWidth = 1280, physicalHeight = 720;
    private String currentScreenName;

    private static NamespaceObj renderStub(int w, int h) {
        NamespaceObj render = new NamespaceObj(true);
        render.map.put("width", (long) w);
        render.map.put("height", (long) h);
        PyCallable noop = (a, k) -> null;
        for (String method : new String[]{"blit", "fill", "subsurface", "place", "zoom", "add_focus", "canvas",
                "add_shader", "add_uniform", "add_property", "mesh_vertex"}) render.map.put(method, noop);
        return render;
    }

    private void installRenPyDisplayContextApis() {
        PyCallable renderCtor = (a, k) -> {
            int w = a.size() > 0 && a.get(0) instanceof Number n ? n.intValue() : physicalWidth;
            int h = a.size() > 1 && a.get(1) instanceof Number n ? n.intValue() : physicalHeight;
            return renderStub(Math.max(0, w), Math.max(0, h));
        };
        registerRenPyModuleOnly("Render", renderCtor);
        registerRenPyModuleOnly("render", (a, k) -> {
            int w = a.size() > 1 && a.get(1) instanceof Number n ? n.intValue() : physicalWidth;
            int h = a.size() > 2 && a.get(2) instanceof Number n ? n.intValue() : physicalHeight;
            return renderStub(Math.max(0, w), Math.max(0, h));
        });
        registerRenPyModuleOnly("redraw", (a, k) -> null);
        registerRenPyModuleOnly("get_physical_size", (a, k) -> {
            requireNoArgs("renpy.get_physical_size", a, k);
            return new ArrayList<Object>(List.of((long) physicalWidth, (long) physicalHeight));
        });
        registerRenPyModuleOnly("variant", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: renpy.variant() expects a variant name");
            Set<String> active = Set.of("pc", "large", "medium", "touch_no");
            Object names = a.get(0);
            if (names instanceof Iterable<?> list) {
                for (Object n : list) if (active.contains(Py.str(n))) return Boolean.TRUE;
                return Boolean.FALSE;
            }
            return active.contains(Py.str(names));
        });
        registerRenPyModuleOnly("call_in_new_context", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: renpy.call_in_new_context() expects a label");
            String label = Py.str(a.get(0));
            if (label.isBlank()) throw new RenPyException("ValueError: renpy.call_in_new_context() label must not be empty");
            throw RenPyJumpSignal.callInNewContext(label);
        });
        registerRenPyModuleOnly("jump_out_of_context", (a, k) -> {
            if (a.size() != 1) throw new RenPyException("TypeError: renpy.jump_out_of_context() expects exactly one label");
            String label = Py.str(a.get(0));
            if (label.isBlank()) throw new RenPyException("ValueError: renpy.jump_out_of_context() label must not be empty");
            throw RenPyJumpSignal.outOfContext(label);
        });
        registerRenPyModuleOnly("current_screen", (a, k) -> {
            requireNoArgs("renpy.current_screen", a, k);
            return currentScreenName;
        });
    }

    private void installRenPyControlApis() {
        PyCallable context = (a, k) -> { requireNoArgs("renpy.context", a, k); return renpyContext; };
        PyCallable isSkipping = (a, k) -> {
            requireNoArgs("renpy.is_skipping", a, k);
            return isSkippingAllowed() && !isHardPauseActive()
                    && mode == Mode.GAME && (skipping || skipProbeActive);
        };
        registerRenPyAndExports("is_skipping", isSkipping);

        PyCallable windowHide = (a, k) -> {
            Object[] values = bindRenPyAudioArgs("_window_hide", a, k,
                    new String[]{"trans", "auto"}, new Object[]{null, Boolean.FALSE}, 0);
            vars.vars.put("_window_auto", Py.truthy(values[1]));
            sceneMgr.window(false);
            return null;
        };
        PyCallable windowShow = (a, k) -> {
            Object[] values = bindRenPyAudioArgs("_window_show", a, k,
                    new String[]{"trans", "auto"}, new Object[]{null, Boolean.FALSE}, 0);
            vars.vars.put("_window_auto", Py.truthy(values[1]));
            sceneMgr.window(true);
            return null;
        };
        registerRenPyAndExports("_window_hide", windowHide);
        registerRenPyAndExports("_window_show", windowShow);
        registerRenPyAndExports("context", context);
        vars.registerRuntimeFunction("renpy.game.context", context);
        vars.registerFunction("renpy.game.context", context);
        vars.registerFunction("game.context", context);
        vars.registerFunction("context", context);
        vars.registerFunction("store.context", context);
        vars.registerFunction("renpy.store.context", context);

        PyCallable blockRollback = (a, k) -> { requireNoArgs("renpy.block_rollback", a, k); renpyContext.blockRollback(); return null; };
        PyCallable fixRollback = (a, k) -> { requireNoArgs("renpy.fix_rollback", a, k); rollbackFixed = true; renpyContext.setAttr("force_checkpoint", Boolean.TRUE); return null; };
        PyCallable checkpoint = (a, k) -> {
            if (a.size() > 2) throw new RenPyException("TypeError: renpy.checkpoint() takes at most 2 arguments");
            if (k.keySet().stream().anyMatch(key -> !Set.of("data", "keep_rollback").contains(key)))
                throw new RenPyException("TypeError: renpy.checkpoint() got an unexpected keyword argument");
            Object data = a.isEmpty() ? k.get("data") : a.get(0);
            boolean keep = a.size() > 1 ? Py.truthy(a.get(1)) : Py.truthy(k.getOrDefault("keep_rollback", Boolean.FALSE));
            if (!a.isEmpty() && k.containsKey("data") || a.size() > 1 && k.containsKey("keep_rollback"))
                throw new RenPyException("TypeError: renpy.checkpoint() got multiple values for an argument");
            rollbackCheckpointData = data;
            rollbackCheckpointKeepsHistory = keep;
            rollbackCheckpointSerial++;
            renpyContext.setAttr("force_checkpoint", Boolean.TRUE);
            return null;
        };
        PyCallable getReturnStack = (a, k) -> {
            requireNoArgs("renpy.get_return_stack", a, k);
            return interp == null ? new ArrayList<>() : new ArrayList<>(interp.returnStackSnapshot());
        };
        PyCallable setReturnStack = (a, k) -> {
            if (a.size() != 1 || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.set_return_stack() expects exactly one stack argument");
            if (interp == null) throw new RenPyException("RuntimeError: no active Ren'Py interpreter");
            interp.setReturnStack(a.get(0));
            return null;
        };
        PyCallable popCall = (a, k) -> {
            requireNoArgs("renpy.pop_call", a, k);
            return interp == null ? null : interp.popCall();
        };
        PyCallable clearRetain = (a, k) -> {
            if (a.size() > 2 || k.keySet().stream().anyMatch(key -> !Set.of("layer", "prefix").contains(key)))
                throw new RenPyException("TypeError: renpy.clear_retain() accepts optional layer and prefix");
            if (a.size() == 1 && k.containsKey("layer") || a.size() == 2 && k.containsKey("prefix"))
                throw new RenPyException("TypeError: renpy.clear_retain() got multiple values for an argument");
            clearRetainedScreens();
            return null;
        };
        registerRenPyAndExports("get_return_stack", getReturnStack);
        registerRenPyAndExports("set_return_stack", setReturnStack);
        registerRenPyAndExports("pop_call", popCall);
        registerRenPyAndExports("clear_retain", clearRetain);

        PyCallable canRollback = (a, k) -> { requireNoArgs("renpy.can_rollback", a, k); return renpyContext.rollbackEnabled() && !rollbackBlocked && interp != null; };
        PyCallable retainAfterLoad = (a, k) -> {
            requireNoArgs("renpy.retain_after_load", a, k);
            retainAfterLoadRequested = true;
            retainAfterLoadBaseline = new LinkedHashMap<>(vars.snapshotVars());
            return null;
        };
        PyCallable forceAutosave = (a, k) -> {
            if (a.size() > 1 || k.keySet().stream().anyMatch(key -> !key.equals("take_screenshot")))
                throw new RenPyException("TypeError: renpy.force_autosave() accepts only take_screenshot");
            if (a.size() == 1 && k.containsKey("take_screenshot"))
                throw new RenPyException("TypeError: renpy.force_autosave() got multiple values for take_screenshot");
            boolean screenshot = a.size() == 1 ? Py.truthy(a.get(0))
                    : Py.truthy(k.getOrDefault("take_screenshot", Boolean.FALSE));
            forceAutosave(screenshot);
            return null;
        };
        PyCallable quitAction = (a, k) -> { quit(); return null; };
        PyCallable fullRestart = (a, k) -> {
            Object transition = restartArgument(a, k, 0, "transition");
            String targetLabel = restartTargetLabel(a, k);
            boolean save = Py.truthy(restartArgument(a, k, 3, "save"));
            throw new RenPyRestartSignal(false, transition, targetLabel, save);
        };
        PyCallable utterRestart = (a, k) -> {
            Object transition = restartArgument(a, k, 0, "transition");
            String targetLabel = restartTargetLabel(a, k);
            boolean save = Py.truthy(restartArgument(a, k, 3, "save"));
            throw new RenPyRestartSignal(true, transition, targetLabel, save);
        };

        registerRenPyAndExports("block_rollback", blockRollback);
        registerRenPyAndExports("fix_rollback", fixRollback);
        registerRenPyAndExports("checkpoint", checkpoint);
        registerRenPyAndExports("can_rollback", canRollback);
        registerRenPyAndExports("retain_after_load", retainAfterLoad);
        registerRenPyAndExports("force_autosave", forceAutosave);
        registerRenPyAndExports("full_restart", fullRestart);
        registerRenPyAndExports("utter_restart", utterRestart);
        registerRenPyAndExports("quit", quitAction);
    }

    private void clearRetainedScreens() {
        log.accept("[compat] renpy.clear_retain(): no retained-screen cache is active");
    }

    private String redirectAct3AutoloadJump(String requestedLabel) {
        if (introReplayLabel != null && "ch30_loop".equals(requestedLabel)) {
            String replay = introReplayLabel;
            introReplayLabel = null;
            log.accept("[act3] replaying the interrupted intro from '" + replay + "'");
            return replay;
        }
        if (!"yuri_kill_3".equals(requestedLabel)) return requestedLabel;
        long playthrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
        Object autoload = vars.vars.containsKey("autoload") ? vars.vars.get("autoload") : vars.defined.get("autoload");
        if (playthrough < 2L || !"yuri_kill_3".equals(autoload)) return requestedLabel;
        if (interp == null || !interp.hasLabel("ch30_main")) {
            log.accept("[startup] Act 3 autoload requested yuri_kill_3, but script-ch30 label ch30_main is unavailable");
            return requestedLabel;
        }
        log.accept("[startup] Act 3 autoload yuri_kill_3 redirected to ch30_main (persistent.playthrough=2)");
        return "ch30_main";
    }

    private static Object restartArgument(List<Object> args, Map<String, Object> kwargs,
                                          int positionalIndex, String keyword) {
        return kwargs.containsKey(keyword) ? kwargs.get(keyword)
                : args.size() > positionalIndex ? args.get(positionalIndex) : null;
    }

    private static String restartTargetLabel(List<Object> args, Map<String, Object> kwargs) {
        Object raw = restartArgument(args, kwargs, 1, "label");
        String label = raw == null ? "" : Py.str(raw).trim();
        if (label.isEmpty() || label.equals("None")) {
            raw = restartArgument(args, kwargs, 2, "target");
            label = raw == null ? "" : Py.str(raw).trim();
        }
        return label.isEmpty() || label.equals("None") ? null : label;
    }

    private void registerRenPyModuleOnly(String name, PyCallable callable) {
        vars.registerRuntimeFunction("renpy." + name, callable);
        vars.registerRuntimeFunction("renpy.exports." + name, callable);
        vars.registerFunction("renpy." + name, callable);
        vars.registerFunction("renpy.exports." + name, callable);
    }

    private void registerRenPyAndExports(String name, PyCallable callable) {
        vars.registerRuntimeFunction("renpy." + name, callable);
        vars.registerRuntimeFunction("renpy.exports." + name, callable);
        vars.registerFunction(name, callable);
        vars.registerFunction("store." + name, callable);
        vars.registerFunction("renpy.store." + name, callable);
    }

    private static void requireNoArgs(String name, List<Object> args, Map<String, Object> kwargs) {
        if (!args.isEmpty() || !kwargs.isEmpty()) throw new RenPyException("TypeError: " + name + "() takes no arguments");
    }

    private void forceAutosave(boolean takeScreenshot) {
        if (interp == null) {
            savePersistentFromScript();
            return;
        }
        try {
            RenPyInterpreter.ExecState state = interp.state();
            Map<String, Object> music = new LinkedHashMap<>();
            String file = audio.currentFile("music");
            if (file != null) { music.put("file", file); music.put("loop", audio.currentLoop("music")); }
            storage.writeAutosave(new DDLCStorage.SaveData(DDLCStorage.VERSION, System.currentTimeMillis(),
                    current == null ? "Autosave" : titleOf(current), state.nodeId(), state.returnStack(), vars.snapshotVars(), sceneMgr.snapshot(), music));
            if (takeScreenshot) log.accept("[autosave] screenshot requested but not supported by the current host renderer");
            log.accept("[autosave] forced autosave written to saves/autosave.json");
        } catch (IOException e) {
            throw new RenPyException("IOError: renpy.force_autosave() failed: " + e.getMessage());
        }
    }

    private String characterNameFromRequest(String requested) {
        if (requested == null) return null;
        String normalized = requested.replace('\\', '/').trim();
        while (normalized.startsWith("./")) normalized = normalized.substring(2);
        String[] prefixes = {"../characters/", "characters/"};
        for (String prefix : prefixes) {
            if (normalized.startsWith(prefix)) {
                String name = normalized.substring(prefix.length());
                return isCanonicalCharacterName(name) ? name : null;
            }
        }
        if (originalCharacterDirectory != null) {
            try {
                Path candidate = Paths.get(normalized).toAbsolutePath().normalize();
                if (candidate.getParent() != null && candidate.getParent().equals(originalCharacterDirectory)
                        && candidate.getFileName() != null) {
                    String name = candidate.getFileName().toString();
                    if (isCanonicalCharacterName(name)) return name;
                }
            } catch (java.nio.file.InvalidPathException ignored) { }
        }
        return null;
    }

    private static boolean isCanonicalCharacterName(String name) {
        return name != null && Set.of("monika.chr", "sayori.chr", "natsuki.chr", "yuri.chr")
                .contains(name.toLowerCase(Locale.ROOT));
    }

    private boolean isCharacterFileAvailable(String name) {
        if (characterWorkspace == null || !isCanonicalCharacterName(name)) return false;
        Path privateCopy = characterWorkspace.resolve(name).normalize();
        if (!privateCopy.startsWith(characterWorkspace) || !Files.isRegularFile(privateCopy)) return false;
        if (originalCharacterDirectory != null
                && (originalCharacterDirectoryPresentAtStartup || Files.isDirectory(originalCharacterDirectory))) {
            Path original = originalCharacterDirectory.resolve(name).normalize();
            if (!original.startsWith(originalCharacterDirectory) || !Files.isRegularFile(original)) return false;
        }
        return true;
    }

    private void installCharacterFilesystemProbes() {
        PyCallable exists = (a, k) -> {
            if (a.size() != 1 || !k.isEmpty()) throw new RenPyException("TypeError: os.path.exists() expects one path");
            String requested = Py.str(a.get(0));
            String character = characterNameFromRequest(requested);
            if (character != null) return isCharacterFileAvailable(character);
            try {
                Path dataRoot = storage.dir().toAbsolutePath().normalize();
                Path candidate = resolveSandboxPath(requested, dataRoot);
                return Files.exists(candidate);
            } catch (RuntimeException ignored) { return false; }
        };
        PyCallable isFile = (a, k) -> {
            if (a.size() != 1 || !k.isEmpty()) throw new RenPyException("TypeError: os.path.isfile() expects one path");
            String requested = Py.str(a.get(0));
            String character = characterNameFromRequest(requested);
            if (character != null) return isCharacterFileAvailable(character);
            try { return Files.isRegularFile(resolveSandboxPath(requested, storage.dir().toAbsolutePath().normalize())); }
            catch (RuntimeException ignored) { return false; }
        };
        PyCallable isDir = (a, k) -> {
            if (a.size() != 1 || !k.isEmpty()) throw new RenPyException("TypeError: os.path.isdir() expects one path");
            try { return Files.isDirectory(resolveSandboxPath(Py.str(a.get(0)), storage.dir().toAbsolutePath().normalize())); }
            catch (RuntimeException ignored) { return false; }
        };
        vars.registerFunction("os.path.exists", exists);
        vars.registerFunction("os.path.lexists", exists);
        vars.registerFunction("os.path.isfile", isFile);
        vars.registerFunction("os.path.isdir", isDir);
    }

    private boolean riggedMenu;
    private double rigTimer;
    private static final double RIG_INTERVAL = 1.0 / 30.0;

    private static boolean isRiggedMenu(List<String> choices) {
        return choices.equals(List.of("Natsuki.", "Yuri.", "Monika."));
    }

    private boolean hasScriptRigMouse() {
        try { return vars.vars.get("RigMouse") instanceof PyCallable; } catch (RuntimeException ex) { return false; }
    }

    private void updateRigMouse(double dt) {
        rigTimer -= dt;
        int guard = 0;
        while (rigTimer <= 0.0 && guard++ < 4) {
            rigTimer += RIG_INTERVAL;
            rigMouseStep();
        }
    }

    private boolean rigLogged;

    private void rigMouseStep() {
        double targetX = 640.0, targetY = 345.0;
        boolean pull = mouseVirtualY < targetY;
        if (!rigLogged) {
            log.accept("[rig] pointer at " + Math.round(mouseVirtualX) + "," + Math.round(mouseVirtualY)
                    + (pull ? "; pulling towards 640,345" : "; below 345, so (as in the original) no pull yet"));
            rigLogged = pull;
        }
        if (pull) {
            double x = (mouseVirtualX * 9.0 + targetX) / 10.0, y = (mouseVirtualY * 9.0 + targetY) / 10.0;
            mouseVirtualX = x; mouseVirtualY = y;
            Stage screens = sceneMgr.layerStage("screens", stage);
            host.setMousePosition(screens.x((float) x), screens.y((float) y));
            dialogue.hover(screens, screens.x((float) x), screens.y((float) y));
        }
    }

    private void installRenPyDisplayApi() {
        PyCallable setMouse = (a, k) -> {
            Object[] values = bindRenPyAudioArgs("renpy.display.set_mouse_pos", a, k,
                    new String[]{"x", "y"}, new Object[]{null, null}, 2);
            double x = Py.dbl(values[0]);
            double y = Py.dbl(values[1]);
            if (!Double.isFinite(x) || !Double.isFinite(y))
                throw new RenPyException("ValueError: mouse position must contain finite coordinates");
            mouseVirtualX = x;
            mouseVirtualY = y;
            host.setMousePosition(stage.x((float) x), stage.y((float) y));
            return null;
        };
        PyCallable getMouse = (a, k) -> {
            if (!a.isEmpty() || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.display.get_mouse_pos() takes no arguments");
            return List.of(mouseVirtualX, mouseVirtualY);
        };
        vars.registerRuntimeFunction("renpy.display.set_mouse_pos", setMouse);
        vars.registerRuntimeFunction("renpy.display.get_mouse_pos", getMouse);
        vars.registerRuntimeFunction("renpy.display.draw.set_mouse_pos", setMouse);
        vars.registerRuntimeFunction("renpy.display.draw.get_mouse_pos", getMouse);
        vars.registerRuntimeFunction("renpy.set_mouse_pos", setMouse);
        vars.registerRuntimeFunction("renpy.get_mouse_pos", getMouse);
        vars.registerRuntimeFunction("renpy.exports.set_mouse_pos", setMouse);
        vars.registerRuntimeFunction("renpy.exports.get_mouse_pos", getMouse);
        vars.registerFunction("set_mouse_pos", setMouse);
        vars.registerFunction("get_mouse_pos", getMouse);
        vars.registerFunction("store.set_mouse_pos", setMouse);
        vars.registerFunction("store.get_mouse_pos", getMouse);
        vars.registerFunction("renpy.store.set_mouse_pos", setMouse);
        vars.registerFunction("renpy.store.get_mouse_pos", getMouse);
    }


    private void installRenPyDisplayMenuApi() {
        PyCallable displayMenu = (args, kwargs) -> {
            if (args.size() > 3)
                throw new RenPyException("TypeError: renpy.display_menu() takes at most 3 positional arguments");
            Object items = args.isEmpty() ? kwargs.get("items") : args.get(0);
            if (items == null)
                throw new RenPyException("TypeError: renpy.display_menu() missing required argument 'items'");
            if (!args.isEmpty() && kwargs.containsKey("items"))
                throw new RenPyException("TypeError: renpy.display_menu() got multiple values for argument 'items'");
            Object interact = args.size() > 1 ? args.get(1) : kwargs.getOrDefault("interact", Boolean.TRUE);
            if (args.size() > 1 && kwargs.containsKey("interact"))
                throw new RenPyException("TypeError: renpy.display_menu() got multiple values for argument 'interact'");
            if (!Py.truthy(interact)) return null;
            if (interp == null)
                throw new RenPyException("renpy.display_menu() cannot interact before the script interpreter is ready");
            Object screen = kwargs.get("screen");
            interp.setDisplayMenuScreen(screen == null ? null : Py.str(screen));
            return interp.displayMenu(items, null);
        };
        PyCallable pythonPause = (args, kwargs) -> {
            Object delay = args.isEmpty() ? kwargs.getOrDefault("delay", 0) : args.get(0);
            boolean hard = Py.truthy(kwargs.getOrDefault("hard", Boolean.FALSE));
            double seconds = delay instanceof Number n ? n.doubleValue() : 0.0;
            if (interp == null) return Boolean.TRUE;
            return interp.pythonPause(seconds, hard);
        };
        vars.registerRuntimeFunction("renpy.pause", pythonPause);
        vars.registerRuntimeFunction("renpy.exports.pause", pythonPause);
        vars.registerRuntimeFunction("renpy.display_menu", displayMenu);
        vars.registerRuntimeFunction("renpy.exports.display_menu", displayMenu);
    }

    private void installRenPyCallScreenApi() {
        PyCallable callScreen = (args, kwargs) -> {
            Object screenValue = !args.isEmpty() ? args.get(0)
                    : kwargs.getOrDefault("_screen_name", kwargs.get("screen"));
            if (screenValue == null)
                throw new RenPyException("TypeError: renpy.call_screen() missing required screen name");
            if (!args.isEmpty() && (kwargs.containsKey("_screen_name") || kwargs.containsKey("screen")))
                throw new RenPyException("TypeError: renpy.call_screen() got multiple values for screen name");
            if (interp == null)
                throw new RenPyException("renpy.call_screen() cannot interact before the script interpreter is ready");
            List<Object> screenArgs = args.isEmpty() ? List.of() : new ArrayList<>(args.subList(1, args.size()));
            Map<String, Object> screenKwargs = new LinkedHashMap<>(kwargs);
            screenKwargs.remove("_screen_name");
            screenKwargs.remove("screen");
            return interp.callScreen(Py.str(screenValue), screenArgs, screenKwargs);
        };
        vars.registerRuntimeFunction("renpy.call_screen", callScreen);
        vars.registerRuntimeFunction("renpy.exports.call_screen", callScreen);
    }

    private void installRenPyAudioApi() {
        vars.registerFunction("renpy.music.play", (a, k) -> { playRenPyAudio("music", false, a, k); return null; });
        vars.registerFunction("renpy.music.queue", (a, k) -> { playRenPyAudio("music", true, a, k); return null; });
        vars.registerFunction("renpy.music.stop", (a, k) -> { stopRenPyAudio("music", a, k); return null; });
        vars.registerFunction("renpy.music.pause", (a, k) -> { pauseRenPyAudio("music", false, a, k); return null; });
        vars.registerFunction("renpy.music.unpause", (a, k) -> { pauseRenPyAudio("music", true, a, k); return null; });
        vars.registerFunction("renpy.music.set_volume", (a, k) -> { setRenPyAudioVolume(a, k); return null; });
        vars.registerFunction("renpy.sound.play", (a, k) -> { playRenPyAudio("sound", false, a, k); return null; });
        vars.registerFunction("renpy.sound.stop", (a, k) -> { stopRenPyAudio("sound", a, k); return null; });
        vars.registerFunction("renpy.sound.pause", (a, k) -> { pauseRenPyAudio("sound", false, a, k); return null; });
        vars.registerFunction("renpy.sound.unpause", (a, k) -> { pauseRenPyAudio("sound", true, a, k); return null; });
        vars.registerFunction("renpy.sound.get_playing", (a, k) -> {
            Object[] values = bindRenPyAudioArgs("renpy.sound.get_playing", a, k,
                    new String[]{"channel"}, new Object[]{"sound"}, 0);
            return audio.currentFile(Py.str(values[0]));
        });
    }

    private void playRenPyAudio(String api, boolean queued, List<Object> positional, Map<String, Object> named) {
        String defaultChannel = api.equals("music") ? "music" : "sound";
        String method = queued ? "queue" : "play";
        String[] parameters = queued
                ? new String[]{"filenames", "channel", "loop", "clear_queue", "fadein", "tight", "relative_volume"}
                : new String[]{"filenames", "channel", "loop", "fadeout", "synchro_start", "fadein", "tight", "if_changed", "relative_volume"};
        Object[] defaults = queued
                ? new Object[]{null, defaultChannel, null, true, 0.0, null, 1.0}
                : new Object[]{null, defaultChannel, null, null, null, 0.0, null, false, 1.0};
        Object[] values = bindRenPyAudioArgs("renpy." + api + "." + method, positional, named,
                parameters, defaults, 1);

        String channel = Py.str(values[1]);
        List<ResolvedAudio> resolvedFiles = resolveRenPyAudioFiles(values[0]);
        if (resolvedFiles.isEmpty()) return;

        Boolean requestedLoop = values[2] == null ? null : Py.truthy(values[2]);
        double fadeOut = queued ? 0.0
                : (values[3] == null ? configuredDefaultFadeout() : Py.dbl(values[3]));
        boolean synchroStart = !queued && Py.truthy(values[4]);
        double fadeIn = queued ? (values[4] == null ? 0.0 : Py.dbl(values[4]))
                : (values[5] == null ? 0.0 : Py.dbl(values[5]));
        boolean tight = queued ? Py.truthy(values[5]) : Py.truthy(values[6]);
        boolean ifChanged = !queued && Py.truthy(values[7]);
        double relativeVolume = Py.dbl(values[queued ? 6 : 8]);
        if (synchroStart || tight) {
        }
        configureRenPyAudioChannel(api, channel);

        if (queued) {
            if (Py.truthy(values[3])) audio.clearQueue(channel);
            for (ResolvedAudio entry : resolvedFiles) {
                boolean loop = requestedLoop != null ? requestedLoop
                        : (entry.loopOverride() != null ? entry.loopOverride() : defaultLoopForChannel(api, channel));
                audio.play(channel, entry.file(), 0, fadeIn, loop, true, false, relativeVolume,
                        entry.startAtSeconds(), entry.loopStartSeconds());
            }
            return;
        }

        if (ifChanged && Objects.equals(audio.currentFile(channel), resolvedFiles.get(0).file())) return;
        for (int i = 0; i < resolvedFiles.size(); i++) {
            ResolvedAudio entry = resolvedFiles.get(i);
            boolean loop = requestedLoop != null ? requestedLoop
                    : (entry.loopOverride() != null ? entry.loopOverride() : defaultLoopForChannel(api, channel));
            if (i == 0) {
                audio.play(channel, entry.file(), Math.max(0, fadeOut), Math.max(0, fadeIn),
                        loop, false, ifChanged, relativeVolume, entry.startAtSeconds(), entry.loopStartSeconds());
            } else {
                audio.play(channel, entry.file(), 0, 0, loop, true, false, relativeVolume,
                        entry.startAtSeconds(), entry.loopStartSeconds());
            }
        }
    }

    private boolean defaultLoopForChannel(String api, String channel) {
        if (api.equals("music")) {
            try {
                Object rawChannels = vars.eval("renpy.music.channels");
                if (rawChannels instanceof Map<?, ?> channels && channels.get(channel) instanceof Map<?, ?> metadata) {
                    Object configuredLoop = metadata.get("loop");
                    if (configuredLoop instanceof Boolean loop) return loop;
                }
            } catch (RuntimeException ignored) {
            }
            return true;
        }
        return false;
    }

    private void stopRenPyAudio(String api, List<Object> positional, Map<String, Object> named) {
        String defaultChannel = api.equals("music") ? "music" : "sound";
        Object[] values = bindRenPyAudioArgs("renpy." + api + ".stop", positional, named,
                new String[]{"channel", "fadeout"}, new Object[]{defaultChannel, null}, 0);
        String channel = Py.str(values[0]);
        double fadeOut = values[1] == null ? configuredDefaultFadeout() : Py.dbl(values[1]);
        configureRenPyAudioChannel(api, channel);
        audio.stop(channel, Math.max(0, fadeOut));
    }

    private void pauseRenPyAudio(String api, boolean resume, List<Object> positional,
                                 Map<String, Object> named) {
        String defaultChannel = api.equals("music") ? "music" : "sound";
        String method = resume ? "unpause" : "pause";
        String durationName = resume ? "fadein" : "fadeout";
        Object[] values = bindRenPyAudioArgs("renpy." + api + "." + method, positional, named,
                new String[]{"channel", durationName}, new Object[]{defaultChannel, 0.0}, 0);
        String channel = Py.str(values[0]);
        double duration = values[1] == null ? 0.0 : Math.max(0.0, Py.dbl(values[1]));
        configureRenPyAudioChannel(api, channel);
        if (resume) audio.unpause(channel, duration);
        else audio.pause(channel, duration);
    }

    private double configuredDefaultFadeout() {
        Object value = vars.config.getAttr("fadeout_audio");
        return value instanceof Number ? Math.max(0, Py.dbl(value)) : 0.0;
    }

    private void setRenPyAudioVolume(List<Object> positional, Map<String, Object> named) {
        Object[] values = bindRenPyAudioArgs("renpy.music.set_volume", positional, named,
                new String[]{"volume", "delay", "channel"}, new Object[]{null, 0.0, "music"}, 1);
        double volume = Py.dbl(values[0]);
        double delay = values[1] == null ? 0.0 : Py.dbl(values[1]);
        String channel = Py.str(values[2]);
        configureRenPyAudioChannel("music", channel);
        audio.setVolume(channel, volume, Math.max(0, delay));
    }

    private void configureRenPyAudioChannel(String api, String channel) {
        String mixer = api.equals("music") ? "music" : "sound";
        if (api.equals("music")) {
            try {
                Object rawChannels = vars.eval("renpy.music.channels");
                if (rawChannels instanceof Map<?, ?> channels && channels.get(channel) instanceof Map<?, ?> metadata) {
                    Object configuredMixer = metadata.get("mixer");
                    if (configuredMixer != null) mixer = Py.str(configuredMixer);
                }
            } catch (RuntimeException ignored) {
            }
        }
        audio.setChannelMixer(channel, mixer);
    }

    private static List<ResolvedAudio> resolveRenPyAudioFiles(Object raw) {
        List<?> choices = raw instanceof List<?> list ? list : List.of(raw);
        List<ResolvedAudio> resolved = new ArrayList<>();
        for (Object choice : choices) {
            if (choice == null) continue;
            String file = Py.str(choice).trim();
            Boolean loopOverride = null;
            double startAtSeconds = 0.0;
            double loopStartSeconds = 0.0;
            while (file.startsWith("<")) {
                int end = file.indexOf('>');
                if (end < 0) break;
                String directive = file.substring(1, end).trim().toLowerCase(Locale.ROOT);
                if (directive.isEmpty()) break;
                String[] tokens = directive.split("\\s+");
                for (int tokenIndex = 0; tokenIndex < tokens.length; tokenIndex++) {
                    String token = tokens[tokenIndex];
                    if (token.equals("loop")) {
                        loopOverride = Boolean.TRUE;
                        if (tokenIndex + 1 < tokens.length) {
                            try {
                                double parsed = Double.parseDouble(tokens[tokenIndex + 1]);
                                if (Double.isFinite(parsed)) loopStartSeconds = Math.max(0.0, parsed);
                                tokenIndex++;
                            } catch (NumberFormatException ignored) { }
                        }
                    } else if (token.equals("noloop")) loopOverride = Boolean.FALSE;
                    else if (token.equals("from") && tokenIndex + 1 < tokens.length) {
                        try {
                            double parsed = Double.parseDouble(tokens[++tokenIndex]);
                            if (Double.isFinite(parsed)) startAtSeconds = Math.max(0.0, parsed);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                file = file.substring(end + 1).trim();
            }
            if (!file.isBlank()) resolved.add(new ResolvedAudio(file, loopOverride, startAtSeconds, loopStartSeconds));
        }
        return resolved;
    }

    private static Object[] bindRenPyAudioArgs(String method, List<Object> positional,
                                                Map<String, Object> named, String[] parameters,
                                                Object[] defaults, int required) {
        if (positional.size() > parameters.length)
            throw new RenPyException("TypeError: " + method + "() takes at most " + parameters.length
                    + " arguments (" + positional.size() + " given)");
        Object[] values = defaults.clone();
        for (int i = 0; i < positional.size(); i++) values[i] = positional.get(i);
        for (Map.Entry<String, Object> entry : named.entrySet()) {
            int index = -1;
            for (int i = 0; i < parameters.length; i++) {
                if (parameters[i].equals(entry.getKey())) { index = i; break; }
            }
            if (index < 0 && entry.getKey().equals("filename")
                    && parameters.length > 0 && parameters[0].equals("filenames")) index = 0;
            if (index < 0)
                throw new RenPyException("TypeError: " + method + "() got an unexpected keyword argument '" + entry.getKey() + "'");
            if (index < positional.size())
                throw new RenPyException("TypeError: " + method + "() got multiple values for argument '" + entry.getKey() + "'");
            values[index] = entry.getValue();
        }
        for (int i = 0; i < required; i++) {
            if (values[i] == null)
                throw new RenPyException("TypeError: " + method + "() missing required argument '" + parameters[i] + "'");
        }
        return values;
    }

    private final ScreenFx screenFx = new ScreenFx();
    private double bloodMenuTime;
    private double ghostQuitTime;
    private double cursorClock;

    private static double argument(List<Object> positional, Map<String, Object> named, int index, String key,
                                   double fallback) {
        Object value = named.containsKey(key) ? named.get(key)
                : positional.size() > index ? positional.get(index) : null;
        return value == null ? fallback : Py.dbl(value);
    }

    private void registerScreenEffects() {
        vars.registerFunction("renpy.show_screen", (a, k) -> {
            String name = a.isEmpty() ? "" : String.valueOf(a.get(0));
            switch (name) {
                case "tear" -> screenFx.tear((int) argument(a, k, 1, "number", 10),
                        argument(a, k, 2, "offtimeMult", 1), argument(a, k, 3, "ontimeMult", 1),
                        (int) argument(a, k, 4, "offsetMin", 0), (int) argument(a, k, 5, "offsetMax", 50));
                case "invert" -> screenFx.invert(argument(a, k, 1, "length", 0.15), argument(a, k, 2, "delay", 0));
                case "fake_skip_indicator" -> screenFx.fakeSkip(true);
                default -> log.accept("[screen] '" + name + "' is not implemented");
            }
            return null;
        });
    }

    private void clearScreenEffects() {
        eyesTime = -1.0;
        if (screenFx.inverting()) {
            audio.unpause("music", 0);
            audio.stop("sound", 0);
        }
        screenFx.clear();
        bloodMenuTime = 0;
    }

    private void updateScreenEffects(double dt) {
        cursorClock += dt;
        bloodMenuTime = Math.max(0, bloodMenuTime - dt);
        ScreenFx.Cue cue = screenFx.update(dt);
        if (cue == ScreenFx.Cue.INVERT_START) {
            audio.pause("music", 0);
            if (resources.exists("sfx/glitch1.ogg")) audio.play("sound", "sfx/glitch1.ogg", 0, false, false);
        } else if (cue == ScreenFx.Cue.INVERT_END) {
            audio.stop("sound", 0);
            audio.unpause("music", 0);
        }
        if (ghostQuitTime > 0) {
            ghostQuitTime -= dt;
            if (ghostQuitTime <= 0) finishQuit();
        }
    }

    private void rollBloodMenu() {
        if (numberValue(vars.persistent.map.get("playthrough"), 0L) != 2L
                || Py.truthy(vars.persistent.map.get("menu_bg_m")) || vars.random().nextInt(50) != 0) return;
        vars.persistent.map.put("menu_bg_m", Boolean.TRUE);
        bloodMenuTime = 0.3;
        persist();
    }

    private void drawFullImage(RenderBackend b, String path, float x, float y, float width, float height) {
        if (resources.exists(path))
            b.image(path, stage.x(x), stage.y(y), width * stage.scale(), height * stage.scale(), 1f);
    }

    private boolean customCursorDrawn;

    public boolean customCursorVisible() { return customCursorDrawn; }

    private boolean processListRefreshed;

    private void refreshProcessList() {
        if (processListRefreshed || interp == null || !interp.runningInLabelPrefix("ch30_main")) return;
        processListRefreshed = true;
        List<Object> names = new ArrayList<>();
        for (String line : PythonStandardModules.processList().split("\n"))
            names.add(line.replace("\r", "").replace(" ", "").toLowerCase(Locale.ROOT));
        vars.vars.put("process_list", names);
    }

    private void drawCustomCursor(RenderBackend b) {
        if (!(vars.config.map.get("mouse") instanceof Map<?, ?> mouse)
                || !(mouse.get("default") instanceof List<?> frames) || frames.isEmpty()) return;
        if (!(frames.get((int) (cursorClock * 20) % frames.size()) instanceof List<?> frame) || frame.size() < 3) return;
        String path = String.valueOf(frame.get(0));
        int[] size = b.imageSize(path);
        if (size == null) return;
        customCursorDrawn = true;
        drawFullImage(b, path, (float) (mouseVirtualX - Py.dbl(frame.get(1))),
                (float) (mouseVirtualY - Py.dbl(frame.get(2))), size[0], size[1]);
    }

    private void hideRenPyDisplayable(String function, List<Object> positional, Map<String, Object> named) {
        String screen = positional.isEmpty() ? "" : String.valueOf(positional.get(0));
        if (screen.equals("tear")) { screenFx.stopTear(); return; }
        if (screen.equals("fake_skip_indicator")) { screenFx.fakeSkip(false); return; }
        if (screen.equals("invert")) { clearScreenEffects(); return; }
        Object[] values = bindRenPyAudioArgs(function, positional, named,
                new String[]{"name", "layer"}, new Object[]{null, null}, 1);
        String tag = renPyImageTag(values[0]);
        sceneMgr.hide(tag);
        if (tag.equalsIgnoreCase("poem") || tag.equalsIgnoreCase("poem_page")
                || tag.equalsIgnoreCase("poempage")) poemPage = null;
    }

    private void showRenPyDisplayable(List<Object> positional, Map<String, Object> named) {
        Object[] values = bindRenPyAudioArgs("renpy.show", positional, named,
                new String[]{"name", "at_list", "layer", "what", "zorder", "tag", "behind"},
                new Object[]{null, List.of(), "master", null, 0L, null, List.of()}, 1);
        List<String> imageName = renPyImageNameParts(values[0]);
        if (imageName.isEmpty())
            throw new RenPyException("ValueError: renpy.show() image name must not be empty");
        String tag = values[5] == null ? renPyImageTag(values[0]) : renPyImageTag(values[5]);
        List<String> at = renPyTransformNames(values[1]);
        Integer zorder = values[4] == null ? 0 : (int) Math.round(Py.dbl(values[4]));
        if (values[2] != null && !Py.str(values[2]).equals("master")) {
            log.accept("renpy.show(): layer '" + Py.str(values[2]) + "' mapped to the master layer");
        }
        if (values[3] != null) sceneMgr.showExpression(values[3], tag, at, zorder);
        else sceneMgr.show(imageName, tag, at, zorder);
        if (values[6] instanceof Iterable<?> behind) {
            for (Object item : behind) {
                Sprite target = sceneMgr.scene.find(renPyImageTag(item));
                Sprite shown = sceneMgr.scene.find(tag);
                if (target != null && shown != null) {
                    shown.zorder = Math.min(shown.zorder, target.zorder - 1);
                    break;
                }
            }
        }
    }

    private static List<String> renPyImageNameParts(Object raw) {
        if (raw == null) return List.of();
        if (raw instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object value : list) if (value != null) parts.add(Py.str(value).trim());
            return parts.stream().filter(value -> !value.isBlank()).toList();
        }
        String value = Py.str(raw).trim();
        if (value.isBlank()) return List.of();
        return Arrays.stream(value.split("\\s+")).filter(part -> !part.isBlank()).toList();
    }

    private List<String> renPyTransformNames(Object raw) {
        if (raw == null) return List.of();
        List<?> values = raw instanceof List<?> list ? list : List.of(raw);
        List<String> names = new ArrayList<>();
        for (Object value : values) {
            if (value instanceof RenPyTransformValue transform) {
                sceneMgr.defineTransform(transform.name(), transform.properties());
                names.add(transform.name());
            } else if (value instanceof String name && !name.isBlank()) names.add(name);
        }
        return names;
    }

    private static String renPyImageTag(Object name) {
        if (name == null) throw new RenPyException("TypeError: renpy.hide() name must not be None");
        String value;
        if (name instanceof List<?> parts) {
            if (parts.isEmpty()) throw new RenPyException("ValueError: renpy.hide() image name must not be empty");
            value = Py.str(parts.get(0)).trim();
        } else value = Py.str(name).trim();
        if (value.isEmpty()) throw new RenPyException("ValueError: renpy.hide() image name must not be empty");
        if (value.contains("/")) {
            value = value.substring(value.lastIndexOf('/') + 1);
            int dot = value.lastIndexOf('.');
            if (dot > 0) value = value.substring(0, dot);
        } else {
            int space = value.indexOf(' ');
            if (space > 0) value = value.substring(0, space);
        }
        return value;
    }

    private void capturePoemPageFromPythonScope() {
        String title = optionalPythonString("poem.title");
        String text = optionalPythonString("poem.text");
        boolean showingPoem = vars.hasLocal("poem") || interp != null && interp.runningInLabelPrefix("showpoem");
        if (interp != null && interp.runningInLabelPrefix("poem_special") || !showingPoem) {
            poemPage = null;
            return;
        }
        if (title.isBlank() && text.isBlank()) {
            poemPage = null;
            return;
        }
        String author = optionalPythonString("poem.author");
        String font = findPoemFont(author);
        long playthrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
        long chapter = numberValue(vars.vars.get("chapter"), 0L);
        String hintKey = "dokicraft_poem_dismiss_seen";
        boolean showHint = playthrough == 0L && chapter <= 0L
                && !Boolean.TRUE.equals(vars.persistent.map.get(hintKey));
        if (showHint) vars.persistent.map.put(hintKey, Boolean.TRUE);
        String paper = optionalPythonString("paper");
        String sheet = paper == null || paper.isBlank() || !resources.exists(paper) ? findPoemBackground() : paper;
        poemPage = new PoemPage(title, text, sheet, font, showHint);
        poemReadingRenderer.resetScroll();
        log.accept("[poem] Legacy poem sheet displayed: title='" + title + "', author='"
                + author + "', font='" + (font == null ? "fallback" : font)
                + "', chars=" + text.length());
    }

    private String findPoemFont(String author) {
        String declared = optionalPythonString("poem.font");
        if (declared != null && !declared.isBlank()) {
            String normalized = declared.replace('\\', '/');
            if (resources.exists(normalized)) return normalized;
            if (resources.exists("gui/font/" + normalized)) return "gui/font/" + normalized;
        }
        String who = author == null ? "" : author.toLowerCase(Locale.ROOT);
        String file;
        if (who.contains("sayori")) file = "gui/font/s1.ttf";
        else if (who.contains("natsuki")) file = "gui/font/n1.ttf";
        else if (who.contains("monika")) file = "gui/font/m1.ttf";
        else if (who.contains("yuri")) {
            String specialFont = optionalPythonString("poem.special_font");
            String specialIndex = optionalPythonString("poem.special_index");
            String hint = (specialFont + " " + specialIndex).toLowerCase(Locale.ROOT);
            if (hint.contains("y3") || hint.matches(".*\\b3\\b.*")) file = "gui/font/y3.ttf";
            else if (hint.contains("y2") || hint.matches(".*\\b2\\b.*")) file = "gui/font/y2.ttf";
            else file = "gui/font/y1.ttf";
        } else return null;
        return resources.exists(file) ? file : null;
    }

    private String optionalPythonString(String expression) {
        try {
            Object value = vars.eval(expression);
            return value == null ? "" : Py.str(value);
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private String findPoemBackground() {
        for (String candidate : List.of("bg/poem.jpg", "images/bg/poem.jpg",
                "bg/poem.png", "images/bg/poem.png", "images/poem.jpg")) {
            if (resources.exists(candidate)) return candidate;
        }
        return resources.list().stream()
                .filter(path -> path.endsWith("/bg/poem.jpg") || path.equals("bg/poem.jpg")
                        || path.endsWith("/bg/poem.png") || path.equals("bg/poem.png"))
                .sorted().findFirst().orElse(null);
    }

    private boolean isRenPyResourceLoadable(String path) {
        String requested = path == null ? "" : path.replace('\\', '/').trim();
        while (requested.startsWith("./")) requested = requested.substring(2);
        if (requested.equals("firstrun") || requested.equals("game/firstrun"))
            return storage.isFirstRunMarkerPresent();
        String characterName = characterNameFromRequest(requested);
        if (characterName != null) return isCharacterFileAvailable(characterName);
        if (requested.isBlank() || requested.startsWith("/") || requested.contains("../")
                || requested.equals("..") || requested.contains("/..")) return false;
        return resources.exists(requested)
                || (!requested.startsWith("game/") && resources.exists("game/" + requested));
    }

    private RenPyFile openRenPyFile(List<Object> args, Map<String, Object> kwargs) {
        if (args.size() != 1 || !kwargs.isEmpty())
            throw new RenPyException("TypeError: renpy.file() expects one resource path");
        String requested = Py.str(args.get(0)).replace('\\', '/').trim();
        while (requested.startsWith("./")) requested = requested.substring(2);
        if (isFirstRunResourceName(requested)) {
            try {
                byte[] marker = storage.readFirstRunMarker();
                if (marker == null)
                    throw new RenPyException("FileNotFoundError: Ren'Py resource 'firstrun' was not found");
                return new RenPyFile(requested, marker);
            } catch (IOException e) {
                throw new RenPyException("IOError: could not read DokiCraft firstrun marker: " + e.getMessage());
            }
        }
        String characterName = characterNameFromRequest(requested);
        if (characterName != null) {
            if (characterWorkspace == null || !isCharacterFileAvailable(characterName))
                throw new RenPyException("FileNotFoundError: character resource '" + characterName + "' was not found");
            Path characterFile = characterWorkspace.resolve(characterName).normalize();
            try {
                return new RenPyFile(requested, Files.readAllBytes(characterFile));
            } catch (IOException e) {
                throw new RenPyException("IOError: could not read character resource '" + characterName + "': " + e.getMessage());
            }
        }
        if (requested.isBlank() || requested.startsWith("/") || requested.contains("../")
                || requested.equals("..") || requested.contains("/.."))
            throw new RenPyException("ValueError: renpy.file() requires a relative game resource path");
        byte[] bytes = resources.read(requested).orElse(null);
        if (bytes == null && !requested.startsWith("game/"))
            bytes = resources.read("game/" + requested).orElse(null);
        if (bytes == null)
            throw new RenPyException("FileNotFoundError: Ren'Py resource '" + requested + "' was not found");
        return new RenPyFile(requested, bytes);
    }

    private RenPyFile openSandboxFile(List<Object> args, Map<String, Object> kwargs) {
        if (args.isEmpty() || args.size() > 2)
            throw new RenPyException("TypeError: open() expects a path and optional mode");
        if (args.get(0) == null)
            throw new RenPyException("TypeError: open() path must be a string, not None");

        String requested = Py.str(args.get(0)).replace('\\', '/').trim();
        if (requested.isBlank()) throw new RenPyException("ValueError: open() path must not be empty");

        String mode = "r";
        if (args.size() == 2) mode = Py.str(args.get(1));
        if (kwargs.containsKey("mode")) {
            if (args.size() == 2) throw new RenPyException("TypeError: open() got multiple values for mode");
            mode = Py.str(kwargs.get("mode"));
        }
        for (String key : kwargs.keySet()) {
            if (!Set.of("mode", "buffering", "encoding", "errors", "newline").contains(key))
                throw new RenPyException("TypeError: open() got an unexpected keyword argument '" + key + "'");
        }
        validateOpenMode(mode);

        Path dataRoot = storage.dir().toAbsolutePath().normalize();
        String requestedCharacter = characterNameFromRequest(requested);
        Path target = requestedCharacter == null
                ? resolveSandboxPath(requested, dataRoot)
                : characterWorkspace.resolve(requestedCharacter).normalize();
        boolean characterPath = target.startsWith(dataRoot.resolve("characters").normalize());
        boolean firstRunPath = target.equals(storage.firstRunMarkerPath());
        boolean absoluteInSandbox = isAbsolutePath(requested) && requestedCharacter == null;
        boolean writes = mode.charAt(0) != 'r' || mode.contains("+");
        char baseMode = mode.charAt(0);

        try {
            Files.createDirectories(dataRoot);
            verifySandboxPath(target, dataRoot);
            if (requestedCharacter != null && !writes && !isCharacterFileAvailable(requestedCharacter))
                throw new RenPyException("FileNotFoundError: character resource '" + requestedCharacter + "' was not found");
            boolean exists = Files.isRegularFile(target);
            if (Files.exists(target) && !exists)
                throw new RenPyException("IsADirectoryError: '" + requested + "' is not a regular file");

            if (baseMode == 'x' && Files.exists(target))
                throw new RenPyException("FileExistsError: '" + requested + "' already exists");

            byte[] contents = null;
            if (baseMode == 'w' || baseMode == 'x') {
                Path parent = target.getParent();
                if (parent != null) Files.createDirectories(parent);
                verifySandboxPath(target, dataRoot);
                if (baseMode == 'x')
                    Files.write(target, new byte[0], StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                else
                    Files.write(target, new byte[0], StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
                contents = new byte[0];
            } else if (exists) {
                contents = Files.readAllBytes(target);
            } else if (baseMode == 'a') {
                Path parent = target.getParent();
                if (parent != null) Files.createDirectories(parent);
                verifySandboxPath(target, dataRoot);
                Files.write(target, new byte[0], StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                contents = new byte[0];
            } else if (characterPath || firstRunPath || absoluteInSandbox) {
                throw new RenPyException("FileNotFoundError: '" + requested + "' was not found in the DokiCraft sandbox");
            } else {
                byte[] resource = resources.read(requested).orElse(null);
                if (resource == null && !requested.startsWith("game/"))
                    resource = resources.read("game/" + requested).orElse(null);
                if (resource == null)
                    throw new RenPyException("FileNotFoundError: '" + requested + "' was not found");
                if (writes) {
                    Path parent = target.getParent();
                    if (parent != null) Files.createDirectories(parent);
                    verifySandboxPath(target, dataRoot);
                    Files.write(target, resource, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    contents = resource;
                } else {
                    return new RenPyFile(requested, resource, mode, null);
                }
            }

            if (contents == null) contents = new byte[0];
            return new RenPyFile(requested, contents, mode, writes ? target : null);
        } catch (RenPyException e) {
            throw e;
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new RenPyException("FileExistsError: '" + requested + "' already exists");
        } catch (IOException e) {
            throw new RenPyException("IOError: could not open '" + requested + "': " + e.getMessage());
        }
    }

    private static void validateOpenMode(String mode) {
        if (mode == null || mode.isEmpty()) throw new RenPyException("ValueError: invalid open() mode");
        char base = mode.charAt(0);
        if ("rwax".indexOf(base) < 0) throw new RenPyException("ValueError: invalid open() mode '" + mode + "'");
        int plus = 0, binary = 0, text = 0;
        for (int i = 1; i < mode.length(); i++) {
            switch (mode.charAt(i)) {
                case '+' -> plus++;
                case 'b' -> binary++;
                case 't' -> text++;
                default -> throw new RenPyException("ValueError: invalid open() mode '" + mode + "'");
            }
        }
        if (plus > 1 || binary > 1 || text > 1 || (binary > 0 && text > 0))
            throw new RenPyException("ValueError: invalid open() mode '" + mode + "'");
    }

    private Path resolveSandboxPath(String requested, Path dataRoot) {
        String normalized = requested;
        while (normalized.startsWith("./")) normalized = normalized.substring(2);

        if (isFirstRunSandboxAlias(normalized)) return storage.firstRunMarkerPath();

        if (normalized.startsWith("../characters/")) {
            String suffix = normalized.substring("../characters/".length());
            Path charactersRoot = dataRoot.resolve("characters").normalize();
            Path candidate = charactersRoot.resolve(suffix).normalize();
            if (suffix.isBlank() || !candidate.startsWith(charactersRoot))
                throw new RenPyException("PermissionError: invalid characters path");
            return candidate;
        }
        if (normalized.equals("../characters")) return dataRoot.resolve("characters");

        try {
            Path supplied = Paths.get(normalized);
            Path candidate = supplied.isAbsolute() ? supplied.toAbsolutePath().normalize()
                    : dataRoot.resolve(supplied).normalize();
            if (!candidate.startsWith(dataRoot))
                throw new RenPyException("PermissionError: open() path is outside the DokiCraft sandbox");
            return candidate;
        } catch (java.nio.file.InvalidPathException e) {
            throw new RenPyException("ValueError: invalid open() path");
        }
    }

    private static boolean isFirstRunResourceName(String requested) {
        return requested.equals("firstrun") || requested.equals("game/firstrun");
    }

    private boolean isFirstRunSandboxAlias(String requested) {
        if (isFirstRunResourceName(requested)) return true;
        try {
            Path supplied = Paths.get(requested);
            if (!supplied.isAbsolute()) return false;
            Path absolute = supplied.toAbsolutePath().normalize();
            Path dataRoot = storage.dir().toAbsolutePath().normalize();
            if (absolute.equals(dataRoot.resolve("game").resolve("firstrun").normalize())) return true;
            Object rawGameDir = vars.config.getAttr("gamedir");
            if (!(rawGameDir instanceof String gameDir) || gameDir.isBlank()) return false;
            Path gameMarker = Paths.get(gameDir).resolve("firstrun").toAbsolutePath().normalize();
            return absolute.equals(gameMarker);
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    private void cleanupLegacyFirstrunDuplicate(Path dataDir) {
        Path legacy = dataDir.resolve("game").resolve("firstrun");
        try {
            Files.deleteIfExists(legacy);
            Path legacyDirectory = legacy.getParent();
            if (legacyDirectory != null) Files.deleteIfExists(legacyDirectory);
        } catch (IOException e) {
            log.accept("Could not remove legacy duplicate firstrun path " + legacy + ": " + e.getMessage());
        }
    }

    private Object removeSandboxFile(List<Object> args, Map<String, Object> kwargs) {
        if (args.size() != 1 || !kwargs.isEmpty())
            throw new RenPyException("TypeError: os.remove() expects exactly one positional path");
        if (args.get(0) == null) throw new RenPyException("TypeError: os.remove() path must not be None");
        String requested = Py.str(args.get(0)).replace('\\', '/').trim();
        if (requested.isBlank()) throw new RenPyException("ValueError: os.remove() path must not be empty");
        Path dataRoot = storage.dir().toAbsolutePath().normalize();
        Path target = resolveSandboxPath(requested, dataRoot);
        try {
            Files.createDirectories(dataRoot);
            verifySandboxPath(target, dataRoot);
            if (Files.isDirectory(target, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new RenPyException("IsADirectoryError: os.remove() cannot remove a directory");
            Files.delete(target);
            return null;
        } catch (RenPyException e) {
            throw e;
        } catch (java.nio.file.NoSuchFileException e) {
            throw new RenPyException("FileNotFoundError: [Errno 2] No such file or directory: '" + requested + "'");
        } catch (java.nio.file.DirectoryNotEmptyException e) {
            throw new RenPyException("OSError: [Errno 39] Directory not empty: '" + requested + "'");
        } catch (IOException e) {
            throw new RenPyException("OSError: could not remove '" + requested + "': " + e.getMessage());
        }
    }

    private static boolean isAbsolutePath(String requested) {
        try { return Paths.get(requested).isAbsolute(); }
        catch (java.nio.file.InvalidPathException e) { return false; }
    }

    private static void verifySandboxPath(Path candidate, Path dataRoot) throws IOException {
        if (!candidate.normalize().startsWith(dataRoot.normalize()))
            throw new RenPyException("PermissionError: open() path is outside the DokiCraft sandbox");
        Files.createDirectories(dataRoot);
        Path realRoot = dataRoot.toRealPath();
        Path cursor = dataRoot;
        for (Path part : dataRoot.relativize(candidate.normalize())) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor))
                throw new RenPyException("PermissionError: symlinks are not allowed in the DokiCraft file sandbox");
        }
        Path existing = candidate;
        while (existing != null && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing != null && !existing.toRealPath().startsWith(realRoot))
            throw new RenPyException("PermissionError: open() path resolves outside the DokiCraft sandbox");
    }

    private void registerDdlcPositionPresetValues() {
        Map<String, Map<String, Object>> stockPositions = new LinkedHashMap<>();
        stockPositions.put("truecenter", Map.of("xalign", 0.5, "yalign", 0.5));
        stockPositions.put("center", Map.of("xalign", 0.5, "yalign", 1.0));
        stockPositions.put("left", Map.of("xalign", 0.0, "yalign", 1.0));
        stockPositions.put("right", Map.of("xalign", 1.0, "yalign", 1.0));
        stockPositions.put("top", Map.of("xalign", 0.5, "yalign", 0.0));
        stockPositions.put("bottom", Map.of("xalign", 0.5, "yalign", 1.0));
        stockPositions.put("topleft", Map.of("xalign", 0.0, "yalign", 0.0));
        stockPositions.put("topright", Map.of("xalign", 1.0, "yalign", 0.0));
        stockPositions.put("bottomleft", Map.of("xalign", 0.0, "yalign", 1.0));
        stockPositions.put("bottomright", Map.of("xalign", 1.0, "yalign", 1.0));
        stockPositions.put("offscreenleft", Map.of("xpos", -1.0, "xanchor", 1.0, "yalign", 1.0));
        stockPositions.put("offscreenright", Map.of("xpos", 2.0, "xanchor", 0.0, "yalign", 1.0));
        stockPositions.put("reset", Map.of());
        stockPositions.put("default", Map.of());
        for (Map.Entry<String, Map<String, Object>> entry : stockPositions.entrySet()) {
            String name = entry.getKey();
            RenPyTransformValue value = new RenPyTransformValue(name, entry.getValue());
            vars.registerInitValue(name, value);
            vars.registerValue("renpy.store." + name, value);
            vars.registerValue("renpy.exports." + name, value);
            sceneMgr.defineTransform(name, entry.getValue());
        }

        String[] families = {"t", "i", "f", "s", "h", "hf", "d", "l"};
        long[][] positions = {
                {640},
                {400, 880},
                {240, 640, 1040},
                {200, 493, 786, 1080}
        };
        Map<String, Object> frontProps = Map.of("xcenter", 640L, "yanchor", 1.0, "ypos", 1.03,
                "yoffset", 500L, "zoom", 1.6, "closeUpPreset", Boolean.TRUE);
        vars.registerInitValue("face", new RenPyTransformValue("face", frontProps));
        vars.registerInitValue("front", new RenPyTransformValue("front", frontProps));
        for (String family : families) {
            for (int group = 0; group < positions.length; group++) {
                for (int index = 0; index < positions[group].length; index++) {
                    String name = family + (group + 1) + (index + 1);
                    Map<String, Object> properties = new LinkedHashMap<>();
                    properties.put("xcenter", positions[group][index]);
                    properties.put("zoom", 0.75);
                    properties.put("yanchor", 1.0);
                    properties.put("ypos", 735L);
                    properties.put("yoffset", 0L);
                    if (family.equals("f")) properties.put("focusPreset", Boolean.TRUE);
                    vars.registerInitValue(name, new RenPyTransformValue(name, properties));
                    sceneMgr.defineTransform(name, properties);
                }
            }
        }
    }

    private void initializeCharacterWorkspace(Path resolvedGameDir, Path dataDir) {
        characterWorkspace = dataDir.resolve("characters").toAbsolutePath().normalize();
        originalCharacterDirectory = resolvedGameDir == null || resolvedGameDir.getParent() == null
                ? null : resolvedGameDir.getParent().resolve("characters").toAbsolutePath().normalize();
        originalCharacterDirectoryPresentAtStartup = originalCharacterDirectory != null
                && Files.isDirectory(originalCharacterDirectory);
        try {
            boolean workspaceExisted = Files.isDirectory(characterWorkspace);
            Files.createDirectories(characterWorkspace);
            Path sourceCharacters = originalCharacterDirectory;
            if (!workspaceExisted && sourceCharacters != null && Files.isDirectory(sourceCharacters)) {
                int copied = 0;
                for (String name : List.of("monika.chr", "sayori.chr", "natsuki.chr", "yuri.chr")) {
                    Path source = sourceCharacters.resolve(name);
                    Path target = characterWorkspace.resolve(name);
                    if (Files.isRegularFile(source)) {
                        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                        copied++;
                    }
                }
                log.accept("Character sandbox created: " + characterWorkspace
                        + " (copied " + copied + " canonical .chr files; originals unchanged)");
            } else {
                log.accept("Character sandbox: " + characterWorkspace
                        + (workspaceExisted ? " (existing workspace preserved; missing .chr files are not restored)"
                        : " (no loose source characters folder; empty workspace created)"));
            }
            Files.deleteIfExists(characterWorkspace.resolve(".dokicraft-seeded"));
        } catch (IOException e) {
            log.accept("Could not initialize character sandbox " + characterWorkspace + ": " + e.getMessage());
        }
    }

    private void installCharacterRestoreFunction() {
        if (originalCharacterDirectory == null || characterWorkspace == null) return;
        boolean hasCanonicalSource = List.of("monika.chr", "sayori.chr", "natsuki.chr", "yuri.chr")
                .stream().anyMatch(name -> Files.isRegularFile(originalCharacterDirectory.resolve(name)));
        if (!hasCanonicalSource) return;
        vars.vars.put("restore_all_characters", (PyCallable) (args, kwargs) -> {
            if (!args.isEmpty() || !kwargs.isEmpty())
                throw new RenPyException("TypeError: restore_all_characters() takes no arguments");
            restoreCanonicalCharacterFiles();
            return null;
        });
    }

    private void restoreCanonicalCharacterFiles() {
        if (originalCharacterDirectory == null || characterWorkspace == null) return;
        int copied = 0;
        List<String> missing = new ArrayList<>();
        try {
            Files.createDirectories(characterWorkspace);
            for (String name : List.of("monika.chr", "sayori.chr", "natsuki.chr", "yuri.chr")) {
                Path source = originalCharacterDirectory.resolve(name);
                if (!Files.isRegularFile(source)) { missing.add(name); continue; }
                Path target = characterWorkspace.resolve(name).normalize();
                if (!target.startsWith(characterWorkspace))
                    throw new IOException("invalid character destination: " + target);
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                copied++;
            }
            log.accept("restore_all_characters(): restored " + copied + " canonical .chr files into "
                    + characterWorkspace + (missing.isEmpty() ? "" : "; source files missing: " + String.join(", ", missing))
                    + " (original DDLC install unchanged)");
        } catch (IOException e) {
            throw new RenPyException("IOError: restore_all_characters() could not restore character files: " + e.getMessage());
        }
    }

    private static final List<String> DEBUG_FILES = List.of("resource-index.txt", "menu-resource-analysis.txt",
            "dokicraft-screen-audit.txt", "dokicraft-init-audit.txt", "dokicraft-audit-unregistered.txt", "traceback.txt");

    private static Path debugFile(Path dataDir, String name) {
        return dataDir.resolve("debug").resolve(name);
    }

    private void prepareDebugDir(Path dataDir) {
        try {
            Files.createDirectories(dataDir.resolve("debug"));
            for (String name : DEBUG_FILES) {
                Path old = dataDir.resolve(name);
                if (Files.isRegularFile(old))
                    Files.move(old, debugFile(dataDir, name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.accept("Cannot prepare the debug folder: " + e.getMessage());
        }
    }

    private void initializeRenPyConfig(Path resolvedGameDir, Path dataDir) {
        Path gameDir = resolvedGameDir;
        if (gameDir == null && cfg.ddlcPath() != null && !cfg.ddlcPath().isBlank()) {
            gameDir = DDLCResourceLoader.findGameDir(Paths.get(cfg.ddlcPath())).orElse(null);
        }
        if (gameDir != null) {
            gameDir = gameDir.toAbsolutePath().normalize();
            vars.config.setAttr("basedir", dataDir.toAbsolutePath().normalize().toString());
            vars.config.setAttr("gamedir", gameDir.toString());
            List<Object> archives = new ArrayList<>();
            try (var files = Files.list(gameDir)) {
                files.filter(Files::isRegularFile)
                        .map(p -> p.getFileName().toString())
                        .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".rpa"))
                        .sorted(Comparator.reverseOrder())
                        .map(n -> n.substring(0, n.length() - 4))
                        .forEach(archives::add);
            } catch (IOException e) {
                log.accept("Could not enumerate local Ren'Py archives: " + e.getMessage());
            }
            vars.config.setAttr("archives", archives);
        } else {
            Path fallbackDir = dataDir.toAbsolutePath().normalize();
            vars.config.setAttr("basedir", dataDir.toAbsolutePath().normalize().toString());
            vars.config.setAttr("gamedir", fallbackDir.toString());
            vars.config.setAttr("archives", new ArrayList<>());
        }
        vars.config.setAttr("savedir", dataDir.resolve("saves").toAbsolutePath().normalize().toString());
        cleanupLegacyFirstrunDuplicate(dataDir);
        initializeCharacterWorkspace(gameDir, dataDir);

        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean windows = osName.contains("win");
        boolean linux = osName.contains("linux");
        boolean macintosh = osName.contains("mac");
        vars.registerValue("renpy.config", vars.config);
        vars.registerValue("renpy.persistent", vars.persistent);
        vars.registerValue("renpy.windows", windows);
        vars.registerValue("renpy.game.preferences", new dev.dokicraft.renpy.PyObject() {
            @Override public Object getAttr(String name) {
                return name.equals("fullscreen") ? (Object) isFullscreen() : vars.vars.get("_preferences." + name);
            }
            @Override public void setAttr(String name, Object value) {
                if (name.equals("fullscreen")) setFullscreen(Py.truthy(value));
                else vars.vars.put("_preferences." + name, value);
            }
        });
        registerScreenEffects();
        vars.registerValue("renpy.linux", linux);
        vars.registerValue("renpy.macintosh", macintosh);
        vars.registerValue("renpy.android", Boolean.FALSE);
        vars.registerValue("renpy.ios", Boolean.FALSE);
        vars.registerValue("renpy.emscripten", Boolean.FALSE);
        vars.registerValue("renpy.mobile", Boolean.FALSE);
    }

    public void startInitialMenuMusic() {
        if (initialMenuMusicStarted || mode != Mode.MENU) return;
        initialMenuMusicStarted = true;
        if (audio.currentFile("music") == null) startMenuMusic();
    }

    public void tickAudio(double dt) {
        audio.tick(Math.max(0.0, dt));
    }

    private void startMenuMusic() {
        String music = menu.theme().music();
        if (music != null && resources.exists(music)) audio.play("music", music, 1.35, true, false);
    }

    private void loadScripts() {
        Set<String> available = new TreeSet<>(resources.list());
        Set<String> sourcePaths = new TreeSet<>();
        Set<String> compiledPaths = new TreeSet<>();
        for (String path : available) {
            if (path.endsWith(".rpy") && !path.equals(SampleAssets.SCRIPT_PATH)) sourcePaths.add(path);
            else if (path.endsWith(".rpyc")) compiledPaths.add(path);
        }

        compiledPaths.removeIf(compiled -> sourcePaths.contains(compiled.substring(0, compiled.length() - 1)));

        List<String> paths = new ArrayList<>();
        paths.addAll(sourcePaths);
        paths.addAll(compiledPaths);
        Collections.sort(paths);
        if (paths.isEmpty()) paths.add(SampleAssets.SCRIPT_PATH);

        script = new Script();
        RenPyParser parser = new RenPyParser(script);
        RpycScriptImporter compiledImporter = new RpycScriptImporter();
        screenAuditCollector = compiledImporter.screenAudit();
        for (String path : paths) {
            byte[] data = resources.read(path).orElse(null);
            if (data == null) {
                script.warnings.add(path + ": resource disappeared before it could be read");
                continue;
            }
            if (path.endsWith(".rpyc")) {
                try {
                    List<RpycCompiledScriptReader.CompiledSlot> slots = RpycCompiledScriptReader.read(data);
                    RpycCompiledScriptReader.CompiledSlot selected = slots.stream()
                            .filter(slot -> slot.number() == cfg.rpycSlot()).findFirst()
                            .orElseThrow(() -> new IOException("RPC2 slot " + cfg.rpycSlot() + " is not present"));
                    RpycScriptImporter.ImportResult result = compiledImporter.importSlot(script, path, selected);
                    log.accept("[rpyc] " + path + " slot " + cfg.rpycSlot() + ": imported "
                            + result.importedNodes() + ", skipped " + result.ignoredNodes());
                    int recoveredTotal = 0;
                    for (RpycCompiledScriptReader.CompiledSlot alternate : slots) {
                        if (alternate.number() == cfg.rpycSlot()) continue;
                        List<String> recovered = compiledImporter.importSupplementalLabels(script, path, alternate);
                        recoveredTotal += recovered.size();
                        if (!recovered.isEmpty()) {
                            log.accept("[rpyc-labels] " + path + " alternate slot " + alternate.number()
                                    + ": recovered " + recovered.size() + " global labels");
                        }
                    }
                    log.accept("[rpyc-labels] " + path + ": total alternate-slot labels recovered " + recoveredTotal);
                } catch (IOException | RuntimeException e) {
                    script.warnings.add(path + ": compiled script could not be imported: " + e.getMessage());
                }
            } else {
                parser.parse(path, new String(data, StandardCharsets.UTF_8));
            }
        }
        script.finish();
        script.warnings.forEach(w -> log.accept("[script] " + w));
        RenPyInterpreter candidate = new RenPyInterpreter(script, vars, sceneMgr);
        candidate.setJumpRedirect(this::redirectAct3AutoloadJump);
        DDLCResourceLoader.autoImages(resources).forEach(sceneMgr::autoDefineImage);
        vars.capturePreInitBaseline();
        writeInitAudit(candidate);
        candidate.runInit();
        ensureGlitchTextCompatibility();
        registerRenPyPersistentApi();
        registerRenPyErrorApi();
        sceneMgr.installStartupImageFallbacks(optionalPythonString("splash_message"));
        installCharacterRestoreFunction();
        registerRenPyPersistentApi();
        registerRenPyErrorApi();
        vars.captureInitStore();
        runUnregisteredReferenceAudit(candidate);
        if (!candidate.hasLabel(cfg.startLabel())) {
            String suffix = compiledPaths.isEmpty() ? "" : " (RPC2 slot " + cfg.rpycSlot() + " is configurable in config/dokicraft.json)";
            throw new RenPyException("Label '" + cfg.startLabel() + "' not found" + suffix);
        }
        interp = candidate;
    }


    private static final String DEFAULT_ACT2_NONUNICODE = "░▒▓█▙▚▞▛▜▝▗▖▘■□▪▫◆◇※۞";

    public static boolean shouldUseGhostMenu(long playthrough, java.util.Random random) {
        return playthrough == 1L && random != null && random.nextInt(64) == 0;
    }

    private void ensureGlitchTextCompatibility() {
        Object alphabet = vars.vars.get("nonunicode");
        if (alphabet == null) alphabet = vars.defined.get("nonunicode");
        if (!(alphabet instanceof CharSequence chars) || chars.length() == 0) {
            vars.vars.put("nonunicode", DEFAULT_ACT2_NONUNICODE);
            log.accept("[compat] nonunicode was missing/empty; installed Act 2 fallback alphabet");
        }

        Object helper = vars.vars.get("glitchtext");
        if (!(helper instanceof PyCallable)) helper = vars.defined.get("glitchtext");
        if (helper instanceof PyCallable) return;
        vars.vars.put("glitchtext", (PyCallable) (args, kwargs) -> {
            Object rawLength = kwargs.containsKey("length") ? kwargs.get("length") : (args.isEmpty() ? null : args.get(0));
            if (!(rawLength instanceof Number number))
                throw new RenPyException("TypeError: glitchtext() requires an integer length");
            int length = number.intValue();
            if (length < 0 || length > 4096)
                throw new RenPyException("ValueError: glitchtext length must be between 0 and 4096");
            Object source = vars.vars.get("nonunicode");
            if (!(source instanceof CharSequence seq) || seq.length() == 0) source = DEFAULT_ACT2_NONUNICODE;
            int[] points = source.toString().codePoints().toArray();
            StringBuilder result = new StringBuilder(length * 2);
            for (int i = 0; i < length; i++) result.appendCodePoint(points[vars.random().nextInt(points.length)]);
            return result.toString();
        });
        log.accept("[compat] glitchtext(length) fallback installed for Act 2 scripts");
    }

    private void beginStartupLabels() {
        if (interp == null) return;
        if (interp.hasLabel("before_main_menu")) startupLabels.add("before_main_menu");
        if (!menu.isGhostMenu() && interp.hasLabel("splashscreen")) startupLabels.add("splashscreen");
        if (startupLabels.isEmpty()) return;
        startupLabelsActive = true;
        startupLabelIndex = 0;
        log.accept("[startup] Prepared system labels; waiting for presentation/font warm-up: " + String.join(" -> ", startupLabels));
        if (startupPresentationReady) runNextStartupLabel();
    }

    public void markStartupPresentationReady() {
        if (startupPresentationReady) return;
        startupPresentationReady = true;
        if (startupLabelsActive && startupLabelIndex == 0) {
            log.accept("[startup] Presentation warm-up complete; starting splashscreen at t=0");
            runNextStartupLabel();
        }
    }

    private void runNextStartupLabel() {
        while (startupLabelsActive && !startupOverride && startupLabelIndex < startupLabels.size()) {
            String label = startupLabels.get(startupLabelIndex++);
            interp.start(label);
            log.accept("[startup] Enter " + label);
            try {
                if (processStartupResult(interp.step())) return;
            } catch (RenPyRestartSignal restart) {
                restartFromScript(restart);
                return;
            }
            if (startupOverride) return;
        }
        finishStartupLabels();
    }

    private boolean processStartupResult(Interaction result) {
        String jump = interp.lastJumpTarget();
        if (isQuickEndingLabel(jump)) quickEndingActive = true;
        if (jump != null && !startupOverride) {
            startupOverride = true;
            startupOverrideTarget = jump;
            log.accept("[startup] System label redirected to '" + jump + "'; normal menu startup is cancelled");
        }
        if (result instanceof Interaction.End) {
            if (startupOverride) finishStartupLabels();
            return false;
        }
        mode = Mode.GAME;
        current = result;
        switch (result) {
            case Interaction.Say say -> {
                sceneMgr.scene.commit();
                showSay(say);
            }
            case Interaction.Menu menuInteraction -> {
                sceneMgr.scene.commit();
                dialogue.menu(menuInteraction.caption(), menuInteraction.captionName(), menuInteraction.choices());
            }
            case Interaction.Pause pause -> {
                if (!pause.transition()) sceneMgr.scene.commit();
                pauseTimer = pause.seconds();
                if (pause.hard()) skipping = false;
            }
            case Interaction.PoemGame ignored -> startPoemGame();
            case Interaction.CallScreen ignored -> { callScreenFocus = -1; skipping = false; }
            case Interaction.End ignored -> { }
        }
        return true;
    }

    private static boolean isQuickEndingLabel(String label) {
        return label != null && label.equalsIgnoreCase("s_kill_early");
    }

    private void rememberQuickEndingRedirect() {
        if (interp == null) return;
        String jump = interp.lastJumpTarget();
        if (!isQuickEndingLabel(jump)) return;
        quickEndingActive = true;
        startupOverride = true;
        startupOverrideTarget = jump;
    }

    private void finishStartupLabels() {
        startupLabelsActive = false;
        startupStall = 0;
        dialogue.clear();
        if (startupOverride) {
            mode = Mode.GAME;
            current = null;
            sceneMgr.scene.commit();
            log.accept("[startup] Preserving alternate startup route" +
                    (startupOverrideTarget == null ? "" : " at '" + startupOverrideTarget + "'")
                    + "; DDLCMenu will not be shown");
            return;
        }
        current = null;
        mode = Mode.MENU;
        menu.show(DDLCMenu.Screen.MAIN);
        if (menu.isGhostMenu()) {
            if (resources.exists("bgm/ghostmenu.ogg")) {
                audio.play("music", "bgm/ghostmenu.ogg", 0, 0.35, true, false, false, 1.0);
                audio.setPitch("music", 0.72);
                log.accept("[menu] Act 2 ghost_menu easter egg selected (1/64); playing slowed ghostmenu.ogg");
            } else {
                log.accept("[menu] ghost_menu selected, but local bgm/ghostmenu.ogg was not found");
            }
        } else if (audio.currentFile("music") == null) startMenuMusic();
        log.accept("[startup] System labels returned normally; DDLCMenu is ready");
    }

    public boolean startupLabelsActive() { return startupLabelsActive; }
    public boolean releaseSetupRequired() { return releaseSetupRequired; }
    public boolean onboardingPending() { return onboardingActive; }
    public boolean launchesIntoDdlc() { return onboardingStore.launchesIntoDdlc(); }

    private OnboardingScreen.Info onboardingInfo() {
        String key;
        try { key = host.toggleKeyLabel(); } catch (RuntimeException e) { key = "O"; }
        return new OnboardingScreen.Info(ddlcFound, ddlcFoundPath, key == null || key.isBlank() ? "O" : key);
    }

    private void chooseLaunchMode(int index) {
        onboardingStore.choose(index == 1 ? OnboardingStore.DDLC : OnboardingStore.MINECRAFT);
        onboardingActive = false;
        if (index != 1) host.playMinecraft();
    }
    public boolean startupOverride() { return startupOverride; }

    private ScreenAuditCollector screenAuditCollector;

    private void writeScreenAudit() {
        if (screenAuditCollector == null || screenAuditCollector.isEmpty()) {
            log.accept("[screen-audit] no screens/transforms were found in the compiled scripts; no report written");
            return;
        }
        Path reportPath = debugFile(storage.dir(), "dokicraft-screen-audit.txt");
        try {
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, screenAuditCollector.render("Step 12.84"), StandardCharsets.UTF_8);
            log.accept("[screen-audit] Report written: " + reportPath + " (" + screenAuditCollector.sectionTitles().size() + " sections)");
        } catch (IOException e) {
            log.accept("[screen-audit] Could not write report: " + e.getMessage());
        }
    }

    private void writeInitAudit(RenPyInterpreter candidate) {
        writeScreenAudit();
        List<RenPyVariables.UnresolvedReference> unresolved = candidate.diagnoseInit();
        List<String> importerSkips = script.warnings.stream()
                .filter(w -> w.contains("skipped compiled") || w.contains("could not be imported")
                        || w.contains("unsupported"))
                .toList();
        List<String> report = new ArrayList<>();
        report.add("DokiCraft init audit");
        report.add("Imported init entries: " + script.init.size());
        report.add("Global labels: " + script.labels.size());
        report.add("Global label index (including supplemental alternate RPC2 slots):");
        for (Map.Entry<String, Node.Label> entry : script.labels.entrySet()) {
            Node.Label label = entry.getValue();
            Script.LabelOrigin origin = script.labelOrigins.get(entry.getKey());
            String originText = origin == null ? "source" : origin.source() + " (slot " + origin.slot() + ")";
            report.add("  " + entry.getKey() + " | " + label.file + ":" + label.line + " | " + originText);
        }
        report.add("Unresolved references: " + unresolved.size());
        report.add("");
        for (RenPyVariables.UnresolvedReference item : unresolved) {
            String line = item.location() + " | " + item.kind() + " | " + item.symbol()
                    + " | context: " + item.context();
            if (!item.arguments().isBlank()) line += " | args: " + item.arguments();
            report.add(line);
            log.accept("[init-audit] " + line);
        }
        report.add("");
        report.add("Importer skips / unsupported compiled nodes: " + importerSkips.size());
        for (String skipped : importerSkips) {
            report.add(skipped);
            log.accept("[init-audit][import-skip] " + skipped);
        }
        Path reportPath = debugFile(storage.dir(), "dokicraft-init-audit.txt");
        try {
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, String.join(System.lineSeparator(), report) + System.lineSeparator(),
                    StandardCharsets.UTF_8);
            log.accept("[init-audit] Report written: " + reportPath);
        } catch (IOException e) {
            log.accept("[init-audit] Could not write report: " + e.getMessage());
        }
        log.accept("[init-audit] Finished: " + unresolved.size() + " unresolved references, "
                + importerSkips.size() + " importer skips; strict init follows.");
    }

    private void runUnregisteredReferenceAudit(RenPyInterpreter candidate) {
        if (auditUnregisteredComplete) return;
        auditUnregisteredComplete = true;
        List<ScriptReferenceAuditor.Finding> findings = ScriptReferenceAuditor.audit(script, vars, sceneMgr);
        List<String> report = new ArrayList<>();
        report.add("DokiCraft unregistered script-reference audit");
        report.add("Script nodes: " + script.nodes.size() + "; labels: " + script.labels.size());
        report.add("Findings: " + findings.size());
        for (ScriptReferenceAuditor.Finding finding : findings) report.add(finding.toString());
        int visibleLimit = 72;
        for (int i = 0; i < Math.min(visibleLimit, findings.size()); i++)
            log.accept("[audit_unregistered] " + findings.get(i));
        if (findings.size() > visibleLimit)
            log.accept("[audit_unregistered] ... " + (findings.size() - visibleLimit)
                    + " additional entries are in dokicraft-audit-unregistered.txt");
        if (findings.isEmpty()) report.add("No unregistered static image/function/label references found.");
        Path reportPath = debugFile(storage.dir(), "dokicraft-audit-unregistered.txt");
        try {
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, String.join(System.lineSeparator(), report) + System.lineSeparator(),
                    StandardCharsets.UTF_8);
            log.accept("[audit_unregistered] Report written: " + reportPath);
        } catch (IOException e) {
            log.accept("[audit_unregistered] Could not write report: " + e.getMessage());
        }
        long act4Findings = findings.stream().filter(f -> f.file().contains("script-ch40")
                || f.file().contains("credits")).count();
        log.accept("[audit_unregistered] Finished: " + findings.size() + " findings total; "
                + act4Findings + " in Act 4/credits.");
    }

    public Mode mode() { return mode; }
    public DDLCMenu.Screen menuScreen() { return menu.screen(); }
    public DDLCMenu menu() { return menu; }
    public RenPyVariables variables() { return vars; }
    public Interaction currentInteraction() { return current; }
    public DDLCSceneManager sceneManager() { return sceneMgr; }
    public int currentDialogueCps() { return dialogue.currentCps(); }
    public DDLCDialogue dialogue() { return dialogue; }
    public ResourceProvider resources() { return resources; }
    public boolean isInterfaceHidden() { return interfaceHidden; }
    public void toggleInterfaceHidden() {
        if (releaseSetupRequired || isHardPauseActive()) return;
        interfaceHidden = !interfaceHidden;
        quickMenuHover = -1;
        log.accept("[ui] dialogue interface " + (interfaceHidden ? "hidden" : "shown"));
    }

    private static final int NAME_LENGTH = 12;
    private StringBuilder nameBuffer;

    public boolean textInputActive() { return nameBuffer != null; }
    public String typedName() { return nameBuffer == null ? "" : nameBuffer.toString(); }

    public void textTyped(int codepoint) {
        if (nameBuffer == null || nameBuffer.length() >= NAME_LENGTH) return;
        if ((codepoint >= 'a' && codepoint <= 'z') || (codepoint >= 'A' && codepoint <= 'Z'))
            nameBuffer.append((char) codepoint);
    }

    public void textBackspace() {
        if (nameBuffer != null && !nameBuffer.isEmpty()) nameBuffer.setLength(nameBuffer.length() - 1);
    }

    private boolean needsPlayerName() {
        if (!vars.persistent.map.containsKey("playername")) return false;
        Object name = vars.persistent.map.get("playername");
        return name == null || Py.str(name).isBlank();
    }

    private void finishEnterName() {
        if (nameBuffer == null || nameBuffer.isEmpty()) return;
        vars.persistent.map.put("playername", nameBuffer.toString());
        nameBuffer = null; modalLayout = null;
        persist();
        newGame();
    }

    public void newGame() {
        clearScreenEffects();
        restoreSayStyle(false);
        if (interp == null) { menu.setStatus("Cannot start: " + loadError); return; }
        if (needsPlayerName()) { nameBuffer = new StringBuilder(); modalLayout = null; return; }
        vars.resetStoreForNewGame();
        endingShown = false;
        introReplayLabel = null;
        rollbackBlocked = false; rollbackFixed = false; rollbackCheckpointData = null;
        rollbackCheckpointKeepsHistory = false; rollbackCheckpointSerial = 0;
        renpyContext.reset();
        retainAfterLoadRequested = false;
        retainAfterLoadBaseline = null;
        vars.vars.put("chapter", 0L);
        Object playerName = vars.persistent.map.get("playername");
        if (playerName != null) vars.vars.put("player", Py.str(playerName));
        vars.vars.put("_return", null);
        vars.vars.put("_window", Boolean.TRUE);
        vars.vars.put("_window_auto", Boolean.FALSE);
        sceneMgr.window(true);
        skipProbeActive = false;
        skipProbeAdvanceInProgress = false;
        interfaceHidden = false;
        ensurePoemState();
        registerRenPyPersistentApi();
        quickEndingActive = false;
        startupOverride = false;
        startupOverrideTarget = null;
        poemGame = null;
        poemPage = null;
        sceneMgr.scene.clearAll(); audio.stop("music", 0.30); audio.stop("menu-ui", 0); dialogue.clear(); current = null;
        vars.config.map.put("allow_skipping", Boolean.TRUE);
        vars.vars.put("allow_skipping", Boolean.TRUE);
        try { interp.start(cfg.startLabel()); } catch (RenPyException e) { fail(e); return; }
        mode = Mode.GAME; advance();
    }

    private boolean endingShown;

    private Interaction enforceUnskippable(Interaction next) {
        if (!(next instanceof Interaction.Pause pause) || pause.hard() || pause.transition() || pause.seconds() <= 0)
            return next;
        Object allow = vars.config.map.get("allow_skipping");
        boolean locked = !isActThree() && allow != null && !Py.truthy(allow)
                || interp.runningInLabelPrefix("yuri_kill", "yuri_exclusive2_2");
        if (!locked) return next;
        skipping = false;
        return new Interaction.Pause(pause.seconds(), false, true, pause.nodeId());
    }

    private void advance() {
        boolean consumeSkipProbe = skipProbeActive && !skipProbeAdvanceInProgress;
        if (consumeSkipProbe) skipProbeAdvanceInProgress = true;
        try {
            Interaction i = enforceUnskippable(interp.step());
            if (interp.runningInLabelPrefix("endgame")) {
                endingShown = true;
                dialogue.clear();
            } else if (endingShown) {
                restartFromScript(new RenPyRestartSignal(false, null,
                        interp.hasLabel("splashscreen") ? "splashscreen" : null, false));
                return;
            }
            refreshProcessList();
            if (startupLabelsActive) {
                if (!processStartupResult(i) && startupLabelsActive && !startupOverride) runNextStartupLabel();
                return;
            }
            processInteraction(i);
        } catch (RenPyRestartSignal restart) {
            restartFromScript(restart);
        } catch (RenPyException e) {
            rememberQuickEndingRedirect();
            fail(e);
        } finally {
            if (consumeSkipProbe) {
                skipProbeActive = false;
                skipProbeAdvanceInProgress = false;
            }
        }
    }

    private void restartFromScript(RenPyRestartSignal restart) {
        clearScreenEffects();
        if (numberValue(vars.persistent.map.get("playthrough"), 0L) >= 4L
                && vars.persistent.map.get("autoload") instanceof String route
                && (route.startsWith("ch30_") || route.startsWith("yuri_kill"))) {
            vars.persistent.map.put("autoload", null);
            log.accept("[restart] cleared Act 3 autoload route '" + route + "' before Act 4");
        }
        introReplayLabel = null;
        endingShown = false;
        processListRefreshed = false;
        persist();
        audio.stopAll();
        dialogue.clear();
        sceneMgr.scene.clearAll();
        poemGame = null; poemPage = null; current = null;
        skipping = false; skipAccum = 0; skipAfterChoice = false; autoMode = false; autoAdvanceTimer = 0;
        quickEndingActive = false; startupLabels.clear(); startupLabelIndex = 0;
        startupLabelsActive = false; startupOverride = false; startupOverrideTarget = null;
        rollbackBlocked = false; rollbackFixed = false; rollbackCheckpointData = null;
        rollbackCheckpointKeepsHistory = false; rollbackCheckpointSerial = 0;
        renpyContext.reset();
        retainAfterLoadRequested = false; retainAfterLoadBaseline = null;
        vars.clearPythonContinuation();
        vars.restorePreInitBaselineForRestart();
        vars.vars.put("chapter", 0L); vars.vars.put("_return", null);
        ensurePoemState();
        mode = Mode.MENU; menu.show(DDLCMenu.Screen.MAIN);
        try {
            RenPyInterpreter restarted = new RenPyInterpreter(script, vars, sceneMgr);
            restarted.setJumpRedirect(this::redirectAct3AutoloadJump);
            DDLCResourceLoader.autoImages(resources).forEach(sceneMgr::autoDefineImage);
            restarted.runInit();
            ensureGlitchTextCompatibility();
            installRenPyControlApis();
            registerRenPyPersistentApi();
            registerRenPyErrorApi();
            sceneMgr.installStartupImageFallbacks(optionalPythonString("splash_message"));
            installCharacterRestoreFunction();
            vars.captureInitStore();
            interp = restarted;
            String restartKind = restart.utter() ? "utter_restart" : "full_restart";
            if (restart.targetLabel() != null) {
                String target = restart.targetLabel();
                if (!restarted.hasLabel(target))
                    throw new RenPyException("Label not found after " + restartKind + ": " + target);
                startupLabels.clear();
                startupLabelIndex = 0;
                startupLabelsActive = false;
                if ("splashscreen".equals(target)) {
                    startupLabels.add(target);
                    startupLabelsActive = true;
                    startupLabelIndex = 0;
                    mode = Mode.GAME;
                    log.accept("[restart] " + restartKind + " -> splashscreen, then the main menu");
                    runNextStartupLabel();
                    return;
                }
                startupOverride = true;
                startupOverrideTarget = target;
                restarted.start(target);
                mode = Mode.GAME;
                log.accept("[restart] " + restartKind + " re-ran init and entered requested label '" + target
                        + "'" + (restart.save() ? " (save requested)" : "")
                        + (restart.transition() == null ? "" : " (transition accepted)")
                        + "; persistent progression retained");
                advance();
            } else {
                log.accept("[restart] " + restartKind
                        + " re-ran init and returned to startup; persistent progression retained"
                        + (restart.save() ? " (save requested)" : "")
                        + (restart.transition() == null ? "" : " (transition accepted)"));
                beginStartupLabels();
                if (!startupLabelsActive && mode == Mode.MENU && audio.currentFile("music") == null)
                    startMenuMusic();
            }
        } catch (RenPyRestartSignal nestedRestart) {
            log.accept("[restart] nested restart requested during init; keeping the menu available");
            mode = Mode.MENU; menu.show(DDLCMenu.Screen.MAIN);
        } catch (RenPyException e) {
            fail(e);
        }
    }

    private void showSay(Interaction.Say say) {
        int fixedCps = isActThree() && isMonikaSay(say) ? 30 : -1;
        String text = editedSayStyle() ? "{=edited}" + say.text() + "{/=}" : say.text();
        dialogue.say(say.name(), say.speaker().color, text, say.extend(), fixedCps);
    }

    private boolean editedSayStyle() {
        try { return Py.truthy(vars.eval("style.say_dialogue is style.edited")); }
        catch (RuntimeException ignored) { return false; }
    }

    private void restoreSayStyle(boolean edited) {
        try {
            if (vars.eval("style") instanceof dev.dokicraft.renpy.NamespaceObj style)
                style.map.put("say_dialogue", vars.eval("style." + (edited ? "edited" : "normal")));
        }
        catch (RuntimeException ex) { log.accept("[style] say_dialogue not restored: " + ex.getMessage()); }
    }

    private boolean isActThree() {
        return numberValue(vars.persistent.map.get("playthrough"), 0L) == 3L;
    }

    private boolean isMonikaSay(Interaction.Say say) {
        if (say == null) return false;
        if (containsMonika(say.name()) || containsMonika(say.speaker().imageTag)) return true;
        return say.speaker().name instanceof String speakerName && containsMonika(speakerName);
    }

    private static boolean containsMonika(String value) {
        return value != null && value.toLowerCase(Locale.ROOT).contains("monika");
    }

    private boolean isSkippingAllowed() {
        Object allow = vars.config.map.get("allow_skipping");
        boolean actThreeFirstTry = isActThree() && !Py.truthy(vars.persistent.map.get("tried_skip"));
        if (!actThreeFirstTry && allow != null && !Py.truthy(allow)) return false;
        Object skippingStore = vars.vars.get("_skipping");
        if (skippingStore != null && !Py.truthy(skippingStore)) return false;
        vars.config.map.put("skip_unseen", settings.skipUnseen);
        vars.config.map.put("skip_after_choices", settings.skipAfterChoices);
        vars.vars.put("_preferences.skip_unseen", settings.skipUnseen);
        vars.vars.put("_preferences.skip_after_choices", settings.skipAfterChoices);
        return true;
    }

    private boolean isHardPauseActive() {
        return current instanceof Interaction.Pause pause && pause.hard();
    }

    private boolean isPauseDismissible(Interaction.Pause pause) {
        if (pause.hard() || isScriptedCreditsPause(pause)) return false;
        return pause.transition() || pause.seconds() <= 0 || isPauseDismissAllowed();
    }

    private boolean isPauseDismissAllowed() {
        return !vars.vars.containsKey("_dismiss_pause") || Py.truthy(vars.vars.get("_dismiss_pause"));
    }

    private boolean isTypewriterAbortable(Interaction.Say say) {
        return !(isActThree() && isMonikaSay(say) && !Py.truthy(vars.config.map.get("developer")));
    }

    private void restoreSkippingForStory() {
        Object config = vars.config.map.get("allow_skipping"), wanted = vars.vars.get("allow_skipping");
        if (config == null || Py.truthy(config) || wanted == null || !Py.truthy(wanted)) return;
        if (isActThree() || interp == null || creditsLocked() || interp.runningInLabelPrefix("ch30", "ch40")) return;
        if (interp.runningInLabelPrefix("ch", "poemresponse", "natsuki_exclusive", "yuri_exclusive", "poem_"))
            vars.config.map.put("allow_skipping", Boolean.TRUE);
    }

    private boolean quickSkipDisabled() {
        return creditsLocked() || current instanceof Interaction.Menu || actThreeSkipLocked() || !isSkippingAllowed();
    }

    private boolean actThreeSkipLocked() {
        return isActThree() && Py.truthy(vars.persistent.map.get("tried_skip"));
    }

    private boolean isScriptedCreditsPause(Interaction.Pause pause) {
        return pause.seconds() > 0 && (creditsLocked() || isActThree() && interp != null
                && interp.runningInLabelPrefix("ch30_loop", "ch30_waitloop"));
    }

    private boolean creditsLocked() {
        return interp != null && interp.runningInLabelPrefix("credits", "postcredits");
    }

    private boolean quickMenuVisible() {
        if (creditsLocked() || poemPage != null) return false;
        if (interp != null && interp.runningInLabelPrefix("splashscreen")) return false;
        Object wanted = vars.vars.get("quick_menu");
        if (wanted != null && !Py.truthy(wanted)) return false;
        if (poemGame == null && !sceneMgr.windowVisible()) return false;
        return !interfaceHidden && mode == Mode.GAME && (poemPage != null || poemGame != null
                || current instanceof Interaction.Say || current instanceof Interaction.Menu
                || current instanceof Interaction.Pause pause && !pause.hard() && sceneMgr.windowVisible());
    }

    private void refreshConfiguredFonts() {
        try {
            List<String> fonts = new ArrayList<>();
            for (String expr : new String[]{"gui.default_font", "gui.name_font", "gui.interface_font"}) {
                try { Object v = vars.eval(expr); if (v instanceof String f && !f.isBlank()) fonts.add(f); }
                catch (RuntimeException ignored) { }
            }
            DDLCDialogue.setConfiguredFonts(fonts);
            Map<String, String> roles = new HashMap<>();
            fontOverride(roles, "name", "rifficfree-bold.ttf", "gui.name_font");
            fontOverride(roles, "quick", "aller_rg.ttf", "_stylefont_quick_button_text",
                    "gui.quick_button_text_font", "gui.button_text_font", "gui.interface_text_font", "gui.interface_font");
            fontOverride(roles, "menu", "aller_rg.ttf", "_stylefont_navigation_button_text",
                    "gui.button_text_font", "gui.interface_text_font", "gui.interface_font");
            dev.dokicraft.renderer.FontRoles.set(roles);
        } catch (RuntimeException ignored) { }
    }

    private void fontOverride(Map<String, String> roles, String role, String stock, String... expressions) {
        for (String expression : expressions) {
            try {
                if (vars.eval(expression) instanceof String font && !font.isBlank()
                        && !font.toLowerCase(java.util.Locale.ROOT).endsWith(stock)
                        && !font.toLowerCase(java.util.Locale.ROOT).endsWith("rifficfree-bold.ttf")
                        && resources.exists(font)) { roles.put(role, font); return; }
            } catch (RuntimeException notDefined) { }
        }
    }

    private boolean skipAfterChoice;

    private void processInteraction(Interaction interaction) {
        if (skipAfterChoice && current == null && !(interaction instanceof Interaction.Menu)) {
            skipAfterChoice = false;
            skipping = isSkippingAllowed() && !actThreeSkipLocked();
        }
        refreshConfiguredFonts();
        if (interaction instanceof Interaction.Say) restoreSkippingForStory();
        current = interaction;
        switch (interaction) {
            case Interaction.Say say -> { sceneMgr.scene.commit(); rememberLine(say); showSay(say); }
            case Interaction.Menu menuInteraction -> { sceneMgr.scene.commit(); dialogue.menu(menuInteraction.caption(), menuInteraction.captionName(), menuInteraction.choices()); skipAfterChoice = skipping && settings.skipAfterChoices; skipping = false; riggedMenu = "rigged_choice".equals(interp.displayMenuScreen()) || isRiggedMenu(menuInteraction.choices()); rigTimer = 0.0; if (riggedMenu) { rigLogged = false; log.accept("[rig] RigMouse armed for " + menuInteraction.choices()); } }
            case Interaction.Pause pause -> {
                if (!pause.transition()) sceneMgr.scene.commit();
                pauseTimer = pause.seconds();
                if (pause.hard()) skipping = false;
                if (pause.seconds() == 0) advance();
            }
            case Interaction.PoemGame ignored -> startPoemGame();
            case Interaction.CallScreen ignored -> { callScreenFocus = -1; skipping = false; }
            case Interaction.End ignored -> {
                poemGame = null;
                if (isFourthPlaythrough()) {
                    persist();
                    mode = Mode.GAME;
                    current = new Interaction.Pause(-1.0, false, true, -1);
                    pauseTimer = -1.0;
                    skipping = false; skipAccum = 0.0; autoMode = false; autoAdvanceTimer = 0.0;
                    dialogue.clear();
                    sceneMgr.scene.commit();
                    log.accept("[ending] Act 4 script completed; preserving the final credits/letter scene");
                } else {
                    persist();
                    toMain();
                }
            }
        }
    }

    private boolean isFourthPlaythrough() {
        return numberValue(vars.persistent.map.get("playthrough"), 0L) >= 3L;
    }

    private void fail(RenPyException e) {
        loadError = e.getMessage();
        log.accept("Runtime error: " + e.getMessage());
        menu.setStatus("Runtime error: " + e.getMessage());
        poemGame = null;
        startupLabelsActive = false;
        if (quickEndingActive) {
            startupOverride = true;
            if (startupOverrideTarget == null) startupOverrideTarget = "s_kill_early";
            mode = Mode.GAME;
            current = new Interaction.Pause(-1.0, false, true, -1);
            pauseTimer = 0;
            skipping = false;
            dialogue.clear();
            sceneMgr.scene.commit();
            log.accept("[startup] Error after entering s_kill_early; preserving END scene and suppressing DDLCMenu");
            return;
        }
        poemPage = null;
        startupOverride = false;
        startupOverrideTarget = null;
        mode = Mode.MENU; menu.show(DDLCMenu.Screen.MAIN); audio.stopAll(); dialogue.clear();
    }

    private void registerRenPyErrorApi() {
        vars.registerFunction("renpy.error", (a, k) -> {
            if (a.size() != 1 || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.error() expects exactly one message argument");
            String message = Py.str(a.get(0));
            writeRenPyTraceback(includeMissingSayoriContext(message));
            throw new RenPyException(message);
        });
    }

    private String includeMissingSayoriContext(String message) {
        if (originalCharacterDirectory == null || characterWorkspace == null) return message;
        Path original = originalCharacterDirectory.resolve("sayori.chr");
        Path sandboxed = characterWorkspace.resolve("sayori.chr");
        if (Files.isRegularFile(original) && !Files.isRegularFile(sandboxed)
                && (message == null || !message.toLowerCase(Locale.ROOT).contains("sayori.chr"))) {
            return (message == null ? "Ren'Py reported an uncaught error" : message)
                    + "\nMissing character file: sayori.chr";
        }
        return message;
    }

    private void writeRenPyTraceback(String message) {
        Path traceback = debugFile(storage.dir(), "traceback.txt");
        String text = "I'm sorry, but an uncaught exception occurred.\n\n"
                + "While running game code:\n"
                + "  DokiCraft Ren'Py compatibility runtime\n\n"
                + "Exception: " + (message == null ? "Unknown Ren'Py error" : message) + "\n";
        try {
            Files.createDirectories(traceback.getParent());
            Files.writeString(traceback, text, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            log.accept("[renpy] traceback written: " + traceback.toAbsolutePath().normalize());
        } catch (IOException e) {
            log.accept("[renpy] could not write traceback.txt: " + e.getMessage());
        }
    }

    public void renderStartupMenu(RenderBackend b, double dt) {
        dt = Double.isFinite(dt) ? Math.max(0.0, dt) : 0.0;
        stage = Stage.fit(b.width(), b.height(), 1280, 720);
        menu.update(dt);
        menu.render(b, stage);
    }

    public void render(RenderBackend b, double dt) {
        customCursorDrawn = false;
        dt = Double.isFinite(dt) ? Math.max(0.0, dt) : 0.0;
        boolean localDdlcCanvas = menu.theme().hasDdlcPresentation();
        int virtualWidth = localDdlcCanvas ? 1280 : cfg.virtualWidth();
        int virtualHeight = localDdlcCanvas ? 720 : cfg.virtualHeight();
        stage = Stage.fit(b.width(), b.height(), virtualWidth, virtualHeight);
        physicalWidth = Math.max(1, b.width()); physicalHeight = Math.max(1, b.height());
        if (onboardingActive) {
            onboardingScreen.render(b, stage, onboardingInfo());
            return;
        }
        if (releaseSetupRequired) {
            renderReleaseSetup(b);
            return;
        }
        audio.tick(dt);
        updateScreenEffects(dt);
        if (eyesTime >= 0) {
            updatePoemEyes(dt);
            return;
        }
        if (menu.screen() != lastScreen) { slotCache.clear(); lastScreen = menu.screen(); refreshConfiguredFonts(); }
        long currentPlaythrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
        menu.setActTwo(currentPlaythrough == 1L);
        menu.setMonikaVisible(currentPlaythrough != 3L && currentPlaythrough != 4L);
        menu.setGlitchNewGame(currentPlaythrough == 1L);
        switch (mode) {
            case MENU -> { menu.update(dt); menu.render(b, stage); }
            case GAME, GAME_MENU -> {
                if (mode == Mode.GAME) update(dt); else menu.update(dt);
                b.fill(0, 0, b.width(), b.height(), Theme.BLACK);
                Stage master = sceneMgr.layerStage("master", stage);
                float rotation = sceneMgr.layerRotation("master");
                if (rotation != 0f) b.pushRotation(rotation, master.x(master.vw() / 2f), master.y(master.vh() / 2f));
                bgRenderer.setResources(resources);
                bgRenderer.render(b, master, sceneMgr.scene);
                charRenderer.renderBeforeUi(b, master, sceneMgr.scene, currentSpeakerImageTag(), dt);
                bgRenderer.renderCovers(b, master, sceneMgr.scene);
                if (rotation != 0f) b.popRotation();
                if (poemPage != null) {
                    bgRenderer.renderNoiseOverlays(b, stage, sceneMgr.scene);
                    poemReadingRenderer.render(b, stage, poemPage.background(),
                            poemPage.title(), poemPage.text(), poemPage.font(), poemPage.showDismissHint());
                } else {
                    bgRenderer.renderNoiseOverlays(b, stage, sceneMgr.scene);
                    boolean choosing = current instanceof Interaction.Menu;
                    if (choosing) charRenderer.renderAboveUi(b, stage, sceneMgr.scene);
                    if (poemGame != null) {
                        poemRenderer.render(b, stage, poemGame);
                        if (poemGame.phase() == DDLCWordGame.Phase.INTRO)
                            renderModal(b, stage, POEM_INTRO_MESSAGE, List.of("OK"), 0);
                    }
                    else if (!endingShown && (choosing || sceneMgr.windowVisible()) && !interfaceHidden && !screenFx.windowsHidden())
                        dialogue.render(b, sceneMgr.layerStage("screens", stage), resources);
                    if (!choosing) charRenderer.renderAboveUi(b, stage, sceneMgr.scene);
                    bgRenderer.renderFront(b, stage, sceneMgr.scene, charRenderer);
                    if (screenFx.tearing()) screenFx.drawTear(b, master, torn -> {
                        bgRenderer.render(b, torn, sceneMgr.scene);
                        charRenderer.renderBeforeUi(b, torn, sceneMgr.scene, currentSpeakerImageTag(), 0);
                        bgRenderer.renderFront(b, torn, sceneMgr.scene, charRenderer);
                    });
                    screenFx.drawInvert(b, stage);
                }
                if (current instanceof Interaction.CallScreen callScreen)
                    renderCallScreen(b, stage, callScreen);
                if (mode == Mode.GAME_MENU) {
                    menu.render(b, stage);
                    if (bloodMenuTime > 0) drawFullImage(b, "gui/menu_bg_m.png", 0, 0, 1280, 720);
                }
            }
        }
        if (historyOpen) historyRenderer.render(b, stage, resources, historyEntries());
        else if (quickMenuVisible() && !interfaceHidden && !screenFx.windowsHidden()) renderQuickMenu(b, stage);
        if (mode == Mode.GAME) renderLetterbox(b);
        if (mode == Mode.GAME && isActThree()) logCosmosFlash();
        String canvas = b.width() + "x" + b.height();
        if (!canvas.equals(loggedCanvas)) {
            loggedCanvas = canvas;
            log.accept("[display] GUI canvas " + canvas + ", scale " + stage.scale() + ", bars " + stage.ox() + "," + stage.oy());
        }
        if ((skipping || screenFx.fakeSkip()) && mode == Mode.GAME)
            Draw.text(b, stage, "Skipping ▸▸▸", 16f, 14f, 20f, 0xFFFFFFFF, false, false, true);
        if (confirmOpen()) renderModal(b, stage, confirmMessage, dialogOnly ? List.of("OK") : List.of("Yes", "No"), confirmFocus);
        if (textInputActive()) renderModal(b, stage, "Please enter your name\n\n" + typedName() + "_", List.of("OK"), -1);
        if (ghostQuitTime > 0) {
            Draw.rect(b, stage, 0, 0, stage.vw(), stage.vh(), 0xFFFFFFFF);
            int[] art = b.imageSize("gui/menu_art_m_ghost.png");
            if (art != null) drawFullImage(b, "gui/menu_art_m_ghost.png", -100, -100, art[0] * 3.5f, art[1] * 3.5f);
        }
        if (eyesTime >= 0) drawPoemEyes(b);
        drawCustomCursor(b);
    }

    private void renderQuickMenu(RenderBackend backend, Stage st) {
        float total = QUICK_MENU_GAP * (QUICK_MENU_WIDTHS.length - 1);
        for (float width : QUICK_MENU_WIDTHS) total += width;
        float x = (st.vw() - total) * 0.5f;
        String font = dev.dokicraft.renderer.FontRoles.pick("quick", QUICK_MENU_FONT);
        for (int i = 0; i < QUICK_MENU_LABELS.length; i++) {
            boolean disabled = i == 1 && quickSkipDisabled();
            boolean hover = quickMenuHover == i && !disabled;
            boolean enabled = i == 2 && autoMode || i == 1 && skipping;
            int fill = disabled ? 0x66552222 : hover ? 0xFFFFCCCC : enabled ? 0xFFFFFFFF : 0xFF552222;
            float textWidth = Draw.widthWithFont(backend, st, font, QUICK_MENU_LABELS[i],
                    14f, false, false);
            float left = x + (QUICK_MENU_WIDTHS[i] - textWidth) * 0.5f;
            backend.textWithFont(font, QUICK_MENU_LABELS[i], st.x(left), st.y(QUICK_MENU_Y),
                    14f * st.scale(), fill, false, false, false);
            x += QUICK_MENU_WIDTHS[i] + QUICK_MENU_GAP;
        }
    }

    private int quickMenuHit(float x, float y) {
        if (!quickMenuVisible()) return -1;
        float vx = stage.vx(x), vy = stage.vy(y);
        if (vy < QUICK_MENU_HIT_Y || vy > QUICK_MENU_HIT_Y + QUICK_MENU_HIT_H) return -1;
        float total = QUICK_MENU_GAP * (QUICK_MENU_WIDTHS.length - 1);
        for (float width : QUICK_MENU_WIDTHS) total += width;
        float left = (stage.vw() - total) * 0.5f;
        for (int i = 0; i < QUICK_MENU_WIDTHS.length; i++) {
            float right = left + QUICK_MENU_WIDTHS[i];
            if (vx >= left - 3f && vx <= right + 3f) {
                if (i == 1 && quickSkipDisabled()) return -2;
                return i;
            }
            left = right + QUICK_MENU_GAP;
        }
        return -1;
    }

    private void activateQuickMenu(int index) {
        quickMenuHover = -1;
        switch (index) {
            case 0 -> openHistory();
            case 1 -> { if (!quickSkipDisabled()) setSkipping(!skipping); }
            case 2 -> { if (!creditsLocked()) setAutoForward(!autoMode); }
            case 3 -> openQuickMenuScreen(DDLCMenu.Screen.SAVE);
            case 4 -> openQuickMenuScreen(DDLCMenu.Screen.LOAD);
            case 5 -> openQuickMenuScreen(DDLCMenu.Screen.SETTINGS);
            default -> { }
        }
    }

    private static final String NO_SAVE_MESSAGE =
            "There's no point in saving anymore.\nDon't worry, I'm not going anywhere.";

    @Override public boolean interceptSave() {
        if (!isActThree() && (interp == null || !interp.runningInLabelPrefix("ch30"))) return false;
        menu.setStatus("");
        openDialog(NO_SAVE_MESSAGE, () -> { });
        return true;
    }

    private Path helpGameDir;

    @Override public boolean openHelp() {
        Optional<Path> readme = HelpFile.find(helpGameDir);
        if (readme.isEmpty()) return false;
        HelpFile.open(readme.get(), log);
        openDialog("The help file has been opened in your browser.", () -> { });
        return true;
    }

    private void openQuickMenuScreen(DDLCMenu.Screen screen) {
        if (mode == Mode.GAME) {
            skipping = false;
            mode = Mode.GAME_MENU;
            historyOpen = false;
            menu.setGameMenuContext(true);
            menu.show(DDLCMenu.Screen.SETTINGS);
        }
        if (mode == Mode.GAME_MENU) menu.openSubscreen(screen);
    }

    private List<?> historyEntries() {
        Object value = vars.vars.get("_history_list");
        return value instanceof List<?> list ? list : List.of();
    }

    private void openHistory() {
        skipping = false;
        historyReturnToGameMenu = mode == Mode.GAME_MENU;
        historyOpen = true;
        quickMenuHover = -1;
        historyRenderer.openAtNewest();
        mode = Mode.GAME_MENU;
        menu.setGameMenuContext(true);
        menu.show(DDLCMenu.Screen.HISTORY);
    }

    private void closeHistory() {
        historyOpen = false;
        quickMenuHover = -1;
        if (historyReturnToGameMenu) {
            mode = Mode.GAME_MENU;
            menu.setGameMenuContext(true);
            menu.show(DDLCMenu.Screen.SETTINGS);
        } else if (mode == Mode.GAME_MENU) {
            mode = Mode.GAME;
            menu.setGameMenuContext(false);
        }
        historyReturnToGameMenu = false;
    }

    private record CallScreenButton(String label, Object value) {}

    private void renderCallScreen(RenderBackend backend, Stage st, Interaction.CallScreen request) {
        String screen = request.screenName().toLowerCase(Locale.ROOT);
        if (screen.startsWith("poem_special")) {
            Draw.rect(backend, st, 0, 0, st.vw(), st.vh(), 0xD9000000);
            String asset = resolvePoemSpecialAsset(request);
            int[] size = backend.imageSize(asset);
            if (size != null && size.length >= 2 && size[0] > 0 && size[1] > 0) {
                float scale = Math.min(1160f / size[0], 650f / size[1]);
                float width = size[0] * scale, height = size[1] * scale;
                backend.image(asset, st.x((st.vw() - width) * 0.5f), st.y((st.vh() - height) * 0.5f),
                        width * st.scale(), height * st.scale(), 1f);
            } else {
                Draw.box(backend, st, 180, 90, 920, 540, 0xFFF8F4EA, 0xFFB88C9D, 3f);
                Draw.centered(backend, st, "Special poem", 640, 320, 32, 0xFF31232A, true, false);
            }
            Draw.centered(backend, st, "Click or press Enter to continue", 640, 682, 17,
                    0xFFEADFE4, false, false);
            return;
        }

        List<CallScreenButton> modalButtons = callScreenButtons(request);
        if (screen.contains("confirm") || screen.contains("dialog")) {
            renderModal(backend, st, Interpolation.apply(callScreenMessage(request), vars, null, 0),
                    modalButtons.stream().map(CallScreenButton::label).toList(),
                    modalButtons.size() == 1 ? -1 : callScreenFocus);
            return;
        }

        float panelX = 300f, panelY = 188f, panelW = 680f, panelH = 344f;
        boolean panelDrawn = false;
        String texture = "gui/frame.png";
        if (resources.exists(texture)) {
            int[] frameSize = backend.imageSize(texture);
            float drawW = panelW, drawH = panelH;
            if (frameSize != null && frameSize.length >= 2 && frameSize[0] > 0 && frameSize[1] > 0) {
                float scale = Math.min(panelW / frameSize[0], panelH / frameSize[1]);
                drawW = frameSize[0] * scale;
                drawH = frameSize[1] * scale;
            }
            panelDrawn = backend.image(texture, st.x((st.vw() - drawW) * 0.5f),
                    st.y((st.vh() - drawH) * 0.5f), drawW * st.scale(), drawH * st.scale(), 1f);
        }
        if (!panelDrawn) Draw.box(backend, st, panelX, panelY, panelW, panelH,
                0xFFF8EAF0, 0xFFB76589, 4f);

        String title = screen.contains("confirm") ? "Confirm" : screen.contains("dialog") ? "" : request.screenName();
        if (!title.isBlank()) Draw.centered(backend, st, title, 640, panelY + 28, 27,
                0xFF512B3B, true, false);
        List<String> lines = wrapCallScreenMessage(callScreenMessage(request), backend, st, 740f, 24f);
        float textY = panelY + (title.isBlank() ? 70f : 95f);
        float lineHeight = lines.size() > 5 ? 26f : 32f;
        if (lines.size() > 8) lineHeight = 24f;
        for (String line : lines) {
            Draw.centered(backend, st, line, 640, textY, 22, 0xFF382630, false, false);
            textY += lineHeight;
            if (textY > panelY + 245f) break;
        }

        List<CallScreenButton> buttons = callScreenButtons(request);
        if (buttons.isEmpty()) buttons = List.of(new CallScreenButton("Continue", null));
        callScreenFocus = Math.max(-1, Math.min(callScreenFocus, buttons.size() - 1));
        float gap = 24f;
        float total = buttons.size() * CALL_SCREEN_BUTTON_W + Math.max(0, buttons.size() - 1) * gap;
        float startX = (st.vw() - total) * 0.5f;
        float y = panelY + panelH - 88f;
        for (int i = 0; i < buttons.size(); i++) {
            float x = startX + i * (CALL_SCREEN_BUTTON_W + gap);
            boolean hovered = mouseVirtualX >= x && mouseVirtualX <= x + CALL_SCREEN_BUTTON_W
                    && mouseVirtualY >= y && mouseVirtualY <= y + CALL_SCREEN_BUTTON_H;
            boolean focused = i == callScreenFocus || hovered;
            Draw.box(backend, st, x, y, CALL_SCREEN_BUTTON_W, CALL_SCREEN_BUTTON_H,
                    focused ? 0xFFEBA4C1 : 0xFFF5C9DA,
                    focused ? 0xFF8F4265 : 0xFFB97794, 3f);
            Draw.centered(backend, st, buttons.get(i).label(), x + CALL_SCREEN_BUTTON_W * 0.5f,
                    y + 15f, 23, 0xFF38202D, true, false);
        }
    }

    private String callScreenMessage(Interaction.CallScreen request) {
        if (request.kwargs().get("message") instanceof String exact) return exact;
        String screenName = request.screenName().toLowerCase(Locale.ROOT);
        if ((screenName.equals("confirm") || screenName.equals("dialog")) && !request.args().isEmpty()
                && request.args().get(0) instanceof String first) return first;
        for (String key : List.of("message", "text", "prompt", "caption", "title")) {
            Object value = request.kwargs().get(key);
            if (value instanceof String text && !text.isBlank()) return text;
        }
        for (Object value : request.args())
            if (value instanceof String text && !text.isBlank() && !text.toLowerCase(Locale.ROOT).endsWith(".png"))
                return text;
        Object message = request.kwargs().get("message");
        return message == null ? request.screenName() : Py.str(message);
    }

    private List<String> wrapCallScreenMessage(String message, RenderBackend backend, Stage st,
                                                float maxWidth, float fontSize) {
        List<String> lines = new ArrayList<>();
        String normalized = message == null ? "" : message.replace("\r\n", "\n").replace('\r', '\n');
        for (String paragraph : normalized.split("\n", -1)) {
            if (paragraph.isBlank()) { lines.add(""); continue; }
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.strip().split("\\s+")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && Draw.width(backend, st, candidate, fontSize, false, false) > maxWidth) {
                    lines.add(line.toString());
                    line.setLength(0);
                    line.append(word);
                } else if (line.isEmpty()) {
                    line.append(word);
                } else {
                    line.append(' ').append(word);
                }
            }
            if (!line.isEmpty()) lines.add(line.toString());
        }
        return lines.isEmpty() ? List.of("") : lines;
    }

    private List<CallScreenButton> callScreenButtons(Interaction.CallScreen request) {
        String screen = request.screenName().toLowerCase(Locale.ROOT);
        if (screen.contains("confirm"))
            return List.of(new CallScreenButton("Yes", actionValue(request, "yes_action", 1, Boolean.TRUE)),
                    new CallScreenButton("No", actionValue(request, "no_action", 2, Boolean.FALSE)));
        if (screen.contains("dialog"))
            return List.of(new CallScreenButton("OK", actionValue(request, "ok_action", 1, null)));
        List<CallScreenButton> found = new ArrayList<>();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object arg : request.args()) collectReturnButtons(arg, null, found, visited, 0);
        for (Map.Entry<String, Object> entry : request.kwargs().entrySet())
            collectReturnButtons(entry.getValue(), entry.getKey(), found, visited, 0);
        if (found.isEmpty()) found.add(new CallScreenButton("Continue", null));
        return List.copyOf(found);
    }

    private static final Object QUIT_ACTION = new Object();

    private static Object actionValue(Interaction.CallScreen request, String keyword, int position, Object fallback) {
        Object value = request.kwargs().get(keyword);
        if (value == null && request.args().size() > position) value = request.args().get(position);
        if (!(value instanceof RenPyVariables.ScreenAction action)) return fallback;
        if (action.action().equals("Quit")) return QUIT_ACTION;
        if (!action.action().equals("Return")) return fallback;
        return !action.arguments().isEmpty() ? action.arguments().get(0) : action.keywords().get("value");
    }

    private ModalDialog.Layout modalLayout;
    private String confirmMessage;
    private Runnable confirmYes;
    private int confirmFocus = -1;

    public boolean confirmOpen() { return confirmMessage != null; }

    @Override public void requestMain() {
        if (mode == Mode.MENU) toMain();
        else openConfirm("Are you sure you want to return to the main menu?\nThis will lose unsaved progress.", this::toMain);
    }

    @Override public void requestQuit() {
        if (mode == Mode.MENU) quit();
        else openConfirm("Are you sure you want to quit?", this::quit);
    }

    private void openConfirm(String message, Runnable yes) {
        confirmMessage = message; confirmYes = yes; confirmFocus = -1; modalLayout = null; dialogOnly = false;
    }

    private boolean dialogOnly;
    private void openDialog(String message, Runnable ok) {
        openConfirm(message, ok);
        dialogOnly = true; confirmFocus = -1;
    }

    private void answerConfirm(boolean yes) {
        Runnable action = confirmYes;
        confirmMessage = null; confirmYes = null; modalLayout = null;
        if (yes && action != null) action.run();
    }

    private static final String POEM_INTRO_MESSAGE =
            "It's time to write a poem!\n\nPick words you think your favorite club member\n"
            + "will like. Something good might happen with\nwhoever likes your poem the most!";

    private void renderModal(RenderBackend b, Stage st, String message, List<String> labels, int focus) {
        modalLayout = ModalDialog.layout(b, st, message, labels);
        int hovered = -1;
        for (int i = 0; i < modalLayout.buttons().size(); i++)
            if (modalLayout.buttons().get(i).contains((float) mouseVirtualX, (float) mouseVirtualY)) hovered = i;
        ModalDialog.render(b, st, resources, thumbnailResources, modalLayout, labels, hovered >= 0 ? hovered : focus);
    }

    private int modalButtonAt(Stage st, float screenX, float screenY) {
        if (modalLayout == null) return -1;
        for (int i = 0; i < modalLayout.buttons().size(); i++)
            if (modalLayout.buttons().get(i).contains(st.vx(screenX), st.vy(screenY))) return i;
        return -1;
    }

    private void collectReturnButtons(Object value, String labelHint, List<CallScreenButton> output,
                                      Set<Object> visited, int depth) {
        if (value == null || depth > 8 || output.size() >= 12) return;
        if (value instanceof RenPyVariables.ScreenAction action) {
            if (action.action().equals("Return")) {
                Object result = !action.arguments().isEmpty() ? action.arguments().get(0)
                        : action.keywords().get("value");
                String label = labelHint == null || labelHint.isBlank()
                        ? "Option " + (output.size() + 1) : prettyScreenLabel(labelHint);
                output.add(new CallScreenButton(label, result));
            }
            return;
        }
        if (!visited.add(value)) return;
        if (value instanceof Map<?, ?> map) {
            Object text = firstMapValue(map, "text", "caption", "label", "title");
            String nestedLabel = text == null ? labelHint : Py.str(text);
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? nestedLabel : Py.str(entry.getKey());
                collectReturnButtons(entry.getValue(), key, output, visited, depth + 1);
            }
        } else if (value instanceof List<?> list) {
            if (list.size() >= 2 && list.get(0) instanceof String label
                    && list.get(1) instanceof RenPyVariables.ScreenAction) {
                collectReturnButtons(list.get(1), label, output, visited, depth + 1);
            } else {
                for (Object item : list) collectReturnButtons(item, labelHint, output, visited, depth + 1);
            }
        } else if (value instanceof Collection<?> values) {
            for (Object item : values) collectReturnButtons(item, labelHint, output, visited, depth + 1);
        }
    }

    private static Object firstMapValue(Map<?, ?> map, String... keys) {
        for (String key : keys) if (map.containsKey(key)) return map.get(key);
        return null;
    }

    private static String prettyScreenLabel(String value) {
        String label = value.replace('_', ' ').replace('-', ' ').trim();
        if (label.isEmpty()) return "Continue";
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    private String resolvePoemSpecialAsset(Interaction.CallScreen request) {
        List<String> candidates = new ArrayList<>();
        candidates.add(request.screenName());
        for (Object arg : request.args()) collectPoemSpecialCandidates(arg, candidates, 0);
        for (Map.Entry<String, Object> entry : request.kwargs().entrySet()) {
            if (entry.getKey().toLowerCase(Locale.ROOT).contains("poem")) candidates.add(entry.getKey());
            collectPoemSpecialCandidates(entry.getValue(), candidates, 0);
        }
        for (Map.Entry<String, Object> entry : vars.vars.entrySet())
            if (entry.getKey().toLowerCase(Locale.ROOT).contains("poem"))
                collectPoemSpecialCandidates(entry.getValue(), candidates, 0);
        for (Map.Entry<String, Object> entry : vars.defined.entrySet())
            if (entry.getKey().toLowerCase(Locale.ROOT).contains("poem"))
                collectPoemSpecialCandidates(entry.getValue(), candidates, 0);

        LinkedHashSet<String> paths = new LinkedHashSet<>();
        for (String candidate : candidates) {
            String lower = candidate.toLowerCase(Locale.ROOT).replace('\\', '/');
            java.util.regex.Matcher explicit = java.util.regex.Pattern
                    .compile("poem_special(?:/|\\\\)?(\\d+[ab]?)?", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(lower);
            if (lower.endsWith(".png") && lower.contains("poem_special/")) paths.add(ResourcePaths.normalize(lower));
            if (explicit.find() && explicit.group(1) != null)
                paths.add("images/poem_special/poem_special" + explicit.group(1) + ".png");
            if (candidate.matches("\\d+[ab]?"))
                paths.add("images/poem_special/poem_special" + candidate + ".png");
        }
        for (String path : paths) {
            String normalized = ResourcePaths.normalize(path);
            if (resources.exists(normalized)) return normalized;
        }
        for (String fallback : List.of("images/poem_special/poem_special1.png",
                "images/poem_special/poem_special10.png", "images/poem_special/poem_special11.png"))
            if (resources.exists(fallback)) return fallback;
        return "images/poem_special/poem_special1.png";
    }

    private static void collectPoemSpecialCandidates(Object value, List<String> output, int depth) {
        if (value == null || depth > 6 || output.size() > 64) return;
        if (value instanceof String text) output.add(text);
        else if (value instanceof Number number) output.add(Long.toString(number.longValue()));
        else if (value instanceof Map<?, ?> map) for (Object item : map.values())
            collectPoemSpecialCandidates(item, output, depth + 1);
        else if (value instanceof Collection<?> collection) for (Object item : collection)
            collectPoemSpecialCandidates(item, output, depth + 1);
    }

    private int callScreenButtonAt(Stage st, float screenX, float screenY, Interaction.CallScreen request) {
        List<CallScreenButton> buttons = callScreenButtons(request);
        String screenName = request.screenName().toLowerCase(Locale.ROOT);
        if (screenName.startsWith("poem_special")) return -1;
        if (screenName.contains("confirm") || screenName.contains("dialog")) return modalButtonAt(st, screenX, screenY);
        float vx = st.vx(screenX), vy = st.vy(screenY);
        float total = buttons.size() * CALL_SCREEN_BUTTON_W + Math.max(0, buttons.size() - 1) * 24f;
        float start = (st.vw() - total) * 0.5f;
        float top = 175f + 370f - 88f;
        for (int i = 0; i < buttons.size(); i++) {
            float left = start + i * (CALL_SCREEN_BUTTON_W + 24f);
            if (vx >= left && vx <= left + CALL_SCREEN_BUTTON_W
                    && vy >= top && vy <= top + CALL_SCREEN_BUTTON_H) return i;
        }
        return -1;
    }

    private void handleCallScreenMouse(Stage st, float x, float y, Interaction.CallScreen request) {
        if (request.screenName().toLowerCase(Locale.ROOT).startsWith("poem_special")) {
            completeCallScreen(null);
            return;
        }
        int selected = callScreenButtonAt(st, x, y, request);
        if (selected >= 0) completeCallScreenSelection(request, selected);
    }

    private void completeCallScreenSelection(Interaction.CallScreen request, int selected) {
        List<CallScreenButton> buttons = callScreenButtons(request);
        if (buttons.isEmpty()) { completeCallScreen(null); return; }
        int safe = Math.max(0, Math.min(selected, buttons.size() - 1));
        Object value = buttons.get(safe).value();
        if (value == QUIT_ACTION) { quit(); return; }
        completeCallScreen(value);
    }

    private void completeCallScreen(Object result) {
        if (interp == null || !(current instanceof Interaction.CallScreen)) return;
        interp.chooseCallScreen(result);
        current = null;
        dialogue.clear();
        callScreenFocus = -1;
        advance();
    }

    private void renderReleaseSetup(RenderBackend backend) {
        Draw.rect(backend, stage, 0, 0, 1280, 720, 0xFF17131D);
        Draw.centered(backend, stage, "DokiCraft needs your local DDLC game files", 640, 105,
                34, 0xFFFFEAF3, true, true);
        Draw.centered(backend, stage, "Doki Doki Literature Club is free on itch.io.", 640, 185,
                23, 0xFFF4DCE7, false, false);
        Draw.text(backend, stage, "1. Download and install DDLC from itch.io.", 260, 265, 22,
                0xFFFFFFFF, false, false, false);
        Draw.text(backend, stage, "2. Open config/dokicraft.json.", 260, 315, 22,
                0xFFFFFFFF, false, false, false);
        Draw.text(backend, stage, "3. Set \"ddlcPath\" to the DDLC installation folder or its game/ folder.",
                260, 365, 22, 0xFFFFFFFF, false, false, false);
        Draw.text(backend, stage, "4. Launch DokiCraft in a 1280×720 window for the intended layout.",
                260, 415, 22, 0xFFFFFFFF, false, false, false);
        Draw.box(backend, stage, 490, 535, 300, 68, 0xFFF5B6D1, 0xFFFFE7F1, 3);
        Draw.centered(backend, stage, "Play Minecraft", 640, 555, 27, 0xFF39212E, true, false);
        Draw.centered(backend, stage, "Valid local .rpa archives were not found in the configured game folder.",
                640, 650, 16, 0xFFCABBC5, false, false);
    }

    private boolean releasePlayButtonHit(float screenX, float screenY) {
        float x = stage.vx(screenX), y = stage.vy(screenY);
        return x >= 490f && x <= 790f && y >= 535f && y <= 603f;
    }

    private void startPoemGame() {
        try {
            List<DDLCWordGame.Word> words = loadPoemWords();
            long chapter = numberValue(vars.vars.get("chapter"), 0L);
            long playthrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
            boolean firstPoem = playthrough == 0L && chapter == 0L;
            boolean actTwo = playthrough == 1L || playthrough == 2L;
            boolean actThree = playthrough == 3L;
            poemGame = new DDLCWordGame(words, new Random(), firstPoem, actTwo, actThree);
            poemGame.configureStickers(playthrough == 2L, chapter,
                    Py.truthy(vars.persistent.map.get("seen_sticker")));
            if (actThree && vars.vars.get("m_name") instanceof String localizedName) poemGame.setMonikaName(localizedName);
            poemPage = null;
            dialogue.clear();
            skipping = false;
            sceneMgr.scene(List.of("bg", actThree ? "notebook_glitch" : "notebook"), List.of());
            sceneMgr.scene.commit();
            audio.stop("music", 0.35);
            Object track;
            try { track = vars.eval(actThree ? "audio.ghostmenu" : "audio.t4"); }
            catch (RuntimeException e) { track = actThree ? "bgm/ghostmenu.ogg" : null; }
            if (track instanceof String music) {
                String path = music.trim();
                while (path.startsWith("<") && path.contains(">")) path = path.substring(path.indexOf('>') + 1).trim();
                if (!path.isBlank() && resources.exists(path)) audio.play("music", path, 0.35, true, false);
            }
            log.accept("[poem] Native word-selection UI started with " + words.size()
                    + " local poem words; chapter=" + chapter + ", playthrough=" + playthrough
                    + (firstPoem ? ", intro shown" : ", intro skipped")
                    + (actTwo ? ", Sayori-only words filtered" : "")
                    + (actThree ? ", Act 3 Monika glitch words and notebook-glitch background" : ""));
        } catch (RuntimeException e) {
            poemGame = null;
            throw new RenPyException("Could not start poem minigame: " + e.getMessage());
        }
    }

    private List<DDLCWordGame.Word> loadPoemWords() {
        Object raw = vars.vars.get("full_wordlist");
        if (!(raw instanceof List<?> source))
            throw new RenPyException("full_wordlist was not initialized by the local DDLC scripts");
        List<DDLCWordGame.Word> result = new ArrayList<>();
        for (Object value : source) {
            if (!(value instanceof PyObject word)) continue;
            Object textValue = word.getAttr("word");
            Object sayori = word.getAttr("sPoint");
            Object natsuki = word.getAttr("nPoint");
            Object yuri = word.getAttr("yPoint");
            Object glitch = word.getAttr("glitch");
            result.add(new DDLCWordGame.Word(Py.str(textValue), Py.dbl(sayori), Py.dbl(natsuki),
                    Py.dbl(yuri), Py.truthy(glitch)));
        }
        if (result.size() < 200)
            throw new RenPyException("local poemwords.txt supplied only " + result.size() + " words; at least 200 are required");
        return result;
    }

    private void selectPoemWord(int index) {
        if (poemGame == null) return;
        boolean wasGlitched = poemGame.glitched();
        DDLCWordGame.Word selected = poemGame.choose(index);
        if (selected == null) return;
        if (poemGame.consumeRareSticker()) {
            vars.persistent.map.put("seen_sticker", Boolean.TRUE);
            persist();
        }
        String effect = "gui/sfx/select.ogg";
        if (!wasGlitched && poemGame.glitched()) {
            if (resources.exists("bgm/4g.ogg")) audio.play("music", "bgm/4g.ogg", 0.0, 0.0, true, false, false, 1.0, 0.0, 1.0);
            effect = null;
        } else if (wasGlitched) {
            effect = poemGame.takeBaa() ? "gui/sfx/baa.ogg" : "gui/sfx/select_glitch.ogg";
        }
        if (effect != null && resources.exists(effect)) audio.play("menu-ui", effect, 0, false, false);
        if (poemGame.isComplete()) completePoemGame();
    }

    private void completePoemGame() {
        if (poemGame == null || interp == null) return;
        double s = poemGame.sayoriPoints();
        double n = poemGame.natsukiPoints();
        double y = poemGame.yuriPoints();
        long poemIndex = numberValue(vars.vars.get("chapter"), 0L);
        long playthrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
        if (poemIndex < 0L) poemIndex = 0L;

        if (playthrough == 3L) {
            vars.vars.put("sPointTotal", 0.0);
            vars.vars.put("nPointTotal", 0.0);
            vars.vars.put("yPointTotal", 0.0);
            putIndexedList("poemwinner", poemIndex, "monika");
            vars.vars.put("poemgame_glitch", Boolean.FALSE);
            log.accept("[poem] Completed Act 3's Monika-only glitch poem; winner=monika");
            poemGame = null;
            allowSkippingAfterPoem();
            sceneMgr.scene.commit();
            interp.returnFromNativeCall("monika");
            advance();
            return;
        }

        Object selectedRoute = vars.vars.get("ch1_choice");
        String previousChoice = selectedRoute instanceof String route ? route : null;
        DDLCPoemScoring.Outcome outcome = DDLCPoemScoring.calculate(
                s, n, y, playthrough, poemIndex, previousChoice);
        if (playthrough == 0L && poemIndex == 1L && !outcome.routeBonusApplied()) {
            log.accept("[poem] ch1_choice unavailable or unsupported; second-poem route bonus was not applied");
        }
        s = outcome.sayori();
        n = outcome.natsuki();
        y = outcome.yuri();

        vars.vars.put("sPointTotal", s);
        vars.vars.put("nPointTotal", n);
        vars.vars.put("yPointTotal", y);
        String winner = outcome.winner();

        putIndexedList("poemwinner", poemIndex, winner);
        String initial = winner.substring(0, 1);
        String appealKey = initial + "_appeal";
        Object appeal = vars.vars.get(appealKey);
        vars.vars.put(appealKey, appeal instanceof Number number ? number.doubleValue() + 1.0 : 1.0);
        updatePoemAppeal("s_poemappeal", poemIndex, s);
        updatePoemAppeal("n_poemappeal", poemIndex, n);
        updatePoemAppeal("y_poemappeal", poemIndex, y);
        vars.vars.put("poemgame_glitch", Boolean.FALSE);
        log.accept("[poem] Completed 20 selections; winner=" + winner + " (Sayori=" + s
                + ", Natsuki=" + n + ", Yuri=" + y + ")");
        poemGame = null;
        vars.vars.put("seen_eyes_this_chapter", Boolean.FALSE);
        if (playthrough == 2L && vars.persistent.map.get("seen_eyes") == null && vars.random().nextInt(6) == 0) {
            startPoemEyes(winner);
            return;
        }
        finishPoemCall(winner);
    }

    private static final double EYES_FIRST = 1.2, EYES_STILL = 1.7, EYES_END = 2.95;
    private double eyesTime = -1.0;
    private String eyesWinner;

    private void finishPoemCall(String winner) {
        allowSkippingAfterPoem();
        sceneMgr.scene.commit();
        interp.returnFromNativeCall(winner);
        advance();
    }

    private void startPoemEyes(String winner) {
        eyesWinner = winner;
        eyesTime = 0.0;
        skipping = false;
        vars.vars.put("seen_eyes_this_chapter", Boolean.TRUE);
        vars.persistent.map.put("seen_eyes", Boolean.TRUE);
        persist();
        audio.stop("music", 0);
        if (resources.exists("sfx/eyes.ogg")) audio.play("sound", "sfx/eyes.ogg", 0, false, false);
    }

    private void updatePoemEyes(double dt) {
        eyesTime += dt;
        if (eyesTime < EYES_END) return;
        eyesTime = -1.0;
        audio.stop("sound", 0);
        finishPoemCall(eyesWinner);
    }

    private void drawPoemEyes(RenderBackend b) {
        Draw.rect(b, stage, 0, 0, stage.vw(), stage.vh(), 0xFF000000);
        if (eyesTime >= EYES_FIRST && eyesTime < EYES_STILL) {
            drawFullImage(b, "images/bg/eyes.png", 0, 0, 1280, 720);
            return;
        }
        float y = 720f * (1f - (float) ((eyesTime % 0.5) / 0.5));
        double cycle = eyesTime % 0.25;
        float x = cycle >= 0.1 && cycle < 0.15 ? 20f : 0f;
        drawFullImage(b, "images/bg/eyes.png", x, y, 1280, 720);
        drawFullImage(b, "images/bg/eyes.png", x, y + 720f, 1280, 720);
    }

    private void allowSkippingAfterPoem() {
        vars.config.map.put("allow_skipping", Boolean.TRUE);
        vars.vars.put("allow_skipping", Boolean.TRUE);
    }

    private static long numberValue(Object value, long fallback) {
        return value instanceof Number number ? number.longValue() : fallback;
    }

    @SuppressWarnings("unchecked")
    private void putIndexedList(String key, long index, Object value) {
        if (index < 0L || index > 64L)
            throw new RenPyException("IndexError: " + key + " index out of supported range: " + index);
        Object existing = vars.vars.get(key);
        List<Object> list;
        if (existing instanceof List<?> found) list = (List<Object>) found;
        else {
            list = new ArrayList<>(Arrays.asList(null, null, null));
            vars.vars.put(key, list);
        }
        while (list.size() <= index) list.add(null);
        list.set((int) index, value);
    }

    private void updatePoemAppeal(String key, long chapter, double score) {
        int value = score < 29.0 ? -1 : score > 45.0 ? 1 : 0;
        putIndexedList(key, chapter, (long) value);
    }

    private void ensurePoemState() {
        ensureThreeElementList("poemwinner", null);
        ensureThreeElementList("s_poemappeal", 0L);
        ensureThreeElementList("n_poemappeal", 0L);
        ensureThreeElementList("y_poemappeal", 0L);
    }

    @SuppressWarnings("unchecked")
    private void ensureThreeElementList(String key, Object defaultValue) {
        Object raw = vars.vars.get(key);
        List<Object> values;
        if (raw instanceof List<?> list) values = new ArrayList<>((List<Object>) list);
        else {
            values = new ArrayList<>();
            if (raw instanceof Map<?, ?> map) {
                for (int i = 0; i < 3; i++) {
                    Object value = map.get(i);
                    if (value == null) value = map.get((long) i);
                    if (value == null) value = map.get(Integer.toString(i));
                    values.add(value == null ? defaultValue : value);
                }
            }
        }
        while (values.size() < 3) values.add(defaultValue);
        if (values.size() > 3) values = new ArrayList<>(values.subList(0, 3));
        vars.vars.put(key, values);
    }

    private String currentSpeakerImageTag() {
        if (!(current instanceof Interaction.Say say) || say.speaker() == null) return null;
        CharacterDef speaker = say.speaker();
        if (speaker.imageTag != null && !speaker.imageTag.isBlank()) return speaker.imageTag;
        if (speaker.name instanceof String name && !name.isBlank()) return name;
        return say.name();
    }

    private void update(double dt) {
        enforceFinaleLock();
        if (!isSkippingAllowed() && skipping) { skipping = false; skipAccum = 0.0; }
        if (actThreeSkipLocked()) { skipping = false; skipAccum = 0.0; vars.config.map.put("allow_skipping", Boolean.FALSE); vars.config.map.put("skipping", Boolean.FALSE); }
        sceneMgr.scene.tick(dt);
        sceneMgr.tickBuiltinImages();
        if (isHardPauseActive()) { skipping = false; skipAccum = 0.0; }
        if (startupLabelsActive && !startupOverride && updateStartupStallGuard(dt)) return;
        if (creditsLocked()) { skipping = false; skipAccum = 0.0; autoMode = false; }
        if (poemGame != null) { poemGame.update(dt); return; }
        dialogue.update(dt);
        if (current instanceof Interaction.Menu && riggedMenu) updateRigMouse(dt);
        boolean skipPause = skipping && current instanceof Interaction.Pause s && !s.hard() && !isScriptedCreditsPause(s);
        if (current instanceof Interaction.Pause p && p.seconds() > 0 && !skipPause) {
            pauseTimer -= dt; if (pauseTimer <= 0) advance(); return;
        }
        if (current instanceof Interaction.Say && dialogue.autoAdvance()) { advance(); return; }
        if (current instanceof Interaction.Say say && !skipping && poemPage == null && !historyOpen && !confirmOpen()) {
            boolean noWait = say.text().contains("{nw}");
            if (current != timedLine) { timedLine = current; lineAge = 0.0; }
            lineAge += Math.max(0.0, dt);
            double delay = Math.max(0.0, settings.autoForwardTime) * (25 + dialogue.totalChars()) / 25.0;
            if (autoMode && (dialogue.isComplete() || dialogue.isWaitingClick())) {
                autoAdvanceTimer += Math.max(0.0, dt);
                if (autoAdvanceTimer >= delay) { autoAdvanceTimer = 0.0; clickAdvance(); return; }
            } else autoAdvanceTimer = 0.0;
            double limit = dialogue.typingSeconds() + (noWait ? 2.0 : delay + 3.0);
            if ((noWait || autoMode && !interfaceHidden) && lineAge >= limit && !dialogue.isWaitingClick()) {
                log.accept("[auto] forced advance after " + String.format(Locale.ROOT, "%.1f", lineAge)
                        + " s (nw=" + noWait + ", complete=" + dialogue.isComplete() + ")");
                lineAge = 0.0; advance(); return;
            }
        } else autoAdvanceTimer = 0.0;
        if (skipping) {
            skipAccum += dt;
            if (skipAccum >= 0.04) {
                skipAccum = 0;
                if (current instanceof Interaction.Say) {
                    if (isActThree() && interp.hasLabel("ch30_noskip")) actThreeSkipAttempt();
                    else if (!currentLineSeen && !settings.skipUnseen) skipping = false;
                    else { dialogue.click(); dialogue.click(); advance(); }
                } else if (current instanceof Interaction.Pause pause && !pause.hard() && !isScriptedCreditsPause(pause)) {
                    sceneMgr.scene.finishTransition(); poemPage = null; advance();
                }
            }
        }
    }

    private String loggedCanvas = "";
    private boolean cosmosBright;

    private void renderLetterbox(RenderBackend b) {
        int left = (int) Math.floor(stage.ox()), top = (int) Math.floor(stage.oy());
        int right = (int) Math.ceil(stage.x(stage.vw())), bottom = (int) Math.ceil(stage.y(stage.vh()));
        if (left <= 0 && top <= 0) return;
        b.nextLayer();
        if (left > 0) { b.fill(0, 0, left, b.height(), Theme.BLACK); b.fill(right, 0, b.width(), b.height(), Theme.BLACK); }
        if (top > 0) { b.fill(0, 0, b.width(), top, Theme.BLACK); b.fill(0, bottom, b.width(), b.height(), Theme.BLACK); }
    }

    private void logCosmosFlash() {
        var highlight = sceneMgr.scene.find("monika_bg_highlight");
        boolean bright = highlight != null
                && dev.dokicraft.renpy.AtlFunctions.monikaAlpha(sceneMgr.scene.clock - highlight.atlStart) > 0.5;
        if (bright && !cosmosBright) log.accept("[act3] cosmos flash peak (monika_bg_highlight is on the scene)");
        cosmosBright = bright;
    }

    private Interaction timedLine;
    private double lineAge;

    public void toggleSkipping() { setSkipping(!skipping); }
    public boolean isSkipping() { return skipping; }
    public boolean isAutoForward() { return autoMode; }

    private void setAutoForward(boolean on) {
        autoMode = on; autoAdvanceTimer = 0.0;
        vars.vars.put("_preferences.afm_enable", on);
        lineAge = 0.0;
        log.accept("[auto] auto-forward " + (on ? "on" : "off") + ", time " + settings.autoForwardTime + " s");
    }

    private boolean stopSkippingOnInput() {
        if (mode != Mode.GAME || !skipping) return false;
        setSkipping(false);
        return true;
    }

    private boolean currentLineSeen;
    private final Set<Object> seenLines = new HashSet<>();
    private List<Object> seenList;

    @SuppressWarnings("unchecked")
    private void rememberLine(Interaction.Say say) {
        Object stored = vars.persistent.map.get("_seen_lines");
        if (!(stored instanceof List<?>)) { stored = new ArrayList<>(); vars.persistent.map.put("_seen_lines", stored); }
        if (stored != seenList) { seenList = (List<Object>) stored; seenLines.clear(); seenLines.addAll(seenList); }
        Object key = (long) Objects.hash(say.nodeId(), say.text());
        currentLineSeen = !seenLines.add(key);
        if (!currentLineSeen) seenList.add(key);
    }

    private boolean updateStartupStallGuard(double dt) {
        long playthrough = numberValue(vars.persistent.map.get("playthrough"), 0L);
        if (playthrough < 3L || !(current instanceof Interaction.Pause pause)) { startupStall = 0; return false; }
        startupStall += Math.max(0.0, dt);
        boolean unbounded = pause.seconds() <= 0;
        if (unbounded && startupStall >= 0.6) {
            startupStall = 0;
            log.accept("[startup] Act 4 splash pause had no timeout; advancing it");
            sceneMgr.scene.finishTransition();
            advance();
            return true;
        }
        if (startupStall >= 20.0) {
            startupStall = 0;
            log.accept("[startup] Act 4 splash did not finish within 20s; showing the title menu");
            sceneMgr.scene.finishTransition();
            sceneMgr.scene.clearAll();
            finishStartupLabels();
            return true;
        }
        return false;
    }

    public void setSkipping(boolean s) {
        if (s && (finaleLocked() || eyesTime >= 0)) s = false;
        if (!s) {
            skipping = false;
            skipAccum = 0.0;
            return;
        }
        if (mode != Mode.GAME || creditsLocked() || !isSkippingAllowed() || isHardPauseActive()) {
            skipping = false;
            skipAccum = 0.0;
            return;
        }
        if (actThreeSkipLocked()) {
            skipping = false;
            skipAccum = 0.0;
            return;
        }
        if (isActThree() && current instanceof Interaction.Say && interp != null && interp.hasLabel("ch30_noskip")) {
            actThreeSkipAttempt();
            return;
        }
        if (isActThree() && current instanceof Interaction.Say probeSay && isMonikaSay(probeSay)) {
            skipping = false; skipAccum = 0.0; skipProbeActive = true;
            dialogue.clear(); advance();
            return;
        }
        skipping = true;
    }

    private void actThreeSkipAttempt() {
        skipping = false; skipAccum = 0.0; skipProbeActive = false;
        vars.persistent.map.put("tried_skip", Boolean.TRUE);
        vars.config.map.put("skipping", Boolean.FALSE);
        vars.config.map.put("allow_skipping", Boolean.FALSE);
        dialogue.clear();
        Object topic = vars.persistent.map.put("current_monikatopic", 0L);
        interp.interrupt("ch30_noskip", "ch30_loop", () -> vars.persistent.map.put("current_monikatopic", topic));
        advance();
    }

    public void advanceKeyRepeat() {
        if (mode != Mode.GAME) return;
        if (isActThree()) setSkipping(true);
    }

    public boolean skipLockedForGood() { return actThreeSkipLocked(); }

    public void mouseMoved(float x, float y) {
        mouseVirtualX = stage.vx(x);
        dev.dokicraft.renpy.AtlFunctions.setMouse(mouseVirtualX, stage.vy(y));
        mouseVirtualY = stage.vy(y);
        if (confirmOpen()) confirmFocus = -1;
        if (onboardingActive) { onboardingScreen.setHover(onboardingScreen.buttonAt(stage.vx(x), stage.vy(y))); return; }
        if (releaseSetupRequired) return;
        if (historyOpen) {
            menu.mouseMoved(stage, x, y);
            return;
        }
        quickMenuHover = quickMenuHit(x, y);
        if (mode == Mode.GAME && current instanceof Interaction.CallScreen callScreen) {
            int hit = callScreenButtonAt(stage, x, y, callScreen);
            callScreenFocus = hit;
        } else if (mode == Mode.GAME && poemPage != null) {
        } else if (mode == Mode.GAME && poemGame != null) {
            int selected = poemRenderer.choiceAt(stage, x, y, poemGame);
            poemGame.select(selected);
        } else if (mode == Mode.GAME) dialogue.hover(sceneMgr.layerStage("screens", stage), x, y);
        else menu.mouseMoved(stage, x, y);
    }
    public void mouseDragged(float x, float y) {
        if (releaseSetupRequired) return;
        if (historyOpen) { historyRenderer.drag(stage, y); menu.mouseDragged(stage, x, y); return; }
        if (mode == Mode.GAME && poemPage != null) poemReadingRenderer.mouseDragged(stage, x, y);
        else if (mode != Mode.GAME) menu.mouseMoved(stage, x, y);
    }
    public void mouseReleased() {
        if (historyOpen) { historyRenderer.release(); menu.release(); return; }
        if (mode == Mode.GAME && poemPage != null) poemReadingRenderer.mouseReleased();
        else if (mode != Mode.GAME) menu.release();
    }

    public boolean mouseScrolled(double verticalAmount) {
        if (releaseSetupRequired || isHardPauseActive()) return false;
        if (historyOpen) {
            historyRenderer.scroll(verticalAmount, historyEntries());
            return true;
        }
        if (mode == Mode.GAME && poemPage != null) {
            poemReadingRenderer.scroll(verticalAmount);
            return true;
        }
        return false;
    }

    public void mousePressed(float x, float y, int button) {
        if (textInputActive()) {
            if (button == 0 && modalButtonAt(stage, x, y) == 0) finishEnterName();
            return;
        }
        if (confirmOpen()) {
            int hit = button == 0 ? modalButtonAt(stage, x, y) : -1;
            if (hit >= 0) answerConfirm(hit == 0);
            else if (button == 1 && !dialogOnly) answerConfirm(false);
            return;
        }
        if (onboardingActive) {
            int hit = button == 0 ? onboardingScreen.buttonAt(stage.vx(x), stage.vy(y)) : -1;
            if (hit >= 0) chooseLaunchMode(hit);
            return;
        }
        if (releaseSetupRequired) {
            if (button == 0 && releasePlayButtonHit(x, y)) host.playMinecraft();
            return;
        }
        if (isHardPauseActive() && poemPage == null) return;
        if (historyOpen) {
            if (button == 0 && stage.vx(x) <= 350f) {
                menu.press(stage, x, y);
                if (menu.screen() != DDLCMenu.Screen.HISTORY) historyOpen = false;
            } else if (button == 0) historyRenderer.press(stage, x, y);
            return;
        }
        if (button == 0) {
            int quick = quickMenuHit(x, y);
            if (quick == -2) return;
            if (quick >= 0) { activateQuickMenu(quick); return; }
            if (!(current instanceof Interaction.Menu) && !historyOpen && stopSkippingOnInput()) return;
        }
        switch (mode) {
            case MENU, GAME_MENU -> {
                if (button == 0) menu.press(stage, x, y); else if (button == 1) menu.back();
                if (menu.screen() != DDLCMenu.Screen.HISTORY) historyOpen = false;
            }
            case GAME -> {
                if (button == 1) { toggleInterfaceHidden(); return; }
                if (current instanceof Interaction.CallScreen callScreen) {
                    if (button == 0) handleCallScreenMouse(stage, x, y, callScreen);
                    return;
                }
                if (button != 0) return;
                if (poemPage != null) {
                    if (poemReadingRenderer.mousePressed(stage, x, y)) return;
                    clickAdvance();
                    return;
                }
                if (poemGame != null) {
                    if (poemGame.phase() == DDLCWordGame.Phase.INTRO) {
                        if (modalButtonAt(stage, x, y) == 0) poemGame.begin();
                        return;
                    }
                    int selected = poemRenderer.choiceAt(stage, x, y, poemGame);
                    if (selected >= 0) selectPoemWord(selected);
                    return;
                }
                if (current instanceof Interaction.Menu) {
                    int idx = dialogue.choiceAt(sceneMgr.layerStage("screens", stage), x, y);
                    if (idx >= 0) { interp.choose(idx); dialogue.clear(); current = null; advance(); }
                } else clickAdvance();
            }
        }
    }

    public void key(VnKey k) {
        if (textInputActive()) {
            if (k == VnKey.ADVANCE) finishEnterName();
            else if (k == VnKey.MENU) { nameBuffer = null; modalLayout = null; }
            return;
        }
        if (confirmOpen() && dialogOnly) {
            if (k == VnKey.ADVANCE) answerConfirm(true);
            return;
        }
        if (confirmOpen()) {
            switch (k) {
                case UP -> confirmFocus = 0;
                case DOWN -> confirmFocus = 1;
                case ADVANCE -> answerConfirm(confirmFocus == 0);
                case MENU -> answerConfirm(false);
                default -> { }
            }
            return;
        }
        if (onboardingActive) {
            if (k == VnKey.ADVANCE) chooseLaunchMode(0);
            return;
        }
        if (releaseSetupRequired) {
            if (k == VnKey.ADVANCE || k == VnKey.MENU) host.playMinecraft();
            return;
        }
        if (k == VnKey.ADVANCE && !historyOpen && stopSkippingOnInput()) return;
        if (mode == Mode.GAME && poemPage != null && !historyOpen && k == VnKey.ADVANCE) { dismissPoemPage(); return; }
        if (isHardPauseActive()) return;
        if (historyOpen) {
            switch (k) {
                case UP -> historyRenderer.scroll(1, historyEntries());
                case DOWN -> historyRenderer.scroll(-1, historyEntries());
                case ADVANCE, MENU -> closeHistory();
            }
            return;
        }
        if (mode == Mode.GAME && current instanceof Interaction.CallScreen callScreen) {
            switch (k) {
                case UP -> callScreenFocus = Math.max(0, Math.max(0, callScreenFocus) - 1);
                case DOWN -> callScreenFocus = Math.min(callScreenButtons(callScreen).size() - 1,
                        Math.max(0, callScreenFocus) + 1);
                case ADVANCE -> completeCallScreenSelection(callScreen, callScreenFocus);
                case MENU -> {
                    String name = callScreen.screenName().toLowerCase(Locale.ROOT);
                    completeCallScreen(name.contains("confirm") ? Boolean.FALSE : null);
                }
            }
            return;
        }
        if (mode == Mode.GAME && poemGame != null) {
            switch (k) {
                case ADVANCE -> { if (poemGame.phase() == DDLCWordGame.Phase.INTRO) poemGame.begin(); else selectPoemWord(poemGame.selectedIndex()); }
                case UP -> poemGame.moveSelection(-1);
                case DOWN -> poemGame.moveSelection(1);
                case MENU -> openGameMenu();
            }
            return;
        }
        switch (k) {
            case MENU -> { if (mode == Mode.GAME) openGameMenu(); else if (!menu.back() && mode == Mode.GAME_MENU) mode = Mode.GAME; }
            case ADVANCE -> {
                if (mode != Mode.GAME) menu.activate();
                else if (current instanceof Interaction.Menu) {
                    int idx = dialogue.selectedChoice();
                    if (idx >= 0) { interp.choose(idx); dialogue.clear(); current = null; advance(); }
                } else clickAdvance();
            }
            case UP -> { if (mode != Mode.GAME) menu.moveFocus(-1); else if (current instanceof Interaction.Menu) dialogue.moveChoice(-1); }
            case DOWN -> {
                if (mode != Mode.GAME) menu.moveFocus(1);
                else if (current instanceof Interaction.Menu) dialogue.moveChoice(1);
                else clickAdvance();
            }
        }
    }

    private void dismissPoemPage() {
        poemPage = null;
        log.accept("[poem] sheet dismissed; waiting interaction: "
                + (current == null ? "none" : current.getClass().getSimpleName()));
        if (current instanceof Interaction.Pause pause && !isScriptedCreditsPause(pause)
                && (pause.transition() || pause.seconds() <= 0 || isPauseDismissAllowed())) {
            sceneMgr.scene.finishTransition();
            advance();
        } else if (current instanceof Interaction.CallScreen) completeCallScreen(null);
    }

    private boolean finaleLocked() {
        return vars.persistent.map.get("autoload") instanceof String route && route.startsWith("ch30_end");
    }

    private boolean finaleSkipHeld;

    private void enforceFinaleLock() {
        if (finaleLocked()) {
            finaleSkipHeld = true;
            skipping = false;
            skipAccum = 0.0;
            skipProbeActive = false;
            vars.vars.put("_skipping", Boolean.FALSE);
        } else if (finaleSkipHeld) {
            finaleSkipHeld = false;
            vars.vars.put("_skipping", Boolean.TRUE);
        }
    }

    private void clickAdvance() {
        if (eyesTime >= 0) return;
        if (finaleLocked()) {
            if (current instanceof Interaction.Say say && say.text().contains("{nw")) return;
            if (current instanceof Interaction.Pause pause && pause.seconds() > 0) return;
        }
        if (poemPage != null) { dismissPoemPage(); return; }
        if (current instanceof Interaction.CallScreen callScreen) {
            if (callScreen.screenName().toLowerCase(Locale.ROOT).startsWith("poem_special"))
                completeCallScreen(null);
            else completeCallScreenSelection(callScreen, callScreenFocus);
            return;
        }
        if (poemGame != null) return;
        if (current instanceof Interaction.Say say) { if (dialogue.click(isTypewriterAbortable(say))) advance(); }
        else if (current instanceof Interaction.Pause pause && isPauseDismissible(pause)) { sceneMgr.scene.finishTransition(); poemPage = null; advance(); }
    }

    private void openGameMenu() {
        if (isHardPauseActive()) return;
        skipping = false; historyOpen = false; mode = Mode.GAME_MENU;
        menu.setGameMenuContext(true);
        menu.show(DDLCMenu.Screen.SETTINGS);
        rollBloodMenu();
    }

    @Override public void resume() { historyOpen = false; mode = Mode.GAME; menu.setGameMenuContext(false); }
    @Override public void history() { openHistory(); }

    public void pauseForMinecraft() {
        if (suspendedToMinecraft) return;
        suspendedToMinecraft = true;
        skipping = false;
        audio.pauseAll(0.0);
        log.accept("[bridge] VN suspended for Minecraft; current line and audio positions retained");
    }

    public void resumeFromMinecraft() {
        if (!suspendedToMinecraft) return;
        suspendedToMinecraft = false;
        audio.unpauseAll(0.15);
        log.accept("[bridge] VN resumed at the retained interaction");
    }

    public boolean isSuspendedToMinecraft() { return suspendedToMinecraft; }

    @Override public void returnToMinecraft() {
        pauseForMinecraft();
        host.returnToMinecraftWorld();
    }

    @Override public void toMain() {
        quickEndingActive = false;
        startupOverride = false;
        startupOverrideTarget = null;
        persist(); mode = Mode.MENU; menu.show(DDLCMenu.Screen.MAIN); audio.stopAll();
        dialogue.clear(); current = null; skipping = false; poemPage = null; startMenuMusic();
    }
    @Override public void quit() {
        if (ghostQuitTime <= 0 && Py.truthy(vars.persistent.map.get("ghost_menu"))
                && resources.exists("gui/menu_art_m_ghost.png")) {
            ghostQuitTime = 0.15;
            return;
        }
        finishQuit();
    }
    private void finishQuit() {
        ghostQuitTime = 0;
        persist();
        try { storage.saveSettings(settings); } catch (IOException ignored) { }
        host.quit();
    }
    @Override public void settingsChanged() { try { storage.saveSettings(settings); } catch (IOException e) { log.accept("Cannot save settings: " + e.getMessage()); } }
    @Override public boolean isFullscreen() { return host.isFullscreen(); }
    @Override public void setFullscreen(boolean fullscreen) { host.setFullscreen(fullscreen); }

    @Override public int slotCount() { return DDLCStorage.SLOTS; }
    @Override public DDLCMenu.SlotInfo info(int slot) {
        return slotCache.computeIfAbsent(slot, s -> storage.readSlot(s).map(d -> new DDLCMenu.SlotInfo(false, d.title(),
                DateTimeFormatter.ofPattern("EEEE, MMMM dd yyyy, HH:mm", Locale.ENGLISH).format(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(d.time()), ZoneId.systemDefault())),
                registerThumbnail(s, d.time())))
                .orElse(new DDLCMenu.SlotInfo(true, "", "", null)));
    }

    private String registerThumbnail(int slot, long saveTime) {
        Optional<byte[]> png = storage.readThumbnail(slot);
        if (png.isEmpty()) return null;
        String key = "saves/thumbnails/slot-" + slot + "-" + saveTime + ".png";
        thumbnailResources.put(key, png.get());
        return key;
    }

    byte[] captureSceneThumbnail() {
        try {
            ThumbnailRenderer thumb = new ThumbnailRenderer(resources);
            Stage st = Stage.fit(ThumbnailRenderer.WIDTH, ThumbnailRenderer.HEIGHT, 1280, 720);
            thumb.fill(0, 0, ThumbnailRenderer.WIDTH, ThumbnailRenderer.HEIGHT, Theme.BLACK);
            bgRenderer.render(thumb, st, sceneMgr.scene);
            charRenderer.renderBeforeUi(thumb, st, sceneMgr.scene, null, 0.0);
            bgRenderer.renderNoiseOverlays(thumb, st, sceneMgr.scene);
            charRenderer.renderAboveUi(thumb, st, sceneMgr.scene);
            return thumb.toPng();
        } catch (RuntimeException e) {
            log.accept("[save] thumbnail capture failed: " + e);
            return null;
        }
    }

    private String titleOf(Interaction i) {
        if (i instanceof Interaction.Say s) {
            StringBuilder sb = new StringBuilder();
            for (RichText.Run r : RichText.parse(s.text()).runs()) sb.append(r.text());
            String t = sb.toString().replace('\n', ' ');
            return (s.name() != null ? s.name() + ": " : "") + t;
        }
        if (i instanceof Interaction.Menu m) return m.caption() != null ? m.caption() : "Choice";
        return "…";
    }

    @Override public void save(int slot) {
        if (interceptSave()) return;
        if (poemGame != null) { menu.setStatus("Saving is unavailable during the poem minigame"); return; }
        if (current == null || interp == null) { menu.setStatus("Nothing to save"); return; }
        try {
            RenPyInterpreter.ExecState st = interp.state();
            Map<String, Object> music = new LinkedHashMap<>();
            String mf = audio.currentFile("music");
            if (mf != null) { music.put("file", mf); music.put("loop", audio.currentLoop("music")); }
            storage.writeSlot(slot, new DDLCStorage.SaveData(DDLCStorage.VERSION, System.currentTimeMillis(), titleOf(current),
                    st.nodeId(), st.returnStack(), saveVars(), sceneMgr.snapshot(), music));
            storage.writeThumbnail(slot, captureSceneThumbnail());
            storage.savePersistent(vars.snapshotPersistent());
            persistentUnlinked = false;
            slotCache.remove(slot);
            menu.setStatus("Saved to slot " + slot);
        } catch (IOException e) { menu.setStatus("Save failed: " + e.getMessage()); log.accept("Save failed: " + e); }
    }

    private static final String SAVE_PLAYTHROUGH = "_dokicraft_playthrough";
    private static final String SAVE_EDITED_STYLE = "_dokicraft_edited_say";

    private Map<String, Object> saveVars() {
        Map<String, Object> snapshot = new LinkedHashMap<>(vars.snapshotVars());
        snapshot.put(SAVE_PLAYTHROUGH, numberValue(vars.persistent.map.get("playthrough"), 0L));
        snapshot.put(SAVE_EDITED_STYLE, editedSayStyle());
        return snapshot;
    }

    private boolean isStaleActOneSave(DDLCStorage.SaveData d) {
        if (interp.hasLabel("after_load") && d.vars().get("anticheat") instanceof Number held
                && vars.persistent.map.get("anticheat") instanceof Number expected
                && held.longValue() != expected.longValue()) return false;
        long now = numberValue(vars.persistent.map.get("playthrough"), 0L);
        if (now != 1L && now != 2L) return false;
        if (d.vars().get(SAVE_PLAYTHROUGH) instanceof Number saved) return saved.longValue() == 0L;
        Object current = vars.persistent.map.get("anticheat"), saved = d.vars().get("anticheat");
        return current instanceof Number c && c.longValue() != 0L
                && saved instanceof Number s && s.longValue() != c.longValue();
    }

    private void rejectCorruptSave(int slot) {
        log.accept("[load] slot " + slot + " is an Act 1 save; sayori.chr is gone");
        openDialog("File error: \"characters/sayori.chr\"\n\nThe file is missing or corrupt.",
                () -> openDialog("The save file is corrupt. Starting a new game.", () -> { toMain(); newGame(); }));
    }

    @SuppressWarnings("unchecked")
    @Override public void load(int slot) {
        Optional<DDLCStorage.SaveData> od = storage.readSlot(slot);
        if (od.isEmpty() || interp == null) return;
        DDLCStorage.SaveData d = od.get();
        try {
            if (d.version() > DDLCStorage.VERSION) { menu.setStatus("Save from a newer version"); return; }
            if (isStaleActOneSave(d)) { rejectCorruptSave(slot); return; }
            audio.stopAll(); dialogue.clear(); poemGame = null;
            introReplayLabel = null;
            Map<String, Object> restoredVars = new LinkedHashMap<>(d.vars());
            if (retainAfterLoadRequested && retainAfterLoadBaseline != null) {
                Map<String, Object> liveVars = vars.snapshotVars();
                for (Map.Entry<String, Object> entry : liveVars.entrySet()) {
                    String key = entry.getKey();
                    if (!Objects.deepEquals(retainAfterLoadBaseline.get(key), entry.getValue()))
                        restoredVars.put(key, entry.getValue());
                }
                log.accept("[load] retain_after_load preserved "
                        + Math.max(0, restoredVars.size() - d.vars().size())
                        + " changed store values (rollback-to-statement replay is not implemented)");
                retainAfterLoadRequested = false;
                retainAfterLoadBaseline = null;
            }
            restoredVars.remove(SAVE_PLAYTHROUGH);
            restoreSayStyle(Boolean.TRUE.equals(restoredVars.remove(SAVE_EDITED_STYLE)));
            vars.restoreVars(restoredVars);
            rollbackBlocked = false; rollbackFixed = false;
            if (!vars.vars.containsKey("_return")) vars.vars.put("_return", null);
            ensurePoemState();
            sceneMgr.restore((List<Object>) (Object) d.scene());
            if (d.music() != null && d.music().get("file") instanceof String f)
                audio.play("music", f, 0, Boolean.TRUE.equals(d.music().get("loop")), false);
            interp.restore(new RenPyInterpreter.ExecState(d.nodeId(), d.stack()));
            clearScreenEffects();
            if (interp.hasLabel("after_load")) interp.callAfterRestore("after_load");
            vars.config.map.put("allow_skipping", Boolean.TRUE);
            mode = Mode.GAME; skipping = false;
            advance();
        } catch (RenPyException | ClassCastException e) { menu.setStatus("Load failed: " + e.getMessage()); log.accept("Load failed: " + e); mode = Mode.MENU; menu.show(DDLCMenu.Screen.MAIN); }
    }

    private void savePersistentFromScript() {
        try {
            storage.savePersistent(vars.snapshotPersistent());
            persistentUnlinked = false;
            log.accept("[persistent] Ren'Py persistent state saved");
        } catch (IOException e) {
            log.accept("[persistent] Cannot save Ren'Py persistent state: " + e.getMessage());
            throw new RenPyException("IOError: could not save persistent data: " + e.getMessage());
        }
    }

    private void persist() {
        if (persistentUnlinked) return;
        try { storage.savePersistent(vars.snapshotPersistent()); }
        catch (IOException e) { log.accept("Cannot save persistent: " + e.getMessage()); }
    }

    @Override public void close() { persist(); audio.stopAll(); try { audioBackend.close(); } catch (Exception ignored) { } resources.close(); }
}
