# DokiCraft architecture

DokiCraft is a Fabric client mod for Minecraft 26.3. It loads a user's local DDLC installation, imports its Ren'Py scripts and resources, and runs the supported game logic in a Java runtime. It does not embed CPython or the original Ren'Py engine: `dev.dokicraft.renpy` is a Java compatibility implementation for the subset this project uses.

## Modules and build

The Gradle build has five Java modules. `common` is the engine/application layer shared by the Minecraft adapter; `fabric` is the Minecraft-specific client adapter. The other three modules separate the script runtime, resource readers, and VN renderer.

| Module | Package root | Responsibility |
| --- | --- | --- |
| `renpy` | `dev.dokicraft.renpy` | Ren'Py/Python-subset parser, AST, interpreter, values, built-ins, ATL parser/evaluator, and `ScriptHost` interface. |
| `resources` | `dev.dokicraft.resources` | Resource providers, RPA archives, RPYC containers/pickle decoding, and resource discovery. |
| `renderer` | `dev.dokicraft.renderer` | Minecraft-independent VN drawing API, DDLC UI renderers, scene/sprite/transform models, and character composite drawing. |
| `common` | `dev.dokicraft.engine` | `VnSession`, `DDLCSceneManager`, storage, config, script import, compatibility APIs, audio mixer, and engine tests. Depends on `renpy`, `resources`, and `renderer`. |
| `fabric` | `dev.dokicraft.fabric` | Fabric entry point, Minecraft screens/input, `RenderBackend` implementation, texture upload/cache, OpenAL audio, folder selection, and Mod Menu config screen. |

The root `build.gradle` applies `java-library` to every module except `fabric`. Shared modules compile with a Java 25 toolchain and `--release 21`; `fabric` compiles against Minecraft 26.3 with Java 25. `fabric/build.gradle` includes the outputs of the four library modules in the mod JAR.

Useful commands (run from the repository root):

```sh
gradle :fabric:build                 # Fabric mod JAR: fabric/build/libs/
gradle :common:selfTest              # EngineSelfTest
gradle :common:rpycImportSelfTest    # RPYC import/interpreter/session test
gradle :resources:rpycSelfTest       # RPC2/pickle reader test
gradle :common:dumpIndex -PgameDir="/path/to/DDLC/game"
gradle :common:inspectMenuResources -PgameDir="/path/to/DDLC/game"
gradle check                         # module checks and registered self-tests
```

`common/build.gradle` also registers focused `step...SelfTest` tasks for compatibility regressions. The `dumpIndex` and `inspectMenuResources` tasks accept optional `-PindexOut=...` and `-PanalysisOut=...` output paths respectively.

## Resource and script loading

### Resource providers and `.rpa`

