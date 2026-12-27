> **⚠️ WARNING: UNMAINTAINED / HARD MUTUAL DEPENDENCY / EXPERIMENTAL**
>
> **Project status: indefinite hiatus.** This project is no longer actively maintained. No further updates, feature additions, or bug fixes are planned, and the repository is archived and read-only. Anyone is welcome to fork it under the terms of the MIT License. All previously reported chunk, biome, BO4, and dimension corruption issues are resolved, and performance is solid.
>
> **All three Flow mods MUST be installed together (removing any one prevents startup):**
> - **OTG-Flow** (`openterraingenerator`) requires both **[WorldFlow](https://www.curseforge.com/minecraft/mc-mods/worldflow)** (`worldflow`) and **[ChunkFlow](https://www.curseforge.com/minecraft/mc-mods/chunkflow)** (`chunkflow`).
> - **WorldFlow** and **ChunkFlow** both require **OTG-Flow**. Stock `OpenTerrainGenerator 9.7` is rejected at startup.
> - Enforced directly in the JARs via acyclic Forge `required-after` ordering (`openterraingenerator` -> `chunkflow` -> `worldflow`) plus runtime `MissingModsException` checks in `FMLPreInitializationEvent`.
>
> **Made EXCLUSIVELY for `RLCraft Dregora v1.2.0-beta-3.1`.** Other modpacks, stock RLCraft, or other Dregora versions are untested and unsupported.
>
> **ALWAYS BACK UP YOUR WORLDS before installing or updating.** Tested across **Overworld, Nether, The End, Lost Cities, The Aether, and The Underneath**, but it should still be considered **experimental**.

---

# OpenTerrainGenerator: Flow Edition (`OTG-Flow`)

**Thread-Safe, Allocation-Pruned, Concurrency-Hardened World Engine for Minecraft 1.12.2 (`v9.7.2V` + `v9.10` Fixes)**

---

## ⚠️ Required Suite (The Flow Worldgen Trio)

`OTG-Flow` runs strictly together with its two required companion mods:

- 🌊 **[WorldFlow](https://www.curseforge.com/minecraft/mc-mods/worldflow):**
  - **Decoupled 3-Tier Parallel Pipeline:** Generates terrain, carvers, features, lighting, and chunk packets concurrently across multi-core workers with radial spawn-burst prioritization.
  - **Structure Cascade Eliminator & RYOW:** Converges cross-chunk block placements and eliminates recursive cascading chunk freezes and broken tree skeletons.
  - **Starlight-Style Lighting & Noise Engine:** Replaces scalar Perlin loops with bit-identical branchless gradients and eliminates chunk-border lighting seams.
- ⚡ **[ChunkFlow](https://www.curseforge.com/minecraft/mc-mods/chunkflow):**
  - **Lock-Free Positional Region I/O:** Eliminates Forge's single-thread async clamp and synchronized `.mca` monitor locks.
  - **Async Save NBT & Pooled Zlib:** Coalesces 8 KiB header flushes, offloads detached NBT saves, and pools `BEST_SPEED` zlib and scratch buffers.
  - **Velocity-Projected Chunk Streaming:** Prioritizes chunks ahead of fast-moving players (Elytra, mounts, flight) to eliminate void borders.

---

## 🔍 How OTG-Flow Differs from Original OpenTerrainGenerator

Original OpenTerrainGenerator releases (v9.0 through v9.7) were designed for single-threaded Minecraft 1.12.2. Under parallel generation, stock OTG suffers from mutable seed races, plotter stalls, and massive heap churn. `OTG-Flow` keeps the standard `openterraingenerator` mod ID and deterministic worldgen math while fixing those bottlenecks:

- **Thread-Confined Biome Generation:** Replaces mutable shared seed fields in `Layer` and `LayerBiomeInBiome` with worker-isolated `ThreadLocal<Scratch>`, eliminating cross-thread seed corruption and CME/NPE crashes.
- **Lock-Free Thread-Isolated Biome Cache:** Moves the global unsynchronized `FifoMap` to a dedicated `ThreadLocal<FifoMap>` with isolated `ArraysCache` pooling for zero lock contention.
- **Per-Thread Canonical Coordinate Pooling:** Adds a 256-slot per-thread bitwise cache in `ChunkCoordinate.fromBlockCoords`, eliminating 27+ GB of coordinate heap churn during BO3/BO4 evaluation.
- **1024-Stripe `32x32` Macro-Cell BO4 Plotter:** Replaces unsynchronized maps and `Thread.sleep(20)` pauses with 1024-stripe macro-cell locks, `tryLock()` fast paths, `ConcurrentHashMap`, and prewarmed bounds/branch trees (`depth=16, budget=2048`) outside locks so single deep structures stop stalling sibling workers.
- **Pruned BO4 Data Structures & I/O Buffers:** Replaces `Stack`/`Vector`, `O(cols^2)` `ArrayList` dedup, and `Math.sqrt(Math.pow(...))` with `LinkedHashSet`, refcounted `HashMap`, `LongOpenHashSet`, exact `long` squared distances, 64 KiB stream buffers, right-sized `[2048, 65536]` settings readers, and skipped redundant `"bo4"` fallbacks.
- **Worldgen Resource Optimizations:** Adds primitive `int[]` `treeChancesArr` with lock-free profiling, generation-stamped flat `OreGen` height caches, `PlantGen` air-first short-circuit, `UnderWaterOreGen` squared-radius early exit, and `MaterialSet` single-world fast paths.
- **Backported Upstream `v9.10` Bugfixes:** Fixes stale biome bits and oversized biomes in `LayerBiome`, emits true world chunk coords in `StructureDataRegion`, fixes the `in` vs `in2` stream read in `CustomStructureFileManager` (with auto-repair of legacy region-internal coords), and fixes `ChunkCoordinate.regionContains` block conversion.
- **Reusable `MutableBlockPos` & Modern Toolchain:** Cuts per-block `BlockPos` churn in `OTGChunkGenerator.setBlock`, preserves FermiumMixins ABI (`mergeRegionData` and stock `ObjectSpawner` fields), removes legacy Bukkit code (~9,700 lines), and builds cleanly with Gradle 8.14.3 / ForgeGradle 6.0.44 to Java 8 bytecode compatible with Java 8 through 25.

---

## 🧩 Suite-Wide Injected Mods & Optimizations (30 Mixin Configs, 148 Classes)

Together, **OTG-Flow**, **WorldFlow**, and **ChunkFlow** inject into and optimize the following mods in `RLCraft Dregora v1.2.0-beta-3.1`:

| Mod / Target | What We Optimize |
| :--- | :--- |
| **OpenTerrainGenerator (`OTG-Flow`) & DregoraRL** | Thread-confined biome layers & cache, 1024-stripe BO4 plotting, prewarming outside locks, `v9.10` fixes, `ForgeWorldHeightMixin`, `BiomePrefetcher`, `BO4PlanLookahead`, lock-free `ObjectSpawner` save gate |
| **Vanilla Worldgen, Lighting & Tick (`WorldFlow`)** | `FEATURES_DONE -> 3x3 Barrier -> LIGHT -> FULL` pipeline, `SpawnBurstCoordinator` radial spawn-burst (`ring 0..R`), priority-ordered `lightLane`/`baseLane` with `LongAdder` counters, per-dimension deferred lock queues, `FlatLightPropagator`, `LightDeltaBuffer`, off-thread `AsyncChunkPacketBuilder`, global packet budget, `CascadeBlockBuffer`, `DeadlockAndStallDetector`, ZGC-aware `MemoryBudget` |
| **Vanilla Chunk I/O & Region Storage (`ChunkFlow`)** | Multi-core `ChunkIOExecutor`, lock-free positional `FileChannel` `.mca` reads, `StampedLock` + atomic leases, batched 8 KiB header flushes, bounded async NBT save pool, pooled `BEST_SPEED` zlib & scratch buffers, directional send cone |
| **BetterNether** | 16,384-slot stamp-invalidated biome cache, RYOW `2x2` `ExtendedBlockStorage` stencil (~150k-250k fewer `BlockPos` allocs/chunk), `CityStructureManager` precomputed `noiseX` LUT (~100x-150x fewer Worley evals), `PermutationTable` LUT, Worley early exits, `BigStructure` leak fix |
| **DynamicTrees (+ BOP / DefiledLands / Quark / Aether / Traverse)** | Immutable `PoissonDiscChunkSet` cache (up to 8x fewer duplicate solves), thread-local `destroyMode`, thickness-upgrade & cross-chunk skeleton/rooty-dirt fixes, zero-alloc `SimpleBitmap`, `MutableBlockPos` reuse |
| **BetterCaves** | Fixes `WaterRegionController` shared-`Random` race, flat `double[]` cube buffers, removes 256/chunk `HashMap` allocs, cached OCEAN checks, lazy `NoiseThreader` fallback |
| **BetterMineshafts** | `O(1)` cached biome variant and OCEAN/BEACH tables, FermiumMixins-safe `BiomeDictionary.hasType` redirect, `MutableBlockPos` & cached states, upstream `addVines` bugfix |
| **YungsLaw** | 3-pass separable `O(N)` sliding-window dilation replacing `O(r^3)` loops, `ReferenceOpenHashSet` block checks with `Blocks.AIR` short-circuit, thread-local buffers |
| **Lost Cities** | `ConcurrentHashMap` caches across buildings/biomes/spheres/highways/railways/cities, bounded LRU primer & heightmap caches (512 / 2,048) |
| **The Aether (`aether_legacy`)** | Thread-isolated `ChunkProviderAether`, worker entity-spawn staging (fixes `loadedEntityList` CME), `MapGenQuicksoil` hoisted `topBlock` check, foliage/grass concurrency guards |
| **VerticallyStackedDimensions (`dimstack`)** | `ThreadLocal<ChunkPrimer>` in `TransitionGen`, per-thread `NoiseField` maps, `NetherTop` isolation, `PortalGen` 16-entry `IBlockState` LUT |
| **Quark** | Integer sphere bounds clipping before RYOW `2x2` `ExtendedBlockStorage` reads, `MutableBlockPos` scans, `ThreadLocal<Random>` in multi-chunk generator |
| **Recurrent Complex** | `MazePool` isolation, `RCWorldgenMonitor` hooks, `RCSavedDataMixin` replacing `O(entries * chunks)` scans with `O(entryChunks)` rasterized removals |
| **RLTweaker** | Inlined `dx*dx + dz*dz` in `RCHandlerMixin` replacing reflective `distanceSq` and `double[2]` allocs |
| **Doomlike Dungeons** | Hoisted dimension/spawn checks outside ~169-chunk neighbor scan, inline 48-bit LCG replacing `new Random()`, lazy `dungeonLocs`, empty chunk skip |
| **Roguelike Dungeons (Fnar)** | Fast `WorldEditor1_12.setBlock`, `FastRectSolidIterator`, deterministic `Math.random()` routing across 5 conditional mixins, TileEntity loot preservation |
| **BattleTowers** | Per-world `ReentrantLock` replacing reflective `wait(10L)`, biome/class caches, `ExtendedBlockStorage` surface scans, overflow-safe `long distSq` reject |
| **Ice and Fire** | Cached `WorldGenMinable[4]` arrays and `STONE` `BlockMatcher`, `ExtendedBlockStorage` `getNetherHeight()`, thread-safe `MyrmexWorldData` |
| **Lycanites Mobs** | `O(1)` amortized `16x16`-chunk spatial bucket index replacing `O(D)` dungeon scans, fluid guards, spawn supersede protection |
| **Biomes O' Plenty** | Missing-variant guards on `BlockBOPGrass` and `BlockBOPPlant` for safe parallel execution |
| **CoralReef** | `ThreadLocal<double[]>` noise isolation, cached biome names, disallowed-biome skip (RNG-identical), `2x2` `ExtendedBlockStorage` scans |
| **IllagersPlus** | Per-chunk dimension/flat-world/biome-class early exits, `ExtendedBlockStorage` height scan |
| **Arachnid** | Reused `MutableBlockPos` across 3D scans, `carveDisc`, `touchesWall`, and surface checks |
| **NuclearCraft** | Zero-alloc primitive `int[]` scan in `OreGeneratorMixin`, thread-safe `RadiationHelperMixin` |
| **Charm** | Secondary `dim -> villageSeed -> Set<ChunkPos>` index turning `O(allVillageChunks)` scans into `O(villageSize)` |
| **SnowRealMagic** | Skips non-skylight dimensions (Nether/End) and warm chunks, RYOW `2x2` `ExtendedBlockStorage` cache, temp-before-light short-circuit |
| **SRParasites** | Reuses `worldServerIn.rand`, `getHeightValue(lx, lz)`, filters before `ChunkPos` alloc, primitive `int[]` mirrors in `SRPWorldData`, fixes `removeNode` skip bug |
| **SereneSeasons** | Hoisted melt chance, `MutableBlockPos` reuse, SRG-mapped `WorldLcgAccessor` & `BlockIceInvoker` |
| **Alfheim** | Per-thread `AlfheimThreadLocalLight`, `5x5` `WorldChunkSlice` from `ProtoChunk`, non-center writes routed to `LightDeltaBuffer`, skips redundant packet light flush |
| **NoiseThreader** | `NoiseThreaderGuard` and handler mixins preventing duplicate threading conflicts |
| **UniversalTweaks** | `UTTidyChunkMixin` publish-time compatibility guard |
| **FancyMenu (Client)** | Fixes title-screen file-descriptor leak (`EMFILE` / `SIGABRT exitcode 6`) under ZGC by closing `IResource` & `ImageIO` streams |

---

## 📊 Performance Comparison

**Pass 5 Live DregoraRL Multi-Dimension Trace** (Cleanroom, Java 25, ZGC, 8 GB heap, `WorldFlow 1.0.3` + `ChunkFlow 1.0.1` + `OTG-Flow v9.7.1V` vs prior OTG-Flow baseline):

| Metric | Prior OTG-Flow Baseline | Pass 5 `OTG-Flow v9.7.1V` | Change |
| :--- | :---: | :---: | :---: |
| **`BO4Plot` lock wait total / max** | `257,966 ms` / `13,085.2 ms` | **`74,152 ms` / `3,924.4 ms`** | **-71% / -70%** |
| **`BO4Plot` lock hold total / max** | `60,916 ms` / `12,810.8 ms` | **`25,268 ms` / `3,702.8 ms`** | **-59% / -71%** |
| **`CustomObjectCollection` load total** | `173,196 ms` | **`82,583 ms`** | **-52%** |
| **`TreeGen` total time** | `64,727 ms` | **`28,276 ms`** | **-56%** |
| **`CustomObjectGen` total time** | `82,636 ms` | **`16,916 ms`** | **-80%** |
| **Average `doPop` per chunk** | `190.7 ms` | **`135.7 ms`** | **-29%** |
| **`AsyncRegionLock` contention** | n/a | **`4,270 / 4,270` immediate (`cont=0`)** | **0% contention** |
| **Pipeline errors / `SerialFB`** | n/a | **`err=0`, `SerialFB=0`** | **Zero errors** |

**Controlled Cold 4,225-Chunk Benchmarks:**

| Setup | Chunk Generation Rate | Concurrency Errors |
| :--- | :---: | :---: |
| **Stock OTG v9.7 (DregoraRL, 12 GB ZGC)** | *Crashed / Deadlocked* | Frequent CME / NPE |
| **OTG-Flow + WorldFlow + ChunkFlow (DregoraRL, 12 GB ZGC)** | **80.3 chunks/s** | **0 Exceptions** |
| **OTG-Flow + WorldFlow + ChunkFlow (default OTG, 4C/8T)** | **140.0 chunks/s** *(vs 119.3 OTG / 107.4 vanilla)* | **0 Exceptions** |

Latest verification passes **79 / 79** `model_check.py` checks and **148 mixin classes across 30 configs** (99 SRG refmap entries, 83 OTG-Flow ABI refs) in `verify_mixins.py`.

---

## 🧩 Compatibility

- **Exclusive Target:** Built and tested exclusively for **`RLCraft Dregora v1.2.0-beta-3.1`**. Other modpacks, stock RLCraft, or other Dregora versions are untested and unsupported.
- **Mod ID:** Keeps the standard `openterraingenerator` mod ID, config layout, and deterministic worldgen math.
- **Dimensions Tested:** Overworld, Nether, The End, Lost Cities, The Aether, and The Underneath.
- **Platform:** Cleanroom `0.6.x+` (recommended) or Minecraft Forge `14.23.5.2864+` (Java 8 through Java 25).

---

## 📥 Installation

1. Back up your worlds first.
2. Ensure **Cleanroom** (recommended) or **Minecraft Forge `14.23.5.2864+`** is installed.
3. Install **MixinBooter** (`10.2+`, `11.8+` recommended on plain Forge).
4. Remove any existing `OpenTerrainGenerator-*.jar` from your `mods/` folder.
5. Place **all three required JARs** into `mods/`:
   - `OTG-Flow-1.12.2-v9.7.2V.jar`
   - `worldflow-1.0.4.jar` ([WorldFlow](https://www.curseforge.com/minecraft/mc-mods/worldflow))
   - `chunkflow-1.0.2.jar` ([ChunkFlow](https://www.curseforge.com/minecraft/mc-mods/chunkflow))
6. Start your server or singleplayer world!

---

## 💬 Frequently Asked Questions (FAQ)

**Q: Can I run OTG-Flow without WorldFlow or ChunkFlow?**
**A:** No. All three mods enforce mutual hard dependencies at startup because they are built and tested together exclusively for `RLCraft Dregora v1.2.0-beta-3.1`.

**Q: Can I replace stock OTG with OTG-Flow in an existing `RLCraft Dregora v1.2.0-beta-3.1` world?**
**A:** Yes, as long as you back up your world first and install all three Flow JARs together. OTG-Flow preserves the `openterraingenerator` mod ID and deterministic worldgen math (plus backported `v9.10` fixes).

**Q: Is Bukkit / Spigot supported?**
**A:** No. Legacy Bukkit code was removed; OTG-Flow targets Forge and Cleanroom 1.12.2 only.

**Q: Is the project still maintained?**
**A:** No, it is on indefinite hiatus and archived read-only on [GitHub](https://github.com/Brilliafy/OTG-Flow). Anyone is welcome to fork it under the MIT License.

---

## 📜 Open-Source Licensing and Original Credits

**OTG-Flow (OpenTerrainGenerator: Flow Edition)** is an open-source, modernized fork of **[OpenTerrainGenerator (OTG)](https://www.curseforge.com/minecraft/mc-mods/open-terrain-generator)**.

- **Original Mod on CurseForge:** [OpenTerrainGenerator](https://www.curseforge.com/minecraft/mc-mods/open-terrain-generator)
- **Original Source Code:** [PG85/OpenTerrainGenerator on GitHub](https://github.com/PG85/OpenTerrainGenerator)
- **License:** Released under the permissive **[MIT License](https://github.com/Brilliafy/OTG-Flow/blob/main/LICENSE)**. All original copyright notices from Team OTG and TerrainControl are preserved in full.
- **Credits:** Created by **Team OTG** (PG85, RutgerKok, Timethor, Oloflarsson, Khorn/Wickth, Authvin, SuperCoder79, and contributors), with upstream `1.12-OTG+` contributions from **Meldexun** ([PR #1020](https://github.com/PG85/OpenTerrainGenerator/pull/1020)) and **NLBlackEagle** ([PR #986](https://github.com/PG85/OpenTerrainGenerator/pull/986), [PR #991](https://github.com/PG85/OpenTerrainGenerator/pull/991)), plus `v9.10` commits `b7cc7ed4` and `828fcb30`. Flow Edition engineering by Brilliafy.
