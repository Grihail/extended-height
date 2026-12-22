# ExtendedHeight

Minecraft 1.7.10 worlds that go below y 0 and above y 255.

New worlds of the vanilla types (Default, Superflat, Large Biomes, Amplified) get the height **−256 to 511**: room to build far below y 0 and far above the old limit. You can change the height in the config or return to the vanilla 0 to 255.

ExtendedHeight is also a library: other mods use it to make their own worlds and dimensions taller, for example [Back to Future](https://github.com/Grihail/back-to-future), whose Minecraft 26.4 world goes from −64 to 319 with it.

## What you get

- **Tall worlds.** Up to 2048 blocks of height, from −1024 to 1023. Blocks, light, mobs, mob spawning, saving and multiplayer work over the whole height.
- **Your old worlds are safe.** Worlds you already have keep their height. Vanilla worlds and dimensions that don't use the mod work exactly as before, and their saves don't change.
- **Fast world generation.** New chunks ahead of a flying player are made in advance, so the server doesn't freeze when you fly into new land.
- **Two test worlds** in the world creation menu: **Roots 2048**, a world 2048 blocks tall with stone roots through it, and **Roots ∞**, an experimental world with no height limit at all.

## Installation

You need Minecraft 1.7.10 with Forge 10.13.4.1614. Install the mod on both the client and the server, and use the same version on both.

| Mod | Required | What for |
| --- | --- | --- |
| [UniMixins](https://github.com/LegacyModdingMC/UniMixins) | Yes | Lets the mod change the game's code |
| [Angelica](https://github.com/GTNewHorizons/Angelica) | No | Better performance and shaders; without it the render distance in a tall world is at most 16 chunks |

**Back up your world before adding the mod to it.** A world created with extended height can't be opened without the mod: the game crashes while loading its chunks.

## Settings

The settings are in `config/extendedheight.cfg`.

| Setting | Default | What it does |
| --- | --- | --- |
| `minY` | `-256` | The lowest y where blocks can be placed in a new world. A multiple of 16, from −1024 to 0. Vanilla: `0`. |
| `maxHeight` | `512` | Blocks can be placed below this y in a new world. A multiple of 16, at least 256, and no more than 2048 blocks of height together with `minY`. Vanilla: `256`. |
| `vanillaWorldVoidFog` | `true` | The sky and fog darken toward y 0, as in vanilla. `false` turns it off. |
| `voidParticleIntensity` | `1.0` | How many void particles you see near the bottom of the world: `1` as the world wants, `0` none. |
| `benchmarkWorldType` | `true` | Adds Roots 2048 and Roots ∞ to the world creation menu. |

The height settings apply only when a world is created. The other settings under `generation` make world generation faster; their defaults are fine.

## Compatibility

- **ArchaicFix:** turn off its Phosphor lighting, or the server crashes when it creates a tall world: `B:enablePhosphor=false` in `config/archaicfix.cfg`. The rest of ArchaicFix works.
- **Hodgepodge:** works. The mod turns off one of its checks by itself, which crashed the game below y 0.
- **Angelica:** works, with and without shaders.
- **Distant Horizons** (GTNH backport): works in tall worlds.
- **EndlessIDs and ChunkAPI (0.8.0 or later):** work in tall worlds and in Roots ∞, including block IDs above 4095 and biome IDs above 255. In Roots ∞, extra data that other mods attach to chunks through ChunkAPI isn't saved.
- **Other mods** were made for worlds from 0 to 255. Most of them work, but don't expect their ores or structures below y 0 or above 255.
- **OptiFine and FastCraft** haven't been tested.
- **Roots ∞** doesn't open with NotEnoughIDs, or with ArchaicFix's Phosphor lighting: you'll see a message instead. Other mods see only its heights 0 to 255, and maps show only that part.

## License

The code is under [GNU LGPL 3.0](https://github.com/Grihail/extended-height/blob/main/COPYING.LESSER) and open on [GitHub](https://github.com/Grihail/extended-height). Mods can depend on ExtendedHeight under any license.
