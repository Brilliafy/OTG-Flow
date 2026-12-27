# OpenTerrainGenerator: Flow Edition (`OTG-Flow`)

**Concurrent, Thread-Confined, Allocation-Pruned World Engine for Minecraft 1.12.2**

`OTG-Flow` (`v9.7.1V` with `v9.10` upstream bugfixes backported) is a drop-in, concurrency-hardened fork of [OpenTerrainGenerator](https://www.curseforge.com/minecraft/mc-mods/open-terrain-generator) engineered for Minecraft 1.12.2 on Cleanroom and Forge. It keeps the original `openterraingenerator` mod ID and produces bit-exact presets for Dregora, DregoraRL, and Biome Bundle while eliminating the mutable seed races, plotter stalls, and multi-gigabyte heap churn of stock OTG.

Pair it with **[WorldFlow](https://www.curseforge.com/minecraft/mc-mods/worldflow)** for parallel multi-core generation, cross-chunk cascade elimination, Starlight-style lighting, and 25+ mod optimizations, and with **[ChunkFlow](https://www.curseforge.com/minecraft/mc-mods/chunkflow)** for lock-free positional `.mca` region I/O, async NBT saving, pooled zlib, and directional chunk streaming. All six major dimensions (Overworld, Nether, The End, The Aether, The Underneath, and Lost Cities) are verified corruption-free with the Flow suite.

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

## Measured DregoraRL Improvements

Measured on the full DregoraRL pack running Cleanroom, `WorldFlow 1.0.3`, `ChunkFlow 1.0.1`, and `OTG-Flow v9.7.1V` (Java 25, ZGC, 8 GB heap):

| Metric | Prior OTG-Flow Baseline | Pass 5 `OTG-Flow v9.7.1V` | Change |
| :--- | :---: | :---: | :---: |
| **`BO4Plot` lock wait total / max** | `257,966 ms` / `13,085.2 ms` | `74,152 ms` / `3,924.4 ms` | **-71% / -70%** |
| **`BO4Plot` lock hold total / max** | `60,916 ms` / `12,810.8 ms` | `25,268 ms` / `3,702.8 ms` | **-59% / -71%** |
| **`CustomObjectCollection` load total** | `173,196 ms` | `82,583 ms` | **-52%** |
| **`TreeGen` total time** | `64,727 ms` | `28,276 ms` | **-56%** |
| **`CustomObjectGen` total time** | `82,636 ms` | `16,916 ms` | **-80%** |
| **Average `doPop` per chunk** | `190.7 ms` | `135.7 ms` | **-29%** |

On controlled radius-32 (4,225 chunks) tests, the Flow suite hits **140.0 chunks/s** on the default OTG preset (vs 119.3 chunks/s stock OTG) and **80.3 chunks/s** on cold DregoraRL terrain with zero concurrency errors.

## Installation and Compatibility

Install Minecraft 1.12.2 on Cleanroom or Forge `14.23.5.2860+`, add MixinBooter (`10.2+`, `11.8+` recommended on plain Forge), remove any old `OpenTerrainGenerator-*.jar`, and place `OTG-Flow-1.12.2-v9.7.1V.jar` into `mods/`. Existing worlds can swap safely from stock OTG because the mod ID and generation math are unchanged. Preserves full compatibility with **Dregora**, **DregoraRL**, **Biome Bundle**, **Biome Bundle O' Plenty**, **JEID**, **FermiumMixins** (`1.0.10` and `1.0.15`), and custom BO2/BO3/BO4 presets.

## Credits and License

OTG-Flow is a fork of [OpenTerrainGenerator](https://github.com/PG85/OpenTerrainGenerator) by **Team OTG** (PG85, RutgerKok, Timethor, Oloflarsson, Khorn/Wickth, Authvin, SuperCoder79, and contributors), with upstream `1.12-OTG+` contributions from **Meldexun** ([PR #1020](https://github.com/PG85/OpenTerrainGenerator/pull/1020)) and **NLBlackEagle** ([PR #986](https://github.com/PG85/OpenTerrainGenerator/pull/986), [PR #991](https://github.com/PG85/OpenTerrainGenerator/pull/991)) plus `v9.10` commits `b7cc7ed4` and `828fcb30`. Flow Edition optimizations by Brilliafy under the [MIT License](https://github.com/Brilliafy/OTG-Flow/blob/main/LICENSE).
