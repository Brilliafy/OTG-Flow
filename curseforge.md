# OpenTerrainGenerator: Flow Edition (`OTG-Flow`)

**WARNING: HARD MUTUAL DEPENDENCY, EXCLUSIVE TARGET & EXPERIMENTAL DISCLAIMER**

*Project status: indefinite hiatus (no longer actively maintained, though all previously reported chunk/dimension corruption issues are resolved and performance is solid).*

All three Flow mods MUST be installed together. Removing any one stops startup:
- **[OTG-Flow](https://github.com/Brilliafy/OTG-Flow)** (`openterraingenerator`) **REQUIRES** both **[WorldFlow](https://github.com/Brilliafy/WorldFlow)** (`worldflow`) and **[ChunkFlow](https://github.com/Brilliafy/ChunkFlow)** (`chunkflow`).
- **[WorldFlow](https://github.com/Brilliafy/WorldFlow)** and **[ChunkFlow](https://github.com/Brilliafy/ChunkFlow)** both **REQUIRE** **OTG-Flow** (stock `OpenTerrainGenerator 9.7` is rejected at startup) and each other.
- Enforced directly in the JARs via acyclic Forge `required-after` ordering (`openterraingenerator` -> `chunkflow` -> `worldflow`) plus runtime `MissingModsException` checks in `FMLPreInitializationEvent` so Forge never hits a circular sort crash.

**Made EXCLUSIVELY for `RLCraft Dregora v1.2.0-beta-3.1`.** Other modpacks, stock RLCraft, or other Dregora versions are untested and unsupported.

**ALWAYS BACK UP YOUR WORLDS before installing or updating.** Tested across **Overworld, Nether, The End, Lost Cities, The Aether, and The Underneath**, but still **should be considered experimental**.

---

`OTG-Flow` (`v9.7.1V` with `v9.10` upstream bugfixes backported) is a concurrency-hardened, heavily optimized fork of [OpenTerrainGenerator](https://www.curseforge.com/minecraft/mc-mods/open-terrain-generator) engineered for Minecraft 1.12.2 on Cleanroom and Forge. It keeps the original `openterraingenerator` mod ID and deterministic worldgen math for `RLCraft Dregora v1.2.0-beta-3.1` while eliminating the mutable seed races, plotter stalls, and multi-gigabyte heap churn of stock OTG.

All six major dimensions (Overworld, Nether, The End, The Aether, The Underneath, and Lost Cities) are verified corruption-free with the Flow trio.

## Key Differences from Stock OpenTerrainGenerator

| Area | Stock OTG (v9.0 to v9.7) | OTG-Flow (`v9.7.1V` + `v9.10` Fixes) |
| :--- | :--- | :--- |
| **Biome pipeline** | Shared mutable RNG fields in `Layer` and global unsynchronized `FifoMap` | `ThreadLocal<Scratch>` layer state, `ThreadLocal<FifoMap>` cache, and isolated `ArraysCache` |
| **BO4 structure plotter** | Unsynchronized maps and `Thread.sleep(20)` | 1024-stripe `32x32` macro-cell locks, `tryLock()` fast path, `ConcurrentHashMap`, prewarmed bounds and branch trees (`depth=16, budget=2048`) outside locks |
| **BO4 data structures** | `Stack`/`Vector`, `ArrayList.remove`, `Math.sqrt(Math.pow(...))`, `O(cols^2)` dedup | `LinkedHashSet`, refcounted `HashMap`, exact `long` squared distances, `LongOpenHashSet` column dedup, cached `canSpawnStartInBiome`, indexed `replacesBO3Branches`, lazy `ObjectsToSpawnInfo` |
| **Coordinate and block churn** | Fresh `ChunkCoordinate` and `BlockPos` per check | 256-slot per-thread canonical `ChunkCoordinate` cache and reusable `MutableBlockPos` in `OTGChunkGenerator.setBlock` |
| **Object loading and I/O** | `CopyOnWriteArrayList` copies, 512-byte buffers, redundant `.bo4` fallback re-reads | 64 KiB stream buffers, right-sized `[2048, 65536]` settings reader buffers, `ThreadLocal<byte[]>` stream scratch, skipped redundant `"bo4"` fallback |
| **Worldgen resources** | Boxed `treeChances`, 2D ore height arrays, repeated lookups | Primitive `int[]` `treeChancesArr` with profiling, generation-stamped flat `OreGen` height cache, `PlantGen` air-first skip, `UnderWaterOreGen` squared-radius early exit, `MaterialSet` single-world fast path |
| **Upstream `v9.10` fixes** | Stale biome bits, oversized biomes, region-internal BO4 save coords, `in` vs `in2` stream read | All fixed and backported (including legacy region-internal coordinate auto-repair on load) |
| **Build and platform** | Gradle 4.9, ForgeGradle 2.3, legacy Bukkit code | Gradle 8.14.3, ForgeGradle 6.0.44, Bukkit removed, Java 8 bytecode compatible with Java 8 through 25 |

## Suite-Wide Injected Mods & Optimizations (30 Mixin Configs, 148 Classes)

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

## Latest Measured Wins

Measured on `RLCraft Dregora` running Cleanroom, Java 25, ZGC, 8 GB heap, `WorldFlow 1.0.3` + `ChunkFlow 1.0.1` + `OTG-Flow v9.7.1V` (`worldflow-trace-20261226-110459` baseline vs Pass 5 `latest.log`):

| Metric | Prior Baseline | Pass 5 Latest | Change |
| :--- | :---: | :---: | :---: |
| **`BO4Plot` lock wait total / max** | `257,966 ms` / `13,085.2 ms` | `74,152 ms` / `3,924.4 ms` | **-71% / -70%** |
| **`BO4Plot` lock hold total / max** | `60,916 ms` / `12,810.8 ms` | `25,268 ms` / `3,702.8 ms` | **-59% / -71%** |
| **`CustomObjectCollection` load total** | `173,196 ms` | `82,583 ms` | **-52%** |
| **`TreeGen` total time** | `64,727 ms` | `28,276 ms` | **-56%** |
| **`CustomObjectGen` total time** | `82,636 ms` | `16,916 ms` | **-80%** |
| **Average `doPop` per chunk** | `190.7 ms` | `135.7 ms` | **-29%** |
| **`AsyncRegionLock` contention** | n/a | `4,270 / 4,270` immediate (`cont=0`) | **0% contention** |
| **Pipeline errors / `SerialFB`** | n/a | `err=0`, `SerialFB=0` | **Zero errors** |

On controlled radius-32 (4,225 chunks) tests, the Flow suite hits **140.0 chunks/s** on default OTG terrain (vs 119.3 chunks/s stock OTG and 107.4 chunks/s vanilla no-mods) and **80.3 chunks/s** on cold DregoraRL terrain (vs stock OTG crashing/deadlocking). Latest verification passes **79 / 79** `model_check.py` checks and **148 mixin classes across 30 configs** (99 SRG refmap entries, 83 OTG-Flow ABI refs) in `verify_mixins.py`.

## Installation

Install Minecraft `1.12.2` on Cleanroom (recommended) or Forge `14.23.5.2864+`, add MixinBooter (`10.2+`, `11.8+` on plain Forge), remove any older `OpenTerrainGenerator-*.jar`, and place **all three required jars** into `mods/`:
- `OTG-Flow-1.12.2-v9.7.1V.jar`
- `worldflow-1.0.3.jar` ([WorldFlow](https://github.com/Brilliafy/WorldFlow))
- `chunkflow-1.0.1.jar` ([ChunkFlow](https://github.com/Brilliafy/ChunkFlow))

## Credits and License

OTG-Flow is a fork of [OpenTerrainGenerator](https://github.com/PG85/OpenTerrainGenerator) by **Team OTG** (PG85, RutgerKok, Timethor, Oloflarsson, Khorn/Wickth, Authvin, SuperCoder79, and contributors), with upstream `1.12-OTG+` contributions from **Meldexun** ([PR #1020](https://github.com/PG85/OpenTerrainGenerator/pull/1020)) and **NLBlackEagle** ([PR #986](https://github.com/PG85/OpenTerrainGenerator/pull/986), [PR #991](https://github.com/PG85/OpenTerrainGenerator/pull/991)) plus `v9.10` commits `b7cc7ed4` and `828fcb30`. Flow Edition optimizations by Brilliafy under the [MIT License](https://github.com/Brilliafy/OTG-Flow/blob/main/LICENSE).