`DDLCResourceLoader.open(...)` locates the configured DDLC `game/` directory (or checks the platform's Steam locations), adds a `DirectoryProvider` for loose files, then opens readable `.rpa` files as `RpaProvider`s. Extra archives are ordered ahead of the stock `audio.rpa`, `fonts.rpa`, `images.rpa`, and `scripts.rpa`; the providers are wrapped by `CompositeProvider`. `VnSession` inserts its in-memory thumbnail provider at the front of that provider list.

`RpaProvider` reads `RPA-2.0` and `RPA-3.0` headers, inflates and decodes the archive index, applies the RPA-3.0 XOR key to offsets and lengths, and retains each entry's offset, length, and optional prefix. Resource bytes are read lazily through a `RandomAccessFile`; the archive is not unpacked to disk. The index decoder is `Unpickler`.

`CompositeProvider` normalizes paths through `ResourcePaths`, searches providers in order, and resolves a few Ren'Py path variants: image `_ru` alternatives, optional `game/` prefixes, and font lookup by filename. `DDLCResourceLoader.autoImages(...)` derives image-name aliases from discovered image paths so scripts can refer to files using Ren'Py-style image names.

### `.rpyc` and `.rpy` pipeline

`VnSession.loadScripts()` lists resources and prefers a compiled `.rpyc` when a matching source `.rpy` exists. Remaining source scripts are parsed by `RenPyParser`; compiled scripts follow this path:

1. `RpycContainerReader` validates the `RENPY RPC2` header and slot table, checks slot ranges/overlap/limits, and inflates the selected slot.
2. `RpycPickleReader` decodes the Ren'Py pickle stream into Java values and `PyObject`s. It accepts the supported pickle protocol/opcodes and limits stream size, opcode count, and container sizes; it does not instantiate arbitrary Python classes. The expected script root is `(metadata map, statements list)`.
3. `RpycCompiledScriptReader` exposes decoded slots and statement summaries.
4. `RpycScriptImporter` maps supported `renpy.ast.*` objects into the engine's `Node` tree and registers labels/init blocks in `Script`. Unsupported node types are counted/ignored or reported as warnings rather than executed as native Python objects.
5. `RenPyInterpreter` runs init blocks and labels using `RenPyVariables`, `PyParser`, and the `ScriptHost` callbacks implemented by `VnSession`/`DDLCSceneManager`.

The configured `rpycSlot` selects the primary compiled slot. `RpycScriptImporter.importSupplementalLabels(...)` also recovers global labels from other slots. The importer records screen-related information through `ScreenAuditCollector`; this is not equivalent to full Ren'Py Screen Language support.

## Scene, assets, ATL, and screens

`RenPyInterpreter` turns script statements such as `scene`, `show`, `hide`, `with`, and transform/image definitions into `ScriptHost` calls. `VnSession` supplies the host-facing Ren'Py APIs; `DDLCSceneManager` resolves image names and displayables, creates `Sprite`/`ImageSource` state, manages layers and transitions, and updates `SceneState`.

`ImageValue` represents file images, solids, composites, color-matrix images, text, cue sequences, and animated frames. `ColorMatrixBaker` can rasterize derived composite/color-matrix values into PNG resources stored in the session's `MemoryProvider`. `renderer.scene.ImageSource` carries the drawable source and its layers; `Sprite` carries placement, alpha, transform and timing state. `SceneState` tracks the active sprites, ordering, and scene changes.

Character images are commonly layered face/body composites. `renderer.Composite` recognizes character compositions whose layers all belong to one of `sayori`, `natsuki`, `yuri`, or `monika`, and routes them through `RenderBackend.imageComposite(...)` at the character canvas size (normally 960×960). Other composites can be drawn layer-by-layer. In Fabric, `FabricRenderBackend` delegates composition to `TextureCache`, which decodes source layers, draws them into a `BufferedImage`, uploads a Minecraft texture, and caches the result. Transformed/ATL variants use the transformed composite cache path.

ATL is parsed by `AtlParser` into `AtlStmt` nodes and compiled by `AtlProgram`. The program evaluates time-dependent properties (including interpolation, pause, repeat, parallel blocks, and named references) into a property map. `renderer.scene.Transform` holds the compiled programs; `SceneState` records each sprite's ATL start time, and renderers evaluate the transform as the scene clock advances. `AtlFunctions` supplies supported time-based functions used by DDLC effects. The property set and function set are deliberately finite; this is a Ren'Py subset, not the complete ATL implementation.

Screen handling is also partial. `RenPyParser` recognizes some `call screen`, `show screen`, and `hide screen` forms, but explicitly skips unimplemented screen definitions/calls. The built-in `call screen` compatibility path in `VnSession` delegates to `RenPyInterpreter.callScreen(...)`; script screens such as `confirm`, `dialog`, and `poem_special*` receive special handling. `show_screen`/`hide_screen` currently support a small set of DDLC effects (`tear`, `invert`, and `fake_skip_indicator`). Do not assume arbitrary `.rpy` Screen Language layouts are rendered.

The Minecraft-independent drawing contract is `renderer.RenderBackend`. DDLC-specific classes such as `DDLCDialogue`, `DDLCMenu`, `DDLCBackgroundRenderer`, `DDLCCharacterRenderer`, and `DDLCWordGameRenderer` draw through that interface.

## State, saves, file access, and OS compatibility

`RenPyVariables` owns script namespaces, including `persistent`. At session startup, `VnSession` restores `persistent` from `DDLCStorage.loadPersistent()`. Script calls to `renpy.save_persistent()` write serializable persistent values; `renpy.unlink_persistent()` removes the stored file and clears the in-memory map. Current persistent data lives at `<dataDir>/saves/persistent.json`; the loader also checks the legacy `<dataDir>/persistent.json`. A `saves/firstrun` marker tracks first-run state.

Save slots are managed by `DDLCStorage`: `saves/slot-N.json` stores version, timestamp, title, interpreter node/return stack, serializable variables, scene state, and music state; `saves/slot-N.png` stores the optional thumbnail. `saves/autosave.json` is the autosave. Writes use a temporary file and atomic move where supported. `renpy.list_saved_games()` enumerates valid positive-numbered slots and returns either names (`fast=true`) or metadata rows; `renpy.unlink_save()` deletes the slot and thumbnail. Settings are stored separately in `settings.json`.

`autoload` is a script variable, not a general-purpose OS autoloader. `VnSession.redirectAct3AutoloadJump(...)` contains a DDLC-specific route: on a later playthrough (`persistent.playthrough >= 2`), an autoload request for `yuri_kill_3` is redirected to `ch30_main` when that label exists. It also handles replaying an interrupted Act 3 intro by redirecting `ch30_loop` to the remembered intro label.

File APIs are deliberately separated:

- `renpy.file(path)` reads a game resource through `ResourceProvider`, with special handling for the first-run marker and character files.
- Python `open(...)` is implemented by `VnSession.openSandboxFile(...)`. Writable files are confined to the DokiCraft data directory, with a controlled `characters/` workspace and first-run marker aliases. Path normalization and `verifySandboxPath(...)` reject traversal outside the sandbox. `os.remove` and `os.unlink` use the same sandbox checks.
- Character `.chr` files are copied into `<dataDir>/characters/` as a working area; the original DDLC installation is not modified. The engine provides compatibility probes and a restore operation for these files.
- `PythonStandardModules` supplies small compatibility shims for `os`, `os.path`, `sys`, `time`, `subprocess`, and other standard modules. These are not full host-Python modules: for example, `os.listdir` returns an empty list, `subprocess.call` is a no-op, and the `wmic process` `check_output` case is emulated from Java process metadata.

## Fabric and Minecraft integration

`DokiCraftClient` is the Fabric `ClientModInitializer`. It registers the `O` key mapping, adds a DokiCraft button to the vanilla title screen when appropriate, polls client ticks, opens the setup browser when no DDLC path is configured, and stops Minecraft's vanilla music while `DokiScreen` is active.

`DokiRuntime` owns the singleton `VnSession`, loads `config/dokicraft.json`, creates the data directory/session, and coordinates returning between the VN and Minecraft. `DokiScreen` is the Minecraft `Screen` wrapper: it advances/ticks the session, forwards keyboard/text/mouse/scroll input, manages text-input focus and cursor behavior, and draws through `FabricRenderBackend`. `McBridge` switches between Minecraft screens/world and the VN screen.

`FabricRenderBackend` implements `RenderBackend` using Minecraft's GUI graphics and texture manager. It handles image/dynamic-image uploads, clipping, mirroring, rotation, inversion, composite textures, and text. `TextureCache` owns decoded/uploaded image and composite caches; `TtfGlyphAtlas` and the glyph atlas cache in `FabricRenderBackend` provide cached TTF glyph rendering. `RenderBackend` keeps the engine renderer independent of Minecraft classes.

Input and cursor integration is split between `DokiScreen` and `DokiRuntime`. The runtime maps VN cursor coordinates to window coordinates and attempts SDL mouse warping through LWJGL's SDL classes, then synchronizes Minecraft's `MouseHandler` coordinates. Fullscreen changes are bridged to Minecraft's options/window API. Reflection is used around version-sensitive window/mouse methods, with warnings when a hook is unavailable.

Audio is abstracted by `engine.audio.AudioBackend` and mixed/routed by `AudioMixer`. `OpenAlAudioBackend` implements the Fabric backend with OpenAL sources/buffers; it decodes OGG through STB Vorbis and WAV through `WavDecoder`, and supports channel playback, looping, gain, pitch, and position. Other formats are not decoded by this backend. Minecraft's own music is stopped while the VN screen is open so it does not overlap DDLC music.

`DokiModMenu` implements `ModMenuApi` and opens `DokiConfigScreen`. The config screen edits `config/dokicraft.json` (including the DDLC folder and RPYC slot); `DdlcBrowserScreen` and `FolderPicker` help select the local game directory. `fabric.mod.json` declares the client entry point and Mod Menu integration.
