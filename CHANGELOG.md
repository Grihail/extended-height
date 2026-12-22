# Changelog

## [Unreleased]

## [1.1.4] - 2026-12-22

### Added
- Roots ∞ worlds now open with EndlessIDs (1.5.0 or later) and ChunkAPI. Extra data that other mods attach to chunks through ChunkAPI isn't saved there.
- With EndlessIDs, block IDs above 4095, metadata above 15 and biome IDs above 255 work in tall worlds and in Roots ∞.

### Changed
- The server and all players need 1.1.4: chunks are sent in a new format.

### Fixed
- The game no longer crashes when you join a tall world with EndlessIDs or ChunkAPI (0.8.0 or later) installed.

### API
- `ExtendedChunkPrimer.rawBiomeIds()` replaces `rawBiomes()`, which is deprecated and now returns a copy.
- `CubicColumnContext` also takes biomes as `short[]`, for biome IDs above 255.

## [1.1.3] - 2026-12-19

### Changed
- Hodgepodge's earlyChunkTileCoordinateCheck is now turned off automatically, so hodgepodge.cfg no longer needs manual editing.

### Fixed
- The game no longer crashes with Hodgepodge when a block entity sits below y 0.
- Mob spawning below y 0 works with Hodgepodge 2.8 and newer.
- New chunks load in the direction you look also with Hodgepodge's chunk generation throttling.
- The game no longer fails to start with Dynamic Surroundings.

## [1.1.2] - 2026-12-19

### Fixed
- Fog no longer darkens when looking down from high above visible ground in tall worlds.

## [1.1.1] - 2026-12-13

### Fixed
- ~0.6 s freeze when placing or breaking a block over the void in extended worlds (now ~5 ms).
- Client frame spikes from background light checks.

### Improved
- Joining and exploring no longer stall the server with parallel terrain generators (`generation.asyncPlayerChunks`, on by default). Worst tick while joining: 86 s → 1.7 s.

### API
- `IParallelTerrain.lightsWholeColumn()` (experimental): lights caves that open to the side below y 63.

## [1.1.0] - 2026-11-28

### Added

Cubic worlds (new, experimental)

A new world type, **"Roots infinite"**, adds a world that is vertically infinite and built from 16×16×16 cubes.

- **Generation:** terrain, decoration and lighting run on background threads. The server thread only inserts finished cubes. Generation starts ahead of where the player is heading. The result doesn't depend on the player's route or the number of threads.
- **Lighting:** sky and block light are computed per cube and checked against a full reference with zero mismatches.
- **Storage:** a new compact cube format with its own region files. It uses 2.5–3.2× less disk space per cube, writes faster and never needs compaction.
- **Network:** cubes are sent in order of what the player is looking at. Signs, chests, pistons, beds and effects work above y 32767. The server sends a player at most 4 MiB of unacknowledged cube data at a time, so a client can't run the server out of memory.
- **Compatibility:**
  - Other mods see the usual 0–255 world. Their world generators run safely in that band: errors are caught and logged instead of crashing the game.
  - A conflicting mod produces a warning instead of a crash.
  - NotEnoughIDs, EndlessIDs, ChunkAPI and Phosphor are detected, and the cubic world refuses to open with a clear message.
- **Gameplay:**
  - Player physics, ladders, swimming, mob spawning, random ticks, weather and chunk loaders all work at any height.
  - Spectators and dead players no longer trigger mass resends of cubes.
- **Client:**
  - Works with the vanilla renderer and with Angelica, including shaders.
  - No seams or jitter at very large Y.
  - The vanilla client rebuilds terrain much faster during fast flight: at view distance 16, elytra flight went from 40 to 98 FPS.
  - Cubic rebuilds are about 20% faster.
  - Caves are properly dark even when another mod draws the sky.

### Fixes
- Fixed a Java 8u51 JIT crash (C2 `OptimizeFill`).
- Fixed regeneration storms when diving through the 0–255 band.
- Fixed being unable to climb out of shallow water below y 0.

### Faster world generation (extended-height worlds)
- **Parallel terrain API** (`IParallelTerrain`, experimental): terrain is computed on worker threads ahead of the player, bit-identical to single-threaded generation.
- **Parallel decoration and light API** (`IParallelDecorator`, experimental): chunks arrive already decorated and lit. On the benchmark world, generation is about 23× faster.
- **Generation ahead of the player**, ordered by view direction (`generation.viewFirst`).
- **Optional batched light engine** (`lightEngine = batched`): up to 2× faster generation in worlds with a lot of underground lava.
- **Memory guard:** when the heap runs low, generating ahead pauses and prepared chunks are released.
- **Height limit raised** from 64 to 128 sections (−1024…1023).

