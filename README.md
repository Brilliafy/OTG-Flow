<div align="center">

# OpenTerrainGenerator: Flow Edition (`OTG-Flow`)

**Concurrent, Thread-Confined, Allocation-Pruned World Engine for Minecraft 1.12.2**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.12.2-blue.svg?style=flat-square&logo=minecraft)](https://minecraft.net/)
[![Platform](https://img.shields.io/badge/Platform-Cleanroom%20%7C%20Forge-orange.svg?style=flat-square)](https://github.com/CleanroomMC)
[![Version](https://img.shields.io/badge/Version-v9.7.1V%20%2B%20v9.10%20fixes-brightgreen.svg?style=flat-square)](https://github.com/Brilliafy/OTG-Flow)
[![Java](https://img.shields.io/badge/Java-8%20to%2025%20(Cleanroom)-success.svg?style=flat-square&logo=openjdk)](https://openjdk.org/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)

</div>

`OTG-Flow` is a concurrency-hardened, heavily optimized fork of [OpenTerrainGenerator](https://github.com/PG85/OpenTerrainGenerator) built specifically for Minecraft 1.12.2 on Cleanroom and Forge. It preserves bit-exact terrain, biome, and structure output for presets such as Dregora, DregoraRL, and Biome Bundle while eliminating the mutable static state, single-threaded plotter bottlenecks, and multi-gigabyte heap churn that plague stock OTG under parallel generation.

It ships as part of the Flow worldgen suite alongside [WorldFlow](https://github.com/Brilliafy/WorldFlow) (parallel chunk generation, lighting, cascade elimination, and mod optimizations) and [ChunkFlow](https://github.com/Brilliafy/ChunkFlow) (lock-free positional region I/O, async NBT saving, pooled zlib, and directional streaming). All six major dimensions tested in modern Dregora packs (Overworld, Nether, The End, The Aether, The Underneath, and Lost Cities) generate cleanly with zero known corruption issues.

## Why Stock OTG Stalls Under Concurrency

Stock OpenTerrainGenerator releases (v9.0 through v9.7) were designed when Minecraft 1.12.2 world generation was strictly single-threaded. `Layer` and `LayerBiomeInBiome` stored mutable RNG seeds (`worldSeed`, `chunkSeed`, `groupSeed`) in shared instance fields, so concurrent workers overwrote each other's seeds and corrupted biome boundaries or threw exceptions. Biome lookups poured into a single unsynchronized `FifoMap`, `CustomStructurePlotter` relied on unsynchronized maps and hardcoded `Thread.sleep(20)` pauses, and unpooled `ChunkCoordinate` creation churned tens of gigabytes of young-generation garbage during BO3 and BO4 evaluations. On top of that, stock builds were pinned to Gradle 4.x and ForgeGradle 2.x, blocking modern JDK toolchains and Cleanroom compatibility.

OTG-Flow fixes every one of those structural flaws while keeping the standard `openterraingenerator` mod ID, config layout, and exact worldgen math.

## Architecture and Optimizations

```mermaid
flowchart LR
    W["Parallel Workers (WorldFlow)"] --> BL["Thread-Confined Biome Layers & ArraysCache"]
    W --> BC["Thread-Local FifoMap Biome Cache"]
    W --> CC["Per-Thread Canonical ChunkCoordinate Cache"]
    W --> PW["Prewarm BO4 Bounds & Branch Tree (Outside Locks)"]
    PW --> PL["1024-Stripe 32x32 Macro-Cell Plotter Locks"]
    PL --> OS["Lock-Free ObjectSpawner Save Gate"]
```

| Subsystem | Stock OTG (v9.0 to v9.7) | OTG-Flow (`v9.7.1V` + `v9.10` Fixes) | Result |
| :--- | :--- | :--- | :--- |
| **Biome layer RNG state** | Mutable shared instance fields in `Layer` | Thread-confined `ThreadLocal<Scratch>` | Lock-free concurrent biome generation with zero seed races |
| **Biome cache** | Single unsynchronized `FifoMap` | `ThreadLocal<FifoMap>` with capped sizing and `ArraysCache` pooling | Zero lock contention and lower steady-state memory |
| **Coordinate pooling** | Fresh `ChunkCoordinate` per block check | 256-slot per-thread canonical bitwise cache | Eliminates Coordinate allocation churn from GC hotspots |
| **BO4 structure plotting** | Unsynchronized maps and `Thread.sleep(20)` | 1024-stripe `32x32` macro-cell lock array with `tryLock()` fast path and `ConcurrentHashMap` | High-throughput parallel BO4 plotting with 4x smaller locked area |
| **BO4 prewarming** | Cold branch/bounds reads while holding plotter locks | `prewarmBranches` (`depth=16, budget=2048`), `prewarmBo4Candidate`, and `ensureSpawnPlotOutsideRegionLock` run outside `plotStripes` | Stops single deep structures from stalling sibling workers |
| **BO4 structure internals** | `Stack`/`Vector`, `ArrayList.remove`, `Math.sqrt(Math.pow(...))`, eager strings | `LinkedHashSet`, `HashMap` refcounts, exact `long` squared distances, cached `canSpawnStartInBiome`, indexed `replacesBO3Branches`, lazy `ObjectsToSpawnInfo`, inlined 4-way rotation in `checkCollision` | Cuts `BO4Plot` lock wait by 71% and hold time by 59% |
| **BO4 column dedup and writer** | `O(cols^2)` `ArrayList` dedup and per-block `BO4BlockContainer` allocs | Lazy `LongOpenHashSet`, bounded `MATERIAL_CACHE` (256), `LinkedHashSet` in `writeToBO4DataFile()` | `O(1)` amortized dedup and reduced object churn |
| **Object loading and I/O** | `CopyOnWriteArrayList` copies, 512-byte buffers, redundant `.bo4` fallback re-reads | Removed unread `CopyOnWriteArrayList` fields, 64 KiB `CompressionUtils`/`BO4Config`/`DataUtil`/`NamedBinaryTag`/`FileSettingsReader`/`LayerFromImage` buffers, right-sized `[2048, 65536]` `FileSettingsReaderOTGPlus` buffers, `toLowerIfNeeded`, `ThreadLocal<byte[]>` in `StreamHelper`, skip redundant `"bo4"` fallback | Cuts `CustomObjectCollection` load time by 52% |
| **Worldgen resources** | Boxed `treeChances`, 2D `byte[32][32]` ore height arrays, redundant checks | Primitive `int[]` `treeChancesArr` with lock-free profiling (`snapshotTreeMetrics()`), generation-stamped flat `int[1024]` `OreGen` height cache, `PlantGen` air-first short-circuit, hoisted `SurfacePatchGen` parsing, `UnderWaterOreGen` squared-radius early skip, `MaterialSet` single-world fast path | Substantial CPU savings across hot population loops |
| **Thread safety hardening** | Non-volatile `BO3`/`TreeGen` fields, plain `HashMap` in `MobSpawnGroupHelper`, locked `ObjectSpawner` | `volatile` publication barriers, `ConcurrentHashMap` in `MobSpawnGroupHelper`, lock-free `AtomicInteger`/`AtomicBoolean` save gate in `ObjectSpawner` | Zero races under concurrent population and save quiesce |
| **Block and placement path** | Per-block `BlockPos` allocations, legacy material lookups | Reusable `MutableBlockPos` in `OTGChunkGenerator.setBlock`, `BlockContainer`/`TagContainer`/`TagProvider` from upstream `1.12-OTG+` | Faster block placement and lower GC pressure |
| **FermiumMixins ABI** | Unmatched method targets when refactored | Preserves stock `mergeRegionData` descriptor in `CustomStructureFileManager` and stock `ObjectSpawner` fields | Drop-in compatibility with FermiumMixins `1.0.10` and `1.0.15` |
| **Platform and build** | Gradle 4.9, ForgeGradle 2.3, unused Bukkit subproject | Gradle 8.14.3, ForgeGradle 6.0.44, Bukkit removed (~9,700 lines pruned) | Clean JDK 21 builds targeting Java 8 bytecode for Cleanroom and Forge |

## Backported Upstream `v9.10` Fixes

OTG-Flow includes both bugfix commits from `PG85/OpenTerrainGenerator` `1.12-OTG+` `v9.10` along with the upstream `LayerBiome` bit-clearing prerequisite. In `LayerBiome.java`, stale `BiomeBits`, `IceBit`, and `BiomeBitsAreSetBit` flags are now cleared before writing a newly selected biome ID (preventing old depth bits from OR'ing into the new ID), and selection enforces `biome.getBiomeConfig().biomeSize == this.depth` so biomes no longer inflate past their configured size.

The BO4 persistence fix (`828fcb30`) corrects four separate bugs: `CustomStructureCache.isBo4ChunkOccupied` now calls `worldInfoChunksContainsKey(chunkCoord)` instead of querying the region-keyed map with a chunk coordinate; `StructureDataRegion.getStructures(ChunkCoordinate regionCoord)` emits true world chunk coordinates rather than region-internal offsets; `CustomStructureFileManager` reads `chunkCoords` from the inner stream `in2` (fixing an outer-stream read bug) and automatically repairs legacy region-internal coordinates on load; and `ChunkCoordinate.regionContains` converts block coordinates via `fromBlockCoords` instead of `fromChunkCoords`.

## Measured Performance and Stability

Real-world profiling on the full **DregoraRL** pack running Cleanroom, `WorldFlow 1.0.3`, `ChunkFlow 1.0.1`, and `OTG-Flow v9.7.1V` (Java 25, ZGC, 8 GB heap) across multi-dimension exploration shows dramatic reductions in both lock stalls and resource generation time compared to the prior OTG-Flow baseline (`worldflow-trace-20261226-110459` vs Pass 5 `latest.log`):

| Metric | Prior OTG-Flow Baseline | Pass 5 `OTG-Flow v9.7.1V` | Change |
| :--- | :---: | :---: | :---: |
| **`BO4Plot` lock wait total** | `257,966 ms` | `74,152 ms` | **-71%** |
| **`BO4Plot` max single wait** | `13,085.2 ms` | `3,924.4 ms` | **-70%** |
| **`BO4Plot` lock hold total** | `60,916 ms` | `25,268 ms` | **-59%** |
| **`BO4Plot` max single hold** | `12,810.8 ms` | `3,702.8 ms` | **-71%** |
| **`CustomObjectCollection` load total** | `173,196 ms` | `82,583 ms` | **-52%** |
| **`TreeGen` total time** | `64,727 ms` | `28,276 ms` | **-56%** |
| **`CustomObjectGen` total time** | `82,636 ms` | `16,916 ms` | **-80%** |
| **Average `doPop` per chunk** | `190.7 ms` | `135.7 ms` | **-29%** |
| **Chunk-level `AsyncRegionLock` contention** | n/a | `4,270 / 4,270` immediate (`cont=0`) | **0% contention** |
| **Pipeline errors / serial fallbacks** | n/a | `err=0`, `SerialFB=0` | **Zero errors** |

Earlier cold radius-32 (4,225 chunks) controlled benchmarks on Forge `14.23.5.2864` (i5-1145G7 4C/8T) reached **140.0 chunks/s** on the default OTG preset (vs 119.3 chunks/s stock OTG and 107.4 chunks/s vanilla no-mods), and **80.3 chunks/s** on DregoraRL with the full Flow trinity (vs stock OTG deadlocking/crashing under parallel load).

## Compatibility and Supported Presets

OTG-Flow preserves the `openterraingenerator` mod ID and produces identical terrain, biome placement, and structure RNG for **Dregora**, **DregoraRL**, **Biome Bundle**, **Biome Bundle O' Plenty**, and custom BO2/BO3/BO4 presets. It works alongside **Just Enough IDs (JEID)**, **FermiumMixins** (`1.0.10` and `1.0.15`), **Cleanroom**, and **Minecraft Forge 14.23.5.2860+**.

Previous Nether, End, Overworld, Aether, Underneath, and Lost Cities generation corruption issues reported during early parallel development have been fully resolved through the paired `WorldFlow` and `OTG-Flow` fixes.

## Installation

Install Minecraft 1.12.2 with Cleanroom (recommended) or Forge `14.23.5.2860+`, plus MixinBooter (`10.2+`, `11.8+` on plain Forge) or Cleanroom's built-in Mixin support. Remove any older `OpenTerrainGenerator-*.jar` from `mods/`, drop in `OTG-Flow-1.12.2-v9.7.1V.jar`, and pair it with [WorldFlow](https://github.com/Brilliafy/WorldFlow) and [ChunkFlow](https://github.com/Brilliafy/ChunkFlow) to unlock the full multi-threaded pipeline.

## Building from Source

Build from the **repository root** using JDK 21 (the root `jar` task packages the shaded fat jar; running `:forge:build` alone does not repack it):

```bash
git clone https://github.com/Brilliafy/OTG-Flow.git
cd OTG-Flow
./gradlew build --no-daemon
```

The distributable fat jar is written to `build/libs/OTG-Flow-1.12.2-v9.7.1V.jar` (~3.8 MB).

## Diagnostics and Slow-Path Logging

`TreeGen` and `BO4Plot` maintain lock-free counters exposed through WorldFlow's `/worldflow otgstats` and `OTGProf` reporting. Slow-path console warnings are gated behind `OTG.getPluginConfig().spawnLog` so release builds stay quiet unless diagnostics are explicitly enabled.

## Credits and License

OTG-Flow is a fork of [OpenTerrainGenerator](https://github.com/PG85/OpenTerrainGenerator) by **Team OTG** (PG85, RutgerKok, Timethor, Oloflarsson, Khorn/Wickth, Authvin, SuperCoder79, and contributors), incorporating upstream `1.12-OTG+` performance and bugfix contributions by **Meldexun** ([PR #1020](https://github.com/PG85/OpenTerrainGenerator/pull/1020)) and **NLBlackEagle** ([PR #986](https://github.com/PG85/OpenTerrainGenerator/pull/986), [PR #991](https://github.com/PG85/OpenTerrainGenerator/pull/991)), plus `v9.10` commits `b7cc7ed4` and `828fcb30`. Flow Edition concurrency, allocation, and I/O engineering is by Brilliafy under the [MIT License](LICENSE).
