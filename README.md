# DokiCraft

DokiCraft is a fan-made Fabric mod for Minecraft 26.3 that lets you play Doki Doki Literature Club! right inside Minecraft. Under the hood, it runs on a custom Java Ren'Py-subset engine and OpenGL renderer built from scratch to read your local copy of the game.

> ⚠️ Heads up — Work in Progress!
This project is not completely finished yet, so expect bugs! You can already play through the whole story from Act 1 all the way to the credits, but some visual effects, animations, or edge-case scripts might still glitch out or behave a little weird. If you run into anything broken, feel free to open an issue!

What's Inside

- Runs natively inside Minecraft 26.3: No external Python setup needed — the mod parses .rpyc scripts and renders everything directly on Minecraft's OpenGL pipeline.
- Full 4-Act Playthrough

What You Need

- Minecraft 26.3 with Fabric Loader and Fabric API
- Java 25
- A local copy of Doki Doki Literature Club! installed on your PC (from [Steam](https://store.steampowered.com/app/698780/Doki_Doki_Literature_Club/) or [ddlc.moe](https://ddlc.moe/))

---

## How to Install

1. Make sure you have ***Doki Doki Literature Club!*** installed on your PC.
2. Grab the latest `dokicraft.jar` from [Releases](../../releases) and drop it into your `mods/` folder alongside **Fabric API**.
3. Launch Minecraft, open the DokiCraft menu (DokiCraft will auto-detect your Steam installation or let you select your DDLC folder), and enjoy!

---

## Building Yourself

Make sure you have **Java 25** and **Gradle** installed on your system:

```
git clone https://github.com/Olivochnik54/dokicraft.git
cd dokicraft
gradle :fabric:build
```

Your compiled `.jar` will show up in `fabric/build/libs/`.

---

## Known Issues

- Performance drops on possessed text: Lines using Act 2 possessed text styles (especially during Yuri's long Act 2 weekend scene) can cause heavy FPS drops while on screen.
- Static chibis: Chibi stickers in the poem mini-game and the end credits do not have their idle animations yet.
- Act 1 finale & glitch visuals: In the Act 1 ending, some glitch screens / ghost character variants do not render properly.
- Steam auto-detection: Automatic detection of the Steam DDLC folder may not work on all setups; you may need to select the game folder manually.
- No mod or fan-translation support: Third-party DDLC mods and fan translations are not supported yet — the engine expects a vanilla DDLC installation.

### Notes & Disclaimer

- Disclaimer: DokiCraft is an unofficial hobby project and is not affiliated with Team Salvato. All rights to Doki Doki Literature Club! belong to Team Salvato.