### Client (extended-height worlds)
- **Vertical render window:** only rows around the camera are rendered. The client frame is about 4.5× faster in a 2048-high world.
- **Smooth fog and sky:** no hard cut at the edge of the render window, and the sky goes black where there is no sky light.
- **Frame-time budget for chunk rebuilds:** no more 200+ ms frames.

### API 1.1 (experimental)
- `HeightSpawns`: mob spawn rules by height, biome and dimension.
- `HeightWeather` and `IHeightWeatherProvider`: precipitation at any point.
- `ICubicDecorator` and `CubicDecorators`: other mods can decorate cubic worlds at any height.
- `CubeEvent.Load.isNew`, `CubicWorlds.mode`, `minY` and `maxY`, and `DimensionProviders`.
- New guide for mod authors: `docs/api-guide.md`.

## [1.0.2] - 2026-11-09

### Fixed
- Superflat worlds generated broken terrain in extended-height worlds: the layers ended up at the bottom of the world (around y -256), mixed with chunks floating in the sky.
- The same fix covers chunk generators from other mods that place chunk sections the way vanilla Superflat does. All worlds now generate at their usual 1.7.10 heights; the mod only adds building space above and below.

### Note
- Worlds already generated with the bug stay broken, because their chunks are saved that way. Create a new world, or delete the region files of the affected area so it regenerates.

## [1.0.1] - 2026-10-29

### Added
- **Distant Horizons integration**: extended-world height for DH chunk and level wrappers

## [1.0.0] - 2026-10-28

### ExtendedHeight 1.0.0

### World height
- New worlds of the vanilla world types (Default, Superflat, Large Biomes, Amplified, Default_1_1) are buildable from **y −256 to y 511**.
- You can place and break blocks at any height in that range: below the bedrock and above the old y 255 limit.
- Existing worlds keep the height they were created with. Old 0–255 worlds stay vanilla and are saved in the vanilla format.
- The Nether and the End are unchanged.

### Gameplay below y 0 and above y 255
- Hostile mobs spawn naturally in dark rooms below y 0, under the normal vanilla rules: darkness, the mob cap, and at least 24 blocks from the player.
- Sand and gravel fall below y 0 and land on the block under them. Long falls no longer drop them as items.
- Dragon eggs teleport and fall correctly at any height.
- Pistons push and pull blocks below y 0 and above y 255.
- Water and lava flow at every height.
- Mobs find paths, follow you and walk through doors at every height.
- Players, mobs, items and minecarts don't take void damage at negative heights. The void starts below the new world bottom.
- You can swim up and jump out of water below y 0.
- Block light (torches, glowstone) and sunlight through openings work at every height. Sunlight reaches down a shaft below y 0.
- Snow and ice form at the new heights.
- Beds, leashes, dismounting, cats sitting, shearing and Eyes of Ender behave correctly at any height.

### Visuals (client)
- In survival, darkness closes in below y 0, like near the vanilla void. Can be turned off with `vanillaWorldVoidFog = false`.
- Void particles appear below y 8, as in vanilla. Lower their amount with `void.voidParticleIntensity` (1.0 = default, 0 = none), or set `void.voidParticlesFollowMinY = true` to show them only near the world bottom (below minY + 8).
- F3 shows the correct coordinates and biome at every height.
- Extended worlds render at every height. Without [Angelica](https://www.curseforge.com/minecraft/mc-mods/angelica), render distance there is limited to 16 chunks. Your setting isn't changed, and vanilla worlds have no limit. With Angelica there is no limit, and shaders work.

### Multiplayer
- ✅Dedicated servers support extended worlds. Chunks and block changes at every height reach the clients.
- ✅A client without the mod, or with a different version, gets a clear message when it tries to join.
- ✅A client with the mod can still join vanilla servers.

### Config (`config/extendedheight.cfg`)
- `world.minY`: lowest buildable y. Default −256, vanilla 0.
- `world.maxHeight`: build height limit. Default 512, vanilla 256.
- Set them to 0 and 256 for vanilla-height worlds. Changes apply to new worlds only.
- `void.vanillaWorldVoidFog`: darkness below y 0 in survival (default on).
- `void.voidFog`, `void.voidParticleIntensity`, `void.voidParticlesFollowMinY`: tune the void fog and particles.

### For mod developers
- An API that lets a dimension or world type use any height range (y −512 to 1024 blocks in total).
- `ExtendedChunkPrimer` for generating whole chunk columns, `IBiomeAtProvider` for biomes by height, and `IVoidEffectsProvider` for a world's own void effects.

### Known issues
- ❌**ArchaicFix:** set `enablePhosphor=false`.
- ❌**Hodgepodge:** set `earlyChunkTileCoordinateCheck=false`.
- ❌An extended world cannot be opened without the mod.
