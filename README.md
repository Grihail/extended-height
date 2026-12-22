# ExtendedHeight

A library mod for Minecraft 1.7.10 (Forge 10.13.4.1614) that lets a dimension go below y 0 and above y 255, for
example from −256 to 319. Dimensions that don't ask for it stay vanilla, both in behaviour and in their saves.

This page is for programmers: building the mod, working on it and using its API in your own mod. What the mod gives
players is in [DESCRIPTION.md](DESCRIPTION.md).

## What you need

- [Git](https://git-scm.com/downloads)
- [JDK 21](https://adoptium.net/temurin/releases/?version=21) (or any JDK from 17 up). The other Java versions the
  build uses download by themselves.
- About 2 GB of free disk space.

## Build

```sh
git clone https://github.com/Grihail/extended-height.git
cd extended-height
./gradlew assemble
```

In PowerShell on Windows, type `.\gradlew` instead of `./gradlew`.

The first build downloads Gradle, Minecraft, Forge and the libraries, and takes about 5 minutes. The jars appear in
`build/libs`:

| Jar | What it is |
| --- | --- |
| `extendedheight-<version>.jar` | the mod for the game |
| `extendedheight-<version>-api.jar` | only the API, to compile your mod against |
| `extendedheight-<version>-dev.jar` | the mod for other mods' development environment |
| `extendedheight-<version>-sources.jar` | the source code |

The version is `modVersion` in `gradle.properties`.

## Run the game

```sh
./gradlew runClient
```

Minecraft starts with the mod. A new world of a vanilla type (Default, Superflat, Large Biomes, Amplified) gets the
height −256 to 511.

To try the mod in your own game:

1. Make a Minecraft 1.7.10 instance with Forge 10.13.4.1614, for example in
   [Prism Launcher](https://prismlauncher.org/download/).
2. Put [UniMixins](https://github.com/LegacyModdingMC/UniMixins/releases)
   (`+unimixins-all-1.7.10-<version>.jar`) into its `mods` folder.
3. Run `./gradlew deployMod -PmodsDir="<instance>/.minecraft/mods"`. It builds the mod and puts it into the folder in
   place of the older version.

## Tests

- `./gradlew test` runs the unit tests.
- `powershell -ExecutionPolicy Bypass -File scripts/selftest.ps1` runs the self-test: it starts a server and a client
  several times, writes to extended worlds, restarts and reads them back, and compares with a run without the mod's
  mixins. `-Env dev` or `-Env obf` runs it in one environment only (both by default), `-NoClient` skips the client,
  `-Quick` makes it shorter. The reports are in `run/selftest/<env>/*/selftest-result-*.txt`. It needs about 3 GB of
  free memory.
- `tools/consumer-test` is a small mod that uses the library only through its API, as another mod would. How to run
  it is in its [README](tools/consumer-test/README.md).

## Use it in your mod

Install the library into your local Maven repository:

```sh
./gradlew publishToMavenLocal
```

Then, in a mod made from the GTNH template (RetroFuturaGradle):

```groovy
// repositories.gradle
repositories { mavenLocal() }

// dependencies.gradle
dependencies {
    compileOnly("io.github.extendedheight:extendedheight:1.1.4:api")            // compile against the API only
    devOnlyNonPublishable("io.github.extendedheight:extendedheight:1.1.4:dev")  // the library in runClient and runServer
}
```

```java
@Mod(modid = "mymod", dependencies = "required-after:extendedheight@[1.1.0,)")
```

In the game the player needs `extendedheight-<version>.jar` and UniMixins. The jars of every version are also on
[GitHub Releases](https://github.com/Grihail/extended-height/releases).

### The API

The package is `io.github.extendedheight.api`.

```java
// in pre-init or init, before any world loads:
ExtendedHeight.register(myDimensionId, -256, 319);   // by dimension id
ExtendedHeight.register(MY_WORLD_TYPE, -256, 319);    // by world type (dimension 0 only)

// or on your WorldProvider:
public class MyProvider extends WorldProvider implements IExtendedHeightProvider {
    public HeightRange getExtendedHeightRange() { return HeightRange.of(-256, 319); }
}

// reading:
HeightRange r = ExtendedHeight.getRange(world);   // HeightRange.VANILLA for ordinary worlds
int minY = ExtendedHeight.getMinY(world);         // 0 in vanilla
int maxY = ExtendedHeight.getMaxY(world);         // 255 in vanilla
```

- `minY` is a multiple of 16, from −1024 to 0. `maxY + 1` is a multiple of 16, at least 256. No more than 128
  sections in all.
- The range is fixed when the dimension is created for the first time and is saved in `level.dat`. A dimension that
  already has saved chunks and no saved range stays vanilla forever (with a warning in the log), so register in
  pre-init or init.
- If several ways give a range, the first wins: `IExtendedHeightProvider`, then the dimension id, then the world type.

The guides go further. They are in Russian:

- [docs/api-guide.md](docs/api-guide.md): the whole API for other mods' authors: terrain, decoration, structures,
  spawning and weather by height, cubic worlds, versions.
- [docs/generator-guide.md](docs/generator-guide.md): your own world generator with extended height, its speed and
  the multithreaded API.
- [docs/mod-adaptation.md](docs/mod-adaptation.md): making an existing mod work below 0 and above 255.

### Versions

- `api` is stable, `api.gen` is experimental. Everything else (`core`, `net`, `client`, `mixins`, `selftest`) is
  internal and changes in any version.
- The API version is `ExtendedHeight.API_VERSION`. MINOR versions only add; a breaking change raises MAJOR. Anything
  removed is `@Deprecated` for at least one MINOR version first.
- The save format (the `ExtendedHeight` tag in `level.dat`, negative section `Y` tags) changes only with MAJOR.

### What breaks other mods

- Indexing `chunk.getBlockStorageArray()[y >> 4]` misses below y 0. Go through the array and use
  `ebs.getYLocation()`.
- Reading `chunk.entityLists[entity.chunkCoordY]` goes out of the array below y 0. Use
  `World.getEntitiesWithinAABB`.
- A vanilla `S21PacketChunkData` holds only 16 sections. The mod replaces such packets with its own, but a mod that
  builds one by hand for an extended chunk gets an error.
- The mod adds packets in the PLAY state: server to client 0x60–0x64, 0x66, 0x67–0x6B, 0x6D; client to server
  0x60–0x61. If another mod takes one of these ids, the game doesn't start, and the error names that mod's class.

## Where things are

Code is in `src/main/java/io/github/extendedheight`; the mod starts in `ExtendedHeightMod.java`.

| Folder | What is there |
| --- | --- |
| `api`, `api/gen` | the public API |
| `core` | ranges, config, chunk storage, saving; `core/cubic` is the cubic world, `core/gen` the generation threads |
| `net` | the mod's packets |
| `client` | rendering, fog, void effects; `client/angelica` is Angelica support |
| `mixins` | changes to Minecraft's code; `mixins/early/compat` changes to other mods' code |
| `selftest` | the self-test and the test world types |

The list of mixins is `src/main/resources/mixins.extendedheight.json`. `core/MixinPlugin` turns off the mixins of
mods that aren't installed.

## Rules

- Vanilla worlds must behave exactly as without the mod, and their saves must not change.
- Don't write the world's height limits as numbers (`0`, `255`, `256`, `>> 4` as a section index). Take them from
  `ExtendedHeight.getMinY` and `getMaxY`.
- Code that runs on a server must not call client-only methods (`@SideOnly(Side.CLIENT)`): a dedicated server crashes
  with `NoSuchMethodError`.
- A mixin into another mod's classes (Angelica, Distant Horizons) must apply only when that mod is installed: add it
  to the checks in `core/MixinPlugin`.

## Problems

Open an [issue](https://github.com/Grihail/extended-height/issues) with the crash report or
`logs/fml-client-latest.log`.

## License

Copyright © 2026 Grihail.

[GNU LGPL 3.0](COPYING.LESSER), which adds to [GNU GPL 3.0](COPYING). Your mod can depend on ExtendedHeight and use
its API under any license. Changed versions of ExtendedHeight itself and its forks must stay open under LGPL 3.0 and
keep the authorship. Versions up to 1.0.1 were released under MIT.
