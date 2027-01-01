package com.pg85.otg.customobjects.structures.bo4;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.pg85.otg.OTG;
import com.pg85.otg.common.LocalBiome;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.configuration.biome.BiomeConfig;
import com.pg85.otg.customobjects.bo4.BO4;
import com.pg85.otg.customobjects.bo4.BO4Config;
import com.pg85.otg.customobjects.structures.CustomStructure;
import com.pg85.otg.customobjects.structures.CustomStructureCache;
import com.pg85.otg.customobjects.structures.CustomStructureFileManager;
import com.pg85.otg.customobjects.structures.PlottedChunksRegion;
import com.pg85.otg.customobjects.structures.StructuredCustomObject;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.generator.resource.CustomStructureGen;
import com.pg85.otg.logging.LogMarker;
import com.pg85.otg.util.ChunkCoordinate;
import com.pg85.otg.util.LRUCache;
import com.pg85.otg.util.bo3.Rotation;

public class CustomStructurePlotter
{
	private static final Object PLOTTED_PRESENT = new Object();

	private static int boundedCacheMax() {
		long maxMb = Math.max(1L, Runtime.getRuntime().maxMemory() / (1024L * 1024L));
		return (int) Math.max(2048L, Math.min(16384L, maxMb));
	}
	// Structurecache holds plotted structures/branches/smoothing areas in unpopulated chunks.
    private final Map<ChunkCoordinate, BO4CustomStructure[][]> bo4StructureCache; // Per region
    // Flat lock-free pending structure store: one atomic remove-claim per chunk.
    private final ConcurrentHashMap<ChunkCoordinate, BO4CustomStructure> flatStructures = new ConcurrentHashMap<>();
    
    // plottedChunks holds a chunkcoord for every chunk outside the 
    // pregenerated region that has had its populate method called.
    private final Map<ChunkCoordinate, PlottedChunksRegion> plottedChunks; // Per region

	// Used to find distance between structures and structure groups, only stores 1 chunk per structure in the 
	// calculated center of the structure.
	private final Map<String, List<ChunkCoordinate>> spawnedStructuresByName;  // structure name -> start chunk coords. Saved to disk.
	private final Map<String, Map<ChunkCoordinate, Integer>> spawnedStructuresByGroup; // group name -> Map<ChunkCoord, Radius>. Saved to disk.    

	// One-time spawn-BO4 initialization monitor (never touched again after chunk 1).
	private final Object spawnPlotMonitor = new Object();
	// Strict lock order: spawnPlotMonitor -> plotModeLock (read for striped, write for global) -> plotStripes[ascending].
	// Normal striped BO4 plotters share the readLock (full parallel throughput), while global/spawn
	// plotters hold the writeLock (100% exclusive against BOTH global and striped plotters).
	private final java.util.concurrent.locks.ReentrantReadWriteLock plotModeLock =
			new java.util.concurrent.locks.ReentrantReadWriteLock(true);

	// Lock-free telemetry counters (read via reflection by WorldFlow Diag).
	public static final java.util.concurrent.atomic.AtomicLong PLOT_WAIT_NANOS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong PLOT_HOLD_NANOS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong PLOT_MAX_WAIT_NANOS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong PLOT_MAX_HOLD_NANOS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong PLOT_GLOBAL_CALLS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong PLOT_STRIPE_CALLS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong PLOT_FAST_SKIPS = new java.util.concurrent.atomic.AtomicLong();
	private static final long PLOT_SLOW_LOG_NANOS = 50_000_000L;

	public static String snapshotMetrics() {
		return String.format(java.util.Locale.ROOT,
				"g=%d s=%d skip=%d waitTot=%.0fms waitMax=%.1fms holdTot=%.0fms holdMax=%.1fms",
				PLOT_GLOBAL_CALLS.get(), PLOT_STRIPE_CALLS.get(), PLOT_FAST_SKIPS.get(),
				PLOT_WAIT_NANOS.get() / 1_000_000.0, PLOT_MAX_WAIT_NANOS.get() / 1_000_000.0,
				PLOT_HOLD_NANOS.get() / 1_000_000.0, PLOT_MAX_HOLD_NANOS.get() / 1_000_000.0);
	}

	// 2048-stripe macro-region lock table (16x16 chunks = 256x256 blocks per cell).
	// 4x smaller cells than 32x32 cut false BO4 lock waits dramatically while preserving
	// full mutual exclusion via shared canonical ascending stripe order.
	private static final int PLOT_STRIPE_COUNT = 2048;
	private static final int PLOT_STRIPE_MASK = PLOT_STRIPE_COUNT - 1;
	private static final int PLOT_MACRO_SHIFT = 4; // 16 chunks per macro cell
	private static final int PLOT_SMALL_RADIUS = 16;
	private static final int PLOT_MEDIUM_RADIUS = 32;
	private static final int PLOT_MACRO_RADIUS = 64;
	private final java.util.concurrent.locks.ReentrantLock[] plotStripes = createPlotStripes();

	private static java.util.concurrent.locks.ReentrantLock[] createPlotStripes() {
		java.util.concurrent.locks.ReentrantLock[] locks = new java.util.concurrent.locks.ReentrantLock[PLOT_STRIPE_COUNT];
		for (int i = 0; i < PLOT_STRIPE_COUNT; i++) {
			locks[i] = new java.util.concurrent.locks.ReentrantLock();
		}
		return locks;
	}

	private int[] sortedMacroStripes(int cx, int cz, int cellRadius) {
		int rx0 = cx >> PLOT_MACRO_SHIFT;
		int rz0 = cz >> PLOT_MACRO_SHIFT;
		int side = (cellRadius << 1) + 1;
		int[] tmp = new int[side * side];
		int n = 0;
		for (int dx = -cellRadius; dx <= cellRadius; dx++) {
			for (int dz = -cellRadius; dz <= cellRadius; dz++) {
				int rx = rx0 + dx;
				int rz = rz0 + dz;
				tmp[n++] = ((rx * 73856093) ^ (rz * 19349663)) & PLOT_STRIPE_MASK;
			}
		}
		java.util.Arrays.sort(tmp);
		int unique = 0;
		for (int i = 0; i < n; i++) {
			if (unique == 0 || tmp[i] != tmp[unique - 1]) {
				tmp[unique++] = tmp[i];
			}
		}
		return unique == n ? tmp : java.util.Arrays.copyOf(tmp, unique);
	}

	// O(1) spatial hash indices replacing O(N) CopyOnWriteArrayList/Map scans in frequency checks.
	private static final class SpatialCoordIndex {
		private static final int CELL_SHIFT = 5; // 32x32 chunks per bucket
		private final ConcurrentHashMap<String, ConcurrentHashMap<Long, ConcurrentHashMap<ChunkCoordinate, Integer>>> buckets =
				new ConcurrentHashMap<>();
		private final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> maxRadius =
				new ConcurrentHashMap<>();

		private static long cellKey(int cellX, int cellZ) {
			return (((long) cellX) << 32) | (cellZ & 0xFFFFFFFFL);
		}

		void clear() {
			this.buckets.clear();
			this.maxRadius.clear();
		}

		void add(String key, ChunkCoordinate coord, int radius) {
			if (key == null || coord == null) return;
			int cx = coord.getChunkX();
			int cz = coord.getChunkZ();
			ConcurrentHashMap<Long, ConcurrentHashMap<ChunkCoordinate, Integer>> byCell =
					this.buckets.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
			ConcurrentHashMap<ChunkCoordinate, Integer> bucket =
					byCell.computeIfAbsent(cellKey(cx >> CELL_SHIFT, cz >> CELL_SHIFT), k -> new ConcurrentHashMap<>());
			bucket.merge(coord, radius, Math::max);
			this.maxRadius.computeIfAbsent(key, k -> new java.util.concurrent.atomic.AtomicInteger(0))
					.accumulateAndGet(Math.max(0, radius), Math::max);
		}

		boolean hasWithin(String key, int cx, int cz, int queryRadius, boolean useMaxWithStored) {
			ConcurrentHashMap<Long, ConcurrentHashMap<ChunkCoordinate, Integer>> byCell = this.buckets.get(key);
			if (byCell == null || byCell.isEmpty()) return false;
			java.util.concurrent.atomic.AtomicInteger maxStoredObj = this.maxRadius.get(key);
			int searchRadius = useMaxWithStored && maxStoredObj != null
					? Math.max(queryRadius, maxStoredObj.get())
					: queryRadius;
			if (searchRadius > 1024) {
				// Pathological global radius: scan occupied buckets only.
				for (ConcurrentHashMap<ChunkCoordinate, Integer> bucket : byCell.values()) {
					if (bucketHasHit(bucket, cx, cz, queryRadius, useMaxWithStored)) return true;
				}
				return false;
			}
			int minCellX = (cx - searchRadius) >> CELL_SHIFT;
			int maxCellX = (cx + searchRadius) >> CELL_SHIFT;
			int minCellZ = (cz - searchRadius) >> CELL_SHIFT;
			int maxCellZ = (cz + searchRadius) >> CELL_SHIFT;
			for (int cellX = minCellX; cellX <= maxCellX; cellX++) {
				for (int cellZ = minCellZ; cellZ <= maxCellZ; cellZ++) {
					ConcurrentHashMap<ChunkCoordinate, Integer> bucket = byCell.get(cellKey(cellX, cellZ));
					if (bucket != null && bucketHasHit(bucket, cx, cz, queryRadius, useMaxWithStored)) {
						return true;
					}
				}
			}
			return false;
		}

		private static boolean bucketHasHit(ConcurrentHashMap<ChunkCoordinate, Integer> bucket,
				int cx, int cz, int queryRadius, boolean useMaxWithStored) {
			for (Entry<ChunkCoordinate, Integer> e : bucket.entrySet()) {
				ChunkCoordinate cached = e.getKey();
				int effRadius = useMaxWithStored ? Math.max(queryRadius, e.getValue().intValue()) : queryRadius;
				if (effRadius < 0) continue;
				long dx = (long) cx - cached.getChunkX();
				long dz = (long) cz - cached.getChunkZ();
				long limit = (long) effRadius + 1L;
				// floor(sqrt(dx^2 + dz^2)) <= effRadius iff dx^2 + dz^2 < (effRadius + 1)^2
				if (dx * dx + dz * dz < limit * limit) {
					return true;
				}
			}
			return false;
		}
	}

	private final SpatialCoordIndex nameIndex = new SpatialCoordIndex();
	private final SpatialCoordIndex groupIndex = new SpatialCoordIndex();

	private volatile boolean structurePlottedAtSpawn; // Used by ObjectSpawner to make sure the structureatspawn is plotted first.

	public boolean isSpawnPlotReady() {
		return this.structurePlottedAtSpawn;
	}

	/** Triggers the one-time spawn BO4 plot without requiring callers to hold region locks. */
	public void ensureSpawnPlotOutsideRegionLock(CustomStructureCache structureCache, LocalWorld world) {
		if (this.structurePlottedAtSpawn || world == null) {
			return;
		}
		ChunkCoordinate spawnChunk = world.getSpawnChunk();
		if (spawnChunk == null) {
			return;
		}
		prewarmSpawnChunkBo4s(world, spawnChunk);
		synchronized (this.spawnPlotMonitor) {
			if (!this.structurePlottedAtSpawn) {
				java.util.concurrent.locks.ReentrantReadWriteLock.WriteLock wl = this.plotModeLock.writeLock();
				wl.lock();
				try {
					if (!this.structurePlottedAtSpawn) {
						this.structurePlottedAtSpawn = true;
						Random spawnRand = com.pg85.otg.util.helpers.RandomHelper.getRandomForCoords(
								spawnChunk.getChunkX() * 16 + 8, spawnChunk.getChunkZ() * 16 + 7, world.getSeed());
						plotStructuresInternal(structureCache, null, null, world, spawnRand, spawnChunk, true);
					}
				} finally {
					wl.unlock();
				}
			}
		}
	}

	private static void prewarmSpawnChunkBo4s(LocalWorld world, ChunkCoordinate spawnChunk) {
		try {
			LocalBiome biome = world.getBiome(spawnChunk.getBlockX() + 8, spawnChunk.getBlockZ() + 7);
			if (biome == null || biome.getBiomeConfig() == null) return;
			java.util.List<CustomStructureGen> gens = biome.getBiomeConfig().getCustomStructures();
			if (gens == null || gens.isEmpty()) return;
			for (CustomStructureGen gen : gens) {
				if (gen == null) continue;
				for (StructuredCustomObject obj : gen.getObjects(world.getName())) {
					if (obj instanceof BO4) {
						prewarmBo4Candidate(world, (BO4) obj);
					}
				}
			}
		} catch (Throwable ignored) {
		}
	}
	
	// Non-persistent caches (optimisations) - concurrent maps safe for parallel spawns
	private final Map<ChunkCoordinate, ArrayList<String>> structureNamesPerChunk;
	private final Map<ChunkCoordinate, Object> plottedChunksFastCache;
	// Shared immutable-after-build map of biome name -> BO4 structure names (avoids rebuilding per chunk).
	private final ConcurrentHashMap<String, ArrayList<String>> biomeStructureNamesCache = new ConcurrentHashMap<>();

	private ArrayList<String> getOrBuildBiomeStructureNames(LocalBiome localBiome) {
		String bName = localBiome.getName();
		ArrayList<String> cached = this.biomeStructureNamesCache.get(bName);
		if (cached != null) {
			return cached;
		}
		BiomeConfig cfg = localBiome.getBiomeConfig();
		ArrayList<String> built = new ArrayList<String>();
		if (cfg != null) {
			for (CustomStructureGen res : cfg.getCustomStructures()) {
				for (String bo4Name : res.objectNames) {
					built.add(bo4Name);
				}
			}
		}
		ArrayList<String> prev = this.biomeStructureNamesCache.putIfAbsent(bName, built);
		return prev != null ? prev : built;
	}
	
	public CustomStructurePlotter()
	{
		// Non-persistent caches (bounded, incremental eviction)
		this.structureNamesPerChunk = new com.pg85.otg.util.BoundedConcurrentCache<>(boundedCacheMax() * 2);
        this.plottedChunksFastCache = new com.pg85.otg.util.BoundedConcurrentCache<>(boundedCacheMax());
        
        // Persistent caches
        this.spawnedStructuresByName = new ConcurrentHashMap<>();
        this.spawnedStructuresByGroup = new ConcurrentHashMap<>();
        this.bo4StructureCache = new ConcurrentHashMap<>();
        this.plottedChunks = new ConcurrentHashMap<>(); 
	}

	// Structure cache
	
	private boolean structureCacheContainsKey(ChunkCoordinate chunkCoordinate)
	{
		return this.flatStructures.containsKey(chunkCoordinate);
	}
	
	private void addToStructureCache(ChunkCoordinate chunkCoordinate, BO4CustomStructure structure)
	{
		if (structure != null)
		{
			this.flatStructures.put(chunkCoordinate, structure);
		}
	}
	
	private void removeFromStructureCache(ChunkCoordinate chunkCoordinate)
	{
		this.flatStructures.remove(chunkCoordinate);
	}
	
	private BO4CustomStructure getFromStructureCache(ChunkCoordinate chunkCoordinate)
	{
		return this.flatStructures.get(chunkCoordinate);
	}

	// Populated chunks cache
	
	private boolean plottedChunksContainsKey(ChunkCoordinate chunkCoordinate)
	{
		ChunkCoordinate regionCoord = chunkCoordinate.toRegionCoord();
		PlottedChunksRegion chunkRegion = plottedChunks.get(regionCoord);
		return chunkRegion != null && chunkRegion.getChunk(chunkCoordinate.getRegionInternalX(), chunkCoordinate.getRegionInternalZ());
	}
	
	private void addToPlottedChunks(ChunkCoordinate chunkCoordinate)
	{
		ChunkCoordinate regionCoord = chunkCoordinate.toRegionCoord();
		PlottedChunksRegion chunkRegion = this.plottedChunks.computeIfAbsent(regionCoord, k -> new PlottedChunksRegion());
		chunkRegion.setChunk(chunkCoordinate.getRegionInternalX(), chunkCoordinate.getRegionInternalZ());
	}	
	
	// Used while calculating branches
    public boolean isBo4ChunkPlotted(LocalWorld world, ChunkCoordinate chunkCoordinate)
	{
	    // Check if any other structures are in this chunk
    	boolean bFound =
			world.isInsidePregeneratedRegion(chunkCoordinate) || // Guaranteed to have been plotted and populated.
			this.plottedChunksFastCache.containsKey(chunkCoordinate) || // Has been plotted recently, still cached (fast cache).
			plottedChunksContainsKey(chunkCoordinate) // Has been plotted (slow cache).
    	;
    	if(bFound)
    	{
    		this.plottedChunksFastCache.put(chunkCoordinate, PLOTTED_PRESENT);
    	}
    	return bFound;
	}

    // Called for each structure start plotted, and each ObjectToSpawn / 
	// SmoothingArea chunk after branches have been calculated    
	public void addBo4ToStructureCache(ChunkCoordinate chunkCoordinate, BO4CustomStructure structure)
	{
		// Add to structure cache so we can spawn parts later
		addToStructureCache(chunkCoordinate, structure);

		// Add to populated chunks so we won't override
		addToPlottedChunks(chunkCoordinate);
		
		// Let plotter know the chunk is taken (fast cache, optimisation)
		setChunkOccupied(chunkCoordinate);
	}

    // Only used by ObjectSpawner. Atomic remove-claim: only one worker may spawn a chunk.
	public void spawnBO4Chunk(ChunkCoordinate chunkCoordinate, LocalWorld world, ChunkCoordinate chunkBeingPopulated)
	{
		BO4CustomStructure structureStart = this.flatStructures.remove(chunkCoordinate);
		if (structureStart != null && structureStart.start != null)
		{
			// Per-chunk spawn state is isolated (coordinate-seeded RNG, concurrent maps,
			// per-chunk smoothing lines); no monitor needed per structure.
			structureStart.spawnInChunk(chunkCoordinate, world, chunkBeingPopulated);
		} else if (structureStart != null && structureStart.start == null)
		{
			throw new RuntimeException("This shouldn't happen, please contact Team OTG about this crash.");
		}
		setChunkOccupied(chunkCoordinate);
	}

    // Only used by ObjectSpawner during population
	public BO4CustomStructure plotStructures(CustomStructureCache structureCache, LocalWorld world, Random rand, ChunkCoordinate chunkCoord)
	{
		return plotStructures(structureCache, null, null, world, rand, chunkCoord);
	}
	
	// Used by ObjectSpawner during population and /otg spawn. targetStructure and targetBiomes only used for /spawn (make that prettier?)
	public BO4CustomStructure plotStructures(CustomStructureCache structureCache, BO4 targetStructure, ArrayList<String> targetBiomes, LocalWorld world, Random rand, ChunkCoordinate chunkCoord)
	{
		return plotStructures(structureCache, targetStructure, targetBiomes, world, rand, chunkCoord, false);
	}
	
	private int getStructureCount()
	{
		// TODO: Should return all structure start points combined,
		// not just all structure names.
		return spawnedStructuresByName.entrySet().size();
	}	
	
	private void setChunkOccupied(ChunkCoordinate chunkCoord)
	{
		// Add empty list as an optimisation, so null means not handled, empty means done.
		// Use putIfAbsent so lock-free fast paths never clobber a plotted BO4 name list.
		this.structureNamesPerChunk.putIfAbsent(chunkCoord, new ArrayList<String>());
		// Use separate cache for faster isChunkPopulated lookups.
		this.plottedChunksFastCache.put(chunkCoord, PLOTTED_PRESENT);
	}
	
    /**
     * Canonical deterministic batch plotting: chunks are sorted by (cx, cz) and each
     * coordinate gets its own coordinate-seeded RNG. Used by the single-writer planner.
     */
    public void plotRegionDeterministic(CustomStructureCache structureCache, LocalWorld world, Random unused,
            java.util.Collection<ChunkCoordinate> chunks) {
        java.util.ArrayList<ChunkCoordinate> sorted = new java.util.ArrayList<>(chunks);
        sorted.sort((a, b) -> {
            int c = Integer.compare(a.getChunkX(), b.getChunkX());
            return c != 0 ? c : Integer.compare(a.getChunkZ(), b.getChunkZ());
        });
        java.util.concurrent.locks.ReentrantReadWriteLock.WriteLock wl = this.plotModeLock.writeLock();
        wl.lock();
        try {
            for (ChunkCoordinate coord : sorted) {
                Random coordRand = com.pg85.otg.util.helpers.RandomHelper.getRandomForCoords(
                        coord.getChunkX() * 16 + 8, coord.getChunkZ() * 16 + 7, world.getSeed());
                plotStructuresInternal(structureCache, null, null, world, coordRand, coord, false);
            }
        } finally {
            wl.unlock();
        }
    }

    /** Canonical planner entry: plot self and the three +X/+Z neighbours in sorted order. */
    public void planChunkDeterministic(CustomStructureCache structureCache, LocalWorld world, ChunkCoordinate center) {
        int cx = center.getChunkX();
        int cz = center.getChunkZ();
        // Lock-free fast path: all 4 coordinates already plotted after at-spawn init.
        // Same idempotence as plotStructuresInternal's fast path, without array sort/monitor/RNG.
        if (this.structurePlottedAtSpawn
                && isBo4ChunkPlotted(world, center)
                && isBo4ChunkPlotted(world, ChunkCoordinate.fromChunkCoords(cx + 1, cz))
                && isBo4ChunkPlotted(world, ChunkCoordinate.fromChunkCoords(cx, cz + 1))
                && isBo4ChunkPlotted(world, ChunkCoordinate.fromChunkCoords(cx + 1, cz + 1))) {
            return;
        }
        // Fast path: evaluate each of the 4 coordinates outside any global lock so biomes
        // without BO4s skip locking entirely and normal BO4s (radius <= 64) use plotStripes.
        ChunkCoordinate[] coords = new ChunkCoordinate[] {
                ChunkCoordinate.fromChunkCoords(cx + 1, cz),
                ChunkCoordinate.fromChunkCoords(cx, cz + 1),
                ChunkCoordinate.fromChunkCoords(cx + 1, cz + 1),
                center
        };
        if (!this.structurePlottedAtSpawn) {
            ensureSpawnPlotOutsideRegionLock(structureCache, world);
        }
        for (ChunkCoordinate coord : coords) {
            int mode = classifyBo4Coord(world, coord);
            if (mode == 0) {
                PLOT_FAST_SKIPS.incrementAndGet();
                this.addToPlottedChunks(coord);
                setChunkOccupied(coord);
                continue;
            }
            Random coordRand = com.pg85.otg.util.helpers.RandomHelper.getRandomForCoords(
                    coord.getChunkX() * 16 + 8, coord.getChunkZ() * 16 + 7, world.getSeed());
            if (mode == 2) {
                PLOT_GLOBAL_CALLS.incrementAndGet();
                long tw = System.nanoTime();
                java.util.concurrent.locks.ReentrantReadWriteLock.WriteLock wl = this.plotModeLock.writeLock();
                wl.lock();
                try {
                    long th = System.nanoTime();
                    recordPlotWait(th - tw, coord, "global");
                    try {
                        plotStructuresInternal(structureCache, null, null, world, coordRand, coord, false);
                    } finally {
                        recordPlotHold(System.nanoTime() - th, coord, "global");
                    }
                } finally {
                    wl.unlock();
                }
            } else {
                PLOT_STRIPE_CALLS.incrementAndGet();
                int cellRadius = mode >= 10 ? (mode - 10) : (mode == 4 ? 4 : (mode == 3 ? 2 : 1));
                int[] stripes = sortedMacroStripes(coord.getChunkX(), coord.getChunkZ(), cellRadius);
                long tw = System.nanoTime();
                java.util.concurrent.locks.ReentrantReadWriteLock.ReadLock rl = this.plotModeLock.readLock();
                rl.lock();
                int lockedCount = 0;
                try {
                    for (int i = 0; i < stripes.length; i++) {
                        java.util.concurrent.locks.ReentrantLock l = this.plotStripes[stripes[i]];
                        if (!l.tryLock()) {
                            l.lock();
                        }
                        lockedCount++;
                    }
                    long th = System.nanoTime();
                    recordPlotWait(th - tw, coord, "stripe");
                    String[] plotDiag = new String[1];
                    try {
                        plotStructuresInternal(structureCache, null, null, world, coordRand, coord, false, plotDiag);
                    } finally {
                        recordPlotHold(System.nanoTime() - th, coord, "stripe", plotDiag[0]);
                    }
                } finally {
                    for (int i = lockedCount - 1; i >= 0; i--) {
                        this.plotStripes[stripes[i]].unlock();
                    }
                    rl.unlock();
                }
            }
        }
    }

    private void ensureSpawnPlot(CustomStructureCache structureCache, LocalWorld world, ChunkCoordinate chunkCoord) {
        synchronized (this.spawnPlotMonitor) {
            if (!this.structurePlottedAtSpawn) {
                java.util.concurrent.locks.ReentrantReadWriteLock.WriteLock wl = this.plotModeLock.writeLock();
                wl.lock();
                try {
                    if (!this.structurePlottedAtSpawn) {
                        this.structurePlottedAtSpawn = true;
                        ChunkCoordinate spawnChunk = world.getSpawnChunk();
                        if (!chunkCoord.equals(spawnChunk)) {
                            Random spawnRand = com.pg85.otg.util.helpers.RandomHelper.getRandomForCoords(
                                    spawnChunk.getChunkX() * 16 + 8, spawnChunk.getChunkZ() * 16 + 7, world.getSeed());
                            plotStructuresInternal(structureCache, null, null, world, spawnRand, spawnChunk, true);
                        }
                    }
                } finally {
                    wl.unlock();
                }
            }
        }
    }

    /** 0 = already plotted / no BO4 candidates, 1 = small BO4 (3x3 32x32 stripes, <=32), 2 = huge BO4 (global lock, >64), 3 = medium BO4 (5x5 32x32 stripes, 33..64). */
    private int classifyBo4Coord(LocalWorld world, ChunkCoordinate chunkCoord) {
        if (isBo4ChunkPlotted(world, chunkCoord)) {
            return 0;
        }
        LocalBiome biome = world.getBiome(chunkCoord.getBlockX() + 8, chunkCoord.getBlockZ() + 7);
        if (biome == null || biome.getBiomeConfig() == null) {
            return 1;
        }
        java.util.List<CustomStructureGen> gens = biome.getBiomeConfig().getCustomStructures();
        if (gens == null || gens.isEmpty()) {
            return 0;
        }
        boolean hasAnyBo4 = false;
        boolean needGlobal = false;
        int maxCellRadius = 1;
        for (CustomStructureGen gen : gens) {
            if (gen == null) continue;
            int idx = 0;
            for (StructuredCustomObject obj : gen.getObjects(world.getName())) {
                if (obj instanceof BO4) {
                    BO4 bo4 = (BO4) obj;
                    double chance = idx < gen.objectChances.size() ? gen.objectChances.get(idx) : 0.0;
                    idx++;
                    if (!bo4.isInvalidConfig && (int) Math.round(chance) > 0) {
                        hasAnyBo4 = true;
                        prewarmBo4Candidate(world, bo4);
                        int maxR = bo4.getConfig().frequency;
                        if (bo4.getConfig().bo4Groups != null) {
                            for (Integer gRad : bo4.getConfig().bo4Groups.values()) {
                                if (gRad != null && gRad.intValue() > maxR) {
                                    maxR = gRad.intValue();
                                }
                            }
                        }
                        if (maxR > PLOT_MACRO_RADIUS) {
                            needGlobal = true;
                        } else {
                            int r = Math.min(4, Math.max(1, (maxR + 15) >> 4));
                            if (r > maxCellRadius) {
                                maxCellRadius = r;
                            }
                        }
                    }
                }
            }
        }
        if (!hasAnyBo4) {
            return 0;
        }
        return needGlobal ? 2 : (10 + maxCellRadius);
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Void>> PREWARM_FUTURES =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final ThreadLocal<java.util.HashSet<String>> ACTIVE_PREWARMS =
            ThreadLocal.withInitial(java.util.HashSet::new);

    private static void prewarmBo4Candidate(LocalWorld world, BO4 bo4) {
        if (world == null || bo4 == null || bo4.isInvalidConfig) {
            return;
        }
        String name = bo4.getName();
        if (name == null) {
            return;
        }
        String worldName = world.getName();
        String key = (worldName != null ? worldName : "") + '\0' + name;
        java.util.HashSet<String> active = ACTIVE_PREWARMS.get();
        if (!active.add(key)) {
            return;
        }
        try {
            java.util.concurrent.CompletableFuture<Void> existing = PREWARM_FUTURES.get(key);
            if (existing != null) {
                if (!existing.isDone()) {
                    try {
                        existing.get(15L, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
            java.util.concurrent.CompletableFuture<Void> mine = new java.util.concurrent.CompletableFuture<>();
            java.util.concurrent.CompletableFuture<Void> raced = PREWARM_FUTURES.putIfAbsent(key, mine);
            if (raced != null) {
                if (!raced.isDone()) {
                    try {
                        raced.get(15L, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
            try {
                // Compute and cache BO4 minimumSize (recursive branch walk + cold disk I/O)
                // OUTSIDE macro-region stripe locks so nearby chunks never stall up to 12s.
                if (bo4.getConfig().minimumSizeTop == -1
                        || bo4.getConfig().minimumSizeBottom == -1
                        || bo4.getConfig().minimumSizeLeft == -1
                        || bo4.getConfig().minimumSizeRight == -1) {
                    try {
                        BO4CustomStructureCoordinate coord = new BO4CustomStructureCoordinate(
                                world, bo4, null, Rotation.NORTH, 0, (short) 0, 0, 0, false, false, null);
                        new BO4CustomStructure(world, coord).getMinimumSize(world);
                    } catch (InvalidConfigException e) {
                        bo4.isInvalidConfig = true;
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                com.pg85.otg.customobjects.structures.Branch[] branches = bo4.getBranches();
                if (branches == null || branches.length == 0) {
                    return;
                }
                java.util.HashSet<String> visited = new java.util.HashSet<>();
                visited.add(name);
                int[] budget = new int[] { 2048 };
                for (com.pg85.otg.customobjects.structures.Branch b : branches) {
                    if (budget[0] <= 0) {
                        break;
                    }
                    if (b instanceof com.pg85.otg.customobjects.bo4.bo4function.BO4BranchFunction) {
                        ((com.pg85.otg.customobjects.bo4.bo4function.BO4BranchFunction) b).prewarmBranches(world, 16, visited, budget);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                mine.complete(null);
            }
        } finally {
            active.remove(key);
        }
    }

    private static void recordPlotWait(long waitNs, ChunkCoordinate coord, String kind) {
        if (waitNs > 100_000L) {
            PLOT_WAIT_NANOS.addAndGet(waitNs);
            PLOT_MAX_WAIT_NANOS.accumulateAndGet(waitNs, Math::max);
            if (waitNs >= 100_000_000L && OTG.getPluginConfig().spawnLog) {
                OTG.log(LogMarker.WARN, String.format(java.util.Locale.ROOT,
                        "[OTG-Flow SlowPlotWait] kind=%s wait=%.1fms chunk=%d,%d thread=%s",
                        kind, waitNs / 1_000_000.0, coord.getChunkX(), coord.getChunkZ(), Thread.currentThread().getName()));
            }
        }
    }

    private static void recordPlotHold(long holdNs, ChunkCoordinate coord, String kind) {
        recordPlotHold(holdNs, coord, kind, null);
    }

    private static void recordPlotHold(long holdNs, ChunkCoordinate coord, String kind, String detail) {
        PLOT_HOLD_NANOS.addAndGet(holdNs);
        PLOT_MAX_HOLD_NANOS.accumulateAndGet(holdNs, Math::max);
        if (holdNs >= 250_000_000L && OTG.getPluginConfig().spawnLog) {
            OTG.log(LogMarker.WARN, String.format(java.util.Locale.ROOT,
                    "[OTG-Flow SlowPlotHold] kind=%s hold=%.1fms chunk=%d,%d thread=%s%s",
                    kind, holdNs / 1_000_000.0, coord.getChunkX(), coord.getChunkZ(),
                    Thread.currentThread().getName(), detail != null ? " " + detail : ""));
        } else if (holdNs >= PLOT_SLOW_LOG_NANOS && OTG.getPluginConfig().spawnLog) {
            OTG.log(LogMarker.INFO, String.format(java.util.Locale.ROOT,
                    "[OTG-Flow SlowPlotHold] kind=%s hold=%.1fms chunk=%d,%d thread=%s%s",
                    kind, holdNs / 1_000_000.0, coord.getChunkX(), coord.getChunkZ(),
                    Thread.currentThread().getName(), detail != null ? " " + detail : ""));
        }
    }

    public BO4CustomStructure plotStructures(CustomStructureCache structureCache, BO4 targetStructure, ArrayList<String> targetBiomes, LocalWorld world, Random rand, ChunkCoordinate chunkCoord, boolean spawningStructureAtSpawn)
    {
        // Fast path 1: already-plotted chunk after at-spawn plot has been handled. Preserve
        // stock postconditions (plotted/occupied caches) before returning.
        if (!spawningStructureAtSpawn && this.structurePlottedAtSpawn && isBo4ChunkPlotted(world, chunkCoord)) {
            this.addToPlottedChunks(chunkCoord);
            setChunkOccupied(chunkCoord);
            return null;
        }
        // Fast path 2: pure read-only biome/config check OUTSIDE any plotting lock.
        // Any biome without valid BO4 candidates skips all locks completely, while biomes
        // with normal BO4s (radius <= 64 chunks) plot in parallel under sorted macro-region
        // stripes instead of the global plotWriteMonitor.
        boolean useGlobalMonitor = spawningStructureAtSpawn || targetStructure != null;
        int macroCellRadius = 1;
        if (!useGlobalMonitor) {
            if (!this.structurePlottedAtSpawn) {
                ChunkCoordinate spawnChunk = world.getSpawnChunk();
                if (spawnChunk != null) {
                    prewarmSpawnChunkBo4s(world, spawnChunk);
                }
                synchronized (this.spawnPlotMonitor) {
                    if (!this.structurePlottedAtSpawn) {
                        java.util.concurrent.locks.ReentrantReadWriteLock.WriteLock wl = this.plotModeLock.writeLock();
                        wl.lock();
                        try {
                            if (!this.structurePlottedAtSpawn) {
                                this.structurePlottedAtSpawn = true;
                                if (spawnChunk != null && !chunkCoord.equals(spawnChunk)) {
                                    Random spawnRand = com.pg85.otg.util.helpers.RandomHelper.getRandomForCoords(
                                            spawnChunk.getChunkX() * 16 + 8, spawnChunk.getChunkZ() * 16 + 7, world.getSeed());
                                    plotStructuresInternal(structureCache, null, null, world, spawnRand, spawnChunk, true);
                                }
                            }
                        } finally {
                            wl.unlock();
                        }
                    }
                }
            }
            if (isBo4ChunkPlotted(world, chunkCoord)) {
                this.addToPlottedChunks(chunkCoord);
                setChunkOccupied(chunkCoord);
                return null;
            }
            LocalBiome biome = world.getBiome(chunkCoord.getBlockX() + 8, chunkCoord.getBlockZ() + 7);
            if (biome != null && biome.getBiomeConfig() != null) {
                java.util.List<CustomStructureGen> gens = biome.getBiomeConfig().getCustomStructures();
                if (gens == null || gens.isEmpty()) {
                    this.addToPlottedChunks(chunkCoord);
                    setChunkOccupied(chunkCoord);
                    return null;
                }
                boolean hasAnyBo4 = false;
                for (CustomStructureGen gen : gens) {
                    if (gen == null) continue;
                    int idx = 0;
                    for (StructuredCustomObject obj : gen.getObjects(world.getName())) {
                        if (obj instanceof BO4) {
                            BO4 bo4 = (BO4) obj;
                            double chance = idx < gen.objectChances.size() ? gen.objectChances.get(idx) : 0.0;
                            idx++;
                            if (!bo4.isInvalidConfig && (int) Math.round(chance) > 0) {
                                hasAnyBo4 = true;
                                prewarmBo4Candidate(world, bo4);
                                int maxR = bo4.getConfig().frequency;
                                if (bo4.getConfig().bo4Groups != null) {
                                    for (Integer gRad : bo4.getConfig().bo4Groups.values()) {
                                        if (gRad != null && gRad.intValue() > maxR) {
                                            maxR = gRad.intValue();
                                        }
                                    }
                                }
                                if (maxR > PLOT_MACRO_RADIUS) {
                                    useGlobalMonitor = true;
                                } else {
                                    int r = Math.min(4, Math.max(1, (maxR + 15) >> 4));
                                    if (r > macroCellRadius) macroCellRadius = r;
                                }
                            }
                        }
                    }
                }
                if (!hasAnyBo4) {
                    PLOT_FAST_SKIPS.incrementAndGet();
                    this.addToPlottedChunks(chunkCoord);
                    setChunkOccupied(chunkCoord);
                    return null;
                }
            }
        }
        if (useGlobalMonitor) {
            PLOT_GLOBAL_CALLS.incrementAndGet();
            long tw = System.nanoTime();
            java.util.concurrent.locks.ReentrantReadWriteLock.WriteLock wl = this.plotModeLock.writeLock();
            wl.lock();
            try {
                long th = System.nanoTime();
                recordPlotWait(th - tw, chunkCoord, "global");
                try {
                    return plotStructuresInternal(structureCache, targetStructure, targetBiomes, world, rand, chunkCoord, spawningStructureAtSpawn);
                } finally {
                    recordPlotHold(System.nanoTime() - th, chunkCoord, "global");
                }
            } finally {
                wl.unlock();
            }
        }
        PLOT_STRIPE_CALLS.incrementAndGet();
        int[] stripes = sortedMacroStripes(chunkCoord.getChunkX(), chunkCoord.getChunkZ(), macroCellRadius);
        long tw = System.nanoTime();
        java.util.concurrent.locks.ReentrantReadWriteLock.ReadLock rl = this.plotModeLock.readLock();
        rl.lock();
        int lockedCount = 0;
        try {
            for (int i = 0; i < stripes.length; i++) {
                java.util.concurrent.locks.ReentrantLock l = this.plotStripes[stripes[i]];
                if (!l.tryLock()) {
                    l.lock();
                }
                lockedCount++;
            }
            long th = System.nanoTime();
            recordPlotWait(th - tw, chunkCoord, "stripe");
            String[] plotDiag = new String[1];
            try {
                return plotStructuresInternal(structureCache, targetStructure, targetBiomes, world, rand, chunkCoord, spawningStructureAtSpawn, plotDiag);
            } finally {
                recordPlotHold(System.nanoTime() - th, chunkCoord, "stripe", plotDiag[0]);
            }
        } finally {
            for (int i = lockedCount - 1; i >= 0; i--) {
                this.plotStripes[stripes[i]].unlock();
            }
            rl.unlock();
        }
    }

    private BO4CustomStructure plotStructuresInternal(CustomStructureCache structureCache, BO4 targetStructure, ArrayList<String> targetBiomes, LocalWorld world, Random rand, ChunkCoordinate chunkCoord, boolean spawningStructureAtSpawn)
    {
        return plotStructuresInternal(structureCache, targetStructure, targetBiomes, world, rand, chunkCoord, spawningStructureAtSpawn, null);
    }

    private BO4CustomStructure plotStructuresInternal(CustomStructureCache structureCache, BO4 targetStructure, ArrayList<String> targetBiomes, LocalWorld world, Random rand, ChunkCoordinate chunkCoord, boolean spawningStructureAtSpawn, String[] plotDiag)
    {
        // Make sure the BO4 at spawn is plotted before anything else (only under exclusive writeLock).
        if (!this.structurePlottedAtSpawn && this.plotModeLock.isWriteLockedByCurrentThread())
        {
            this.structurePlottedAtSpawn = true;
            ChunkCoordinate spawnChunk = world.getSpawnChunk();
            if (!chunkCoord.equals(spawnChunk))
            {
                Random spawnRand = com.pg85.otg.util.helpers.RandomHelper.getRandomForCoords(
                                spawnChunk.getChunkX() * 16 + 8, spawnChunk.getChunkZ() * 16 + 7, world.getSeed());
                plotStructuresInternal(structureCache, targetStructure, targetBiomes, world, spawnRand, spawnChunk, true);
            }
        }
        // Fast path: already-plotted chunk (no state mutation needed unless first record).
        if (!spawningStructureAtSpawn && isBo4ChunkPlotted(world, chunkCoord)) {
            this.addToPlottedChunks(chunkCoord);
            setChunkOccupied(chunkCoord);
            return null;
        }
        if (!isBo4ChunkPlotted(world, chunkCoord))
        {
            LocalBiome biome = world.getBiome(chunkCoord.getBlockX() + 8, chunkCoord.getBlockZ() + 7);
            BiomeConfig biomeConfig = biome.getBiomeConfig();
            
            ArrayList<CustomStructureGen> customStructureGens = new ArrayList<CustomStructureGen>();
        	if(targetStructure == null && !world.chunkHasDefaultStructure(rand, chunkCoord))
        	{
	            // Get Bo4's for this biome
                for (CustomStructureGen res : biomeConfig.getCustomStructures())
                {
                	//TODO: Check for res.error?
                	customStructureGens.add(res);
                }
        	}
            if(targetStructure != null || customStructureGens.size() > 0)
            {
            	Map<StructuredCustomObject, Double> structuredCustomObjects = new HashMap<StructuredCustomObject, Double>();
            	if(targetStructure != null)
            	{
            		if(targetBiomes.size() == 0 || targetBiomes.contains(biome.getName()))
            		{
            			structuredCustomObjects.put(targetStructure, 100.0);
            		}
            	} else {
	        		for(CustomStructureGen structureGen : customStructureGens)
	        		{
	        			int i = 0;
	        			for(StructuredCustomObject structure : structureGen.getObjects(world.getName()))
	        			{
	        				if(structure != null) // Structure was in resource list but file could not be found. TODO: Make this prettier!
	        				{
	        					if(structure instanceof BO4)
	        					{
	        						structuredCustomObjects.put(structure, structureGen.objectChances.get(i));
	        						i += 1;
	        					} else if(OTG.getPluginConfig().spawnLog) {
	        						OTG.log(LogMarker.WARN, "CustomStructure " + structure.getName() + " in biome " + biome.getName() + " has IsOTGPlus:false, ignoring.");
	        					}
	        				}
	        			}
	        		}
            	}

        		if(structuredCustomObjects.size() > 0)
        		{
	            	BO4CustomStructureCoordinate structureCoord = null;
	            	BO4CustomStructure structureStart2 = null;

	            	ArrayList<Object[]> bo4sBySize = new ArrayList<Object[]>();
	            	ArrayList<String> structuresToSpawn1 = new ArrayList<String>();

	            	// Get list of BO3's that should spawn at the spawn point
	            	if(targetStructure == null && spawningStructureAtSpawn)
	            	{
		            	for(Map.Entry<StructuredCustomObject, Double> bo4AndRarity : structuredCustomObjects.entrySet())
		            	{
		            		BO4 bo4 = (BO4)bo4AndRarity.getKey();
		            		if(!bo4.isInvalidConfig && bo4.getConfig().isSpawnPoint)
		            		{
			            		structuresToSpawn1.add(bo4.getName());
			                	try {
			                		BO4Config cfg = bo4.getConfig();
			                		Object[] topLeftAndLowerRightChunkCoordinates;
			                		if (cfg.minimumSizeTop != -1 && cfg.minimumSizeBottom != -1 && cfg.minimumSizeLeft != -1 && cfg.minimumSizeRight != -1) {
			                			topLeftAndLowerRightChunkCoordinates = new Object[] { cfg.minimumSizeTop, cfg.minimumSizeRight, cfg.minimumSizeBottom, cfg.minimumSizeLeft };
			                		} else {
			                			structureCoord = new BO4CustomStructureCoordinate(world, bo4, null, Rotation.NORTH, chunkCoord.getBlockX(), (short)0, chunkCoord.getBlockZ(), 0, false, false, null);
			                			structureStart2 = new BO4CustomStructure(world, structureCoord);
			                			topLeftAndLowerRightChunkCoordinates = structureStart2.getMinimumSize(world);
			                		}
				                	double BO3size = Math.abs((Integer)topLeftAndLowerRightChunkCoordinates[0] - -(Integer)topLeftAndLowerRightChunkCoordinates[2]) * Math.abs((Integer)topLeftAndLowerRightChunkCoordinates[1] - -(Integer)topLeftAndLowerRightChunkCoordinates[3]);
			                		bo4sBySize.add(new Object[]{ bo4, topLeftAndLowerRightChunkCoordinates, BO3size, bo4AndRarity.getValue() });
								}
			                	catch (InvalidConfigException e)
			                	{
									bo4.isInvalidConfig = true;
								}
		            		}
		            	}
	            	}

	            	if(!spawningStructureAtSpawn || bo4sBySize.size() == 0)
	            	{
		            	if(spawningStructureAtSpawn && bo4sBySize.size() == 0)
		            	{
		            		spawningStructureAtSpawn = false;
		            	}
		            	
		            	// Get list of BO4's able to spawn in this chunk
		            	for(Map.Entry<StructuredCustomObject, Double> bo4AndRarity : structuredCustomObjects.entrySet())
		            	{
		            		BO4 bo4 = (BO4)bo4AndRarity.getKey();
		            		if(!bo4.isInvalidConfig && (int)Math.round(bo4AndRarity.getValue()) > 0)
		            		{
		            			// TODO: avoid calling IsBO4AllowedToSpawnAt so much, cache and reuse any nearest group members found

		            			if(isBO4AllowedToSpawnAtByFrequency(chunkCoord, bo4))
		            			{
				            		structuresToSpawn1.add(bo4.getName());
				                	// Get minimum size (size if spawned with branchDepth 0) without allocating a throwaway structure when cached.
				                	try {
				                		BO4Config cfg = bo4.getConfig();
				                		Object[] topLeftAndLowerRightChunkCoordinates;
				                		if (cfg.minimumSizeTop != -1 && cfg.minimumSizeBottom != -1 && cfg.minimumSizeLeft != -1 && cfg.minimumSizeRight != -1) {
				                			topLeftAndLowerRightChunkCoordinates = new Object[] { cfg.minimumSizeTop, cfg.minimumSizeRight, cfg.minimumSizeBottom, cfg.minimumSizeLeft };
				                		} else {
				                			structureCoord = new BO4CustomStructureCoordinate(world, bo4, null, Rotation.NORTH, chunkCoord.getBlockX(), (short)0, chunkCoord.getBlockZ(), 0, false, false, null);
				                			structureStart2 = new BO4CustomStructure(world, structureCoord);
				                			topLeftAndLowerRightChunkCoordinates = structureStart2.getMinimumSize(world);
				                		}
					                	double BO3size = Math.abs((Integer)topLeftAndLowerRightChunkCoordinates[0] - -(Integer)topLeftAndLowerRightChunkCoordinates[2]) * Math.abs((Integer)topLeftAndLowerRightChunkCoordinates[1] - -(Integer)topLeftAndLowerRightChunkCoordinates[3]);
					            		int insertAtIndex = bo4sBySize.size();
					            		int i = 0;
					                	for(Object[] entry : bo4sBySize)
					                	{
					                		if(cfg.timesSpawned.get() < ((BO4)entry[0]).getConfig().timesSpawned.get() || (BO3size > (Double)entry[2] && cfg.timesSpawned.get() == ((BO4)entry[0]).getConfig().timesSpawned.get()))
					                		{
					                			insertAtIndex = i;
					                			break;
					                		}
					                		i += 1;
					                	}
				                		bo4sBySize.add(insertAtIndex, new Object[]{ bo4, topLeftAndLowerRightChunkCoordinates, BO3size, bo4AndRarity.getValue() });
									}
				                	catch (InvalidConfigException e)
				                	{
										bo4.isInvalidConfig = true;
									}
		            			}
		            		}
		            	}
	            	}

	            	if(bo4sBySize.size() > 0)
	            	{
		            	// Go over the list and try to spawn each structure, from largest to smallest.
	            		// We have to spawn large structures first, since small structures would 
	            		// clutter the landscape and make it impossible to find a large open space.
		        		for(Object[] currentStructureSpawning : bo4sBySize)
		        		{
			            	int pass = 0;

		            		int left = 0;
		            		int right = 0;
		            		int top = 0;
		            		int bottom = 0;

		        			int areaLength = 0;
		        			int areaWidth = 0;
		        			
		        			Object[] topLeftAndLowerRightChunkCoordinates = (Object[])currentStructureSpawning[1];
		            		int structureLength = (Integer)topLeftAndLowerRightChunkCoordinates[1] + (Integer)topLeftAndLowerRightChunkCoordinates[3] + 1;
		            		int structureWidth = (Integer)topLeftAndLowerRightChunkCoordinates[0] + (Integer)topLeftAndLowerRightChunkCoordinates[2] + 1;
		                	int structureTop = (Integer)topLeftAndLowerRightChunkCoordinates[0];
		            		int structureRight = (Integer)topLeftAndLowerRightChunkCoordinates[1];
		            		int structureBottom = (Integer)topLeftAndLowerRightChunkCoordinates[2];
		            		int structureLeft = (Integer)topLeftAndLowerRightChunkCoordinates[3];
		            		
		        			while(pass <= 4)
			        		{
			        			pass++;

			            		// Disabled rarity because it was basically meaningless, 
			            		// Rarity 0 is used to allow spawning of branches but not structure start in biomes.
			            		// Any value > 0 means spawn in this biome.
			            		// TODO: Replace rarity with a boolean (but keep it backwards compatible)?
		        		        if ((int)Math.round((Double)currentStructureSpawning[3]) > 0 || (spawningStructureAtSpawn && ((BO4)currentStructureSpawning[0]).getConfig().isSpawnPoint))
		        		        {
				            		left = 0;
				            		right = 0;
				            		top = 0;
				            		bottom = 0;

					            	// Find out how large the available area is

				            		boolean leftEdgeFound = false;
				            		boolean rightEdgeFound = false;
				            		boolean topEdgeFound = false;
				            		boolean bottomEdgeFound = false;

				            		// Pass 1 expands to left and bottom first, right and top second
				            		if(pass == 1)
				            		{
				            			topEdgeFound = true;
				            			rightEdgeFound = true;
				            		}
				            		// Pass 2 expands to right and bottom first, left and top second
				            		if(pass == 2)
				            		{
				            			topEdgeFound = true;
				            			leftEdgeFound = true;
				            		}
				            		// Pass 3 expands to left and top first, right and bottom second
				            		if(pass == 3)
				            		{
				            			bottomEdgeFound = true;
				            			rightEdgeFound = true;
				            		}
				            		// Pass 4 expands to right and top first, left and bottom second
				            		if(pass == 4)
				            		{
				            			bottomEdgeFound = true;
				            			leftEdgeFound = true;
				            		}

			            			ArrayList<String> biomeStructures;
			            			LocalBiome biome3;
			            			BiomeConfig biomeConfig3;
			            			ArrayList<String> structuresToSpawn;
			            			boolean canSpawnHere;

				            		int scanDistance = 0;

									Rotation fixedRotation = ((BO4)currentStructureSpawning[0]).getConfig().fixedRotation;
				            		
				            		if(!spawningStructureAtSpawn)
				            		{
						            	final boolean chunkHasDefaultStruct = world.chunkHasDefaultStructure(rand, chunkCoord);
						            	while(!(leftEdgeFound && rightEdgeFound && topEdgeFound && bottomEdgeFound))
						            	{
						            		scanDistance += 1;

						            		if(!rightEdgeFound)
						            		{
						            			// Find more free chunks until both height and width fit, just in case
						            			// we can't fit length or width in the y direction.
												if(
														(fixedRotation == null && right + left + 1 >= structureWidth && right + left + 1 >= structureLength) ||
																(
																		(fixedRotation == Rotation.NORTH || fixedRotation == Rotation.SOUTH) && right + left + 1 >= structureWidth
																) || (
																(fixedRotation == Rotation.EAST || fixedRotation == Rotation.WEST) && right + left + 1 >= structureLength
														)
												)
							            		{
							            			rightEdgeFound = true; // leftEdgeFound is already true, since left and right will never spawn in the same pass.
							            		}
						            		}
						            		if(!rightEdgeFound)
						            		{
						            			// Check Right
						            			for(int i = -top; i <= bottom; i++)
						            			{
						        	                canSpawnHere = false;
					            					if(!world.isInsidePregeneratedRegion(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + scanDistance, chunkCoord.getChunkZ() + i)))
			            							{
					            						if(targetStructure != null)
					            						{
					            							if(!chunkHasDefaultStruct)
					            							{
					            								if(targetBiomes.size() == 0)
					            								{
					            									canSpawnHere = true;
					            								} else {
					            									biome3 = world.getBiome((chunkCoord.getChunkX() + scanDistance) * 16 + 8, (chunkCoord.getChunkZ() + i) * 16 + 7);
					            									if(targetBiomes.contains(biome3.getName()))
					            									{
					            										canSpawnHere = true;
					            									}
					            								}
					            							}
					            						} else {
								        	                // When we get biomestructures here, size() == 0 means the chunk has been handled, null means it hasnt yet been cached at all
					            							biomeStructures = this.structureNamesPerChunk.get(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + scanDistance), (chunkCoord.getChunkZ() + i)));								        	                
								            				if(biomeStructures == null)
								        	            	{
							            						if(!chunkHasDefaultStruct)
							            						{
									            					biome3 = world.getBiome((chunkCoord.getChunkX() + scanDistance) * 16 + 8, (chunkCoord.getChunkZ() + i) * 16 + 7);
									            					// Get cached data if available
									            					if(!biome3.getName().equals(biome.getName()))
										            				{
											        	                biomeStructures = getOrBuildBiomeStructureNames(biome3);
										            				} else {
										        	            		canSpawnHere = true;
										        	            		biomeStructures = structuresToSpawn1;
										        	            	}
							            						} else {
							            							biomeStructures = new ArrayList<String>(); // Don't spawn anything here, there is a default structure.
							            						}
							            						this.structureNamesPerChunk.put(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + scanDistance), (chunkCoord.getChunkZ() + i)),biomeStructures);
								        	            	}
								            				if(biomeStructures != null)
								            				{
									        	                for(String structureToSpawn : biomeStructures)
									        	                {
									        	                	if(structureToSpawn.equals(((BO4)currentStructureSpawning[0]).getName()))
									        	                	{
									        	                		canSpawnHere = true;
									        	                		break;
									        	                	}
									        	                }
								            				}
						            					}
						        	            	} else {
						        	            		this.structureNamesPerChunk.remove(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + scanDistance), (chunkCoord.getChunkZ() + i)));
						        	            	}
						        	                if(!canSpawnHere)
						            				{
						        	                	rightEdgeFound = true;
						            				}
						            			}
						            			if(!rightEdgeFound)
						            			{
						            				right += 1;
						            			}
						            		}

						            		if(!leftEdgeFound)
						            		{
						            			// Find more free chunks until both height and width fit, just in case
						            			// we can't fit length or width in the y direction.
												if(
														(fixedRotation == null && right + left + 1 >= structureWidth && right + left + 1 >= structureLength) ||
																(
																		(fixedRotation == Rotation.NORTH || fixedRotation == Rotation.SOUTH) && right + left + 1 >= structureWidth
																) || (
																(fixedRotation == Rotation.EAST || fixedRotation == Rotation.WEST) && right + left + 1 >= structureLength
														)
												)
												{
							            			leftEdgeFound = true; // rightEdgeFound is already true, since left and right will never spawn in the same pass.
							            		}
						            		}
						            		if(!leftEdgeFound)
						            		{
							            		// Check Left
						            			for(int i = -top; i <= bottom; i++)
						            			{
						        	                canSpawnHere = false;
					            					if(!world.isInsidePregeneratedRegion(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() - scanDistance, chunkCoord.getChunkZ() + i)))
					            					{
					            						if(targetStructure != null)
					            						{
					            							if(!chunkHasDefaultStruct)
					            							{
					            								if(targetBiomes.size() == 0)
					            								{
					            									canSpawnHere = true;
					            								} else {
					            									biome3 = world.getBiome((chunkCoord.getChunkX() - scanDistance) * 16 + 8, (chunkCoord.getChunkZ() + i) * 16 + 7);
					            									if(targetBiomes.contains(biome3.getName()))
					            									{
					            										canSpawnHere = true;
					            									}
					            								}
					            							}
					            						} else {
								        	                // When we get biomestructures here, size() == 0 means the chunk has been handled, null means it hasnt yet been cached at all
								        	                biomeStructures = this.structureNamesPerChunk.get(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() - scanDistance), (chunkCoord.getChunkZ() + i)));
							            					if(biomeStructures == null)
								        	            	{
								            					if(!chunkHasDefaultStruct)
								            					{
									            					biome3 = world.getBiome((chunkCoord.getChunkX() - scanDistance) * 16 + 8, (chunkCoord.getChunkZ() + i) * 16 + 7);
									            					if(!biome3.getName().equals(biome.getName()))
										            				{
											        	                biomeStructures = getOrBuildBiomeStructureNames(biome3);
										            				} else {
										        	            		canSpawnHere = true;
										        	            		biomeStructures = structuresToSpawn1;
										        	            	}
								            					} else {
								            						biomeStructures = new ArrayList<String>();
								            					}
								            					this.structureNamesPerChunk.put(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() - scanDistance), (chunkCoord.getChunkZ() + i)),biomeStructures);
							            					}
							            					if(biomeStructures != null)
							            					{
									        	                for(String structureToSpawn : biomeStructures)
									        	                {
									        	                	if(structureToSpawn.equals(((BO4)currentStructureSpawning[0]).getName()))
									        	                	{
									        	                		canSpawnHere = true;
									        	                		break;
									        	                	}
									        	                }
							            					}
					            						}
						        	            	} else {
						        	            		this.structureNamesPerChunk.remove(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() - scanDistance), (chunkCoord.getChunkZ() + i)));
						        	            	}
						        	                if(!canSpawnHere)
						            				{
						        	                	leftEdgeFound = true;
						            				}
						            			}
						            			if(!leftEdgeFound)
						            			{
						            				left += 1;
						            			}
						            		}

						            		if(!bottomEdgeFound)
						            		{
						            			// Find more free chunks until both height and width fit, just in case
												// we can't fit length or width in the x direction.
												if(
														(fixedRotation == null && bottom + top + 1 >= structureWidth && bottom + top + 1 >= structureLength) ||
																(
																		(fixedRotation == Rotation.NORTH || fixedRotation == Rotation.SOUTH) && bottom + top + 1 >= structureLength
																) || (
																(fixedRotation == Rotation.EAST || fixedRotation == Rotation.WEST) && bottom + top + 1 >= structureWidth
														)
												)
							            		{
							            			bottomEdgeFound = true; // topEdgeFound is already true, since left and right will never spawn in the same pass.
							            		}
						            		}
						            		if(!bottomEdgeFound)
						            		{
							            		// Check Bottom
						            			for(int i = -left; i <= right; i++)
						            			{
						        	                canSpawnHere = false;
					            					if(!world.isInsidePregeneratedRegion(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + i, chunkCoord.getChunkZ() + scanDistance)))
					            					{
					            						if(targetStructure != null)
					            						{
					            							if(!chunkHasDefaultStruct)
					            							{
					            								if(targetBiomes.size() == 0)
					            								{
					            									canSpawnHere = true;
					            								} else {
					            									biome3 = world.getBiome((chunkCoord.getChunkX() + i) * 16 + 8, (chunkCoord.getChunkZ() + scanDistance) * 16 + 7);
					            									if(targetBiomes.contains(biome3.getName()))
					            									{
					            										canSpawnHere = true;
					            									}
					            								}
					            							}
					            						} else {
								        	                // When we get biomestructures here, size() == 0 means the chunk has been handled, null means it hasnt yet been cached at all
								        	                biomeStructures = this.structureNamesPerChunk.get(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + i), (chunkCoord.getChunkZ() + scanDistance)));
							            					if(biomeStructures == null)
								        	            	{
								            					if(!chunkHasDefaultStruct)
								            					{
									            					biome3 = world.getBiome((chunkCoord.getChunkX() + i) * 16 + 8, (chunkCoord.getChunkZ() + scanDistance) * 16 + 7);
									            					if(!biome3.getName().equals(biome.getName()))
										            				{
											        	                biomeStructures = getOrBuildBiomeStructureNames(biome3);
										            				} else {
										        	            		canSpawnHere = true;
										        	            		biomeStructures = structuresToSpawn1;
										        	            	}
								            					} else {
								            						biomeStructures = new ArrayList<String>();
								            					}
								            					this.structureNamesPerChunk.put(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + i), (chunkCoord.getChunkZ() + scanDistance)),biomeStructures);
							            					}
							            					if(biomeStructures != null)
							            					{
									        	                for(String structureToSpawn : biomeStructures)
									        	                {
									        	                	if(structureToSpawn.equals(((BO4)currentStructureSpawning[0]).getName()))
									        	                	{
									        	                		canSpawnHere = true;
									        	                		break;
									        	                	}
									        	                }
							            					}
					            						}
						        	            	} else {
						        	            		this.structureNamesPerChunk.remove(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + i), (chunkCoord.getChunkZ() + scanDistance)));
						        	            	}
						        	                if(!canSpawnHere)
						            				{
						        	                	bottomEdgeFound = true;
						            				}
						            			}
						            			if(!bottomEdgeFound)
						            			{
						            				bottom += 1;
						            			}
						            		}

						            		if(!topEdgeFound)
						            		{
						            			// Find more free chunks until both height and width fit, just in case
						            			// we can't fit length or width in the x direction.
												if(
														(fixedRotation == null && bottom + top + 1 >= structureWidth && bottom + top + 1 >= structureLength) ||
																(
																		(fixedRotation == Rotation.NORTH || fixedRotation == Rotation.SOUTH) && bottom + top + 1 >= structureLength
																) || (
																(fixedRotation == Rotation.EAST || fixedRotation == Rotation.WEST) && bottom + top + 1 >= structureWidth
														)
												)
							            		{
							            			topEdgeFound = true; // bottomEdgeFound is already true, since left and right will never spawn in the same pass.
							            		}
						            		}
						            		if(!topEdgeFound)
						            		{
							            		// Check Top
						            			for(int i = -left; i <= right; i++)
						            			{
						        	                canSpawnHere = false;
					            					if(!world.isInsidePregeneratedRegion(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + i, chunkCoord.getChunkZ() - scanDistance)))
					            					{
					            						if(targetStructure != null)
					            						{
					            							if(!chunkHasDefaultStruct)
					            							{
					            								if(targetBiomes.size() == 0)
					            								{
					            									canSpawnHere = true;
					            								} else {
					            									biome3 = world.getBiome((chunkCoord.getChunkX() + i) * 16 + 8, (chunkCoord.getChunkZ() - scanDistance) * 16 + 7);
					            									if(targetBiomes.contains(biome3.getName()))
					            									{
					            										canSpawnHere = true;
					            									}
					            								}
					            							}
					            						} else {
								        	                // When we get biomestructures here, size() == 0 means the chunk has been handled, null means it hasnt yet been cached at all
								        	                biomeStructures = this.structureNamesPerChunk.get(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + i), (chunkCoord.getChunkZ() - scanDistance)));
							            					if(biomeStructures == null)
								        	            	{
								            					if(!chunkHasDefaultStruct)
								            					{
									            					biome3 = world.getBiome((chunkCoord.getChunkX() + i) * 16 + 8, (chunkCoord.getChunkZ() - scanDistance) * 16 + 7);
									            					if(!biome3.getName().equals(biome.getName()))
										            				{
											        	                biomeStructures = getOrBuildBiomeStructureNames(biome3);
										            				} else {
										        	            		canSpawnHere = true;
										        	            		biomeStructures = structuresToSpawn1;
										        	            	}
								            					} else {
								            						biomeStructures = new ArrayList<String>();
								            					}
								            					this.structureNamesPerChunk.put(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + i), (chunkCoord.getChunkZ() - scanDistance)),biomeStructures);
							            					}
							            					if(biomeStructures != null)
							            					{
									        	                for(String structureToSpawn : biomeStructures)
									        	                {
									        	                	if(structureToSpawn.equals(((BO4)currentStructureSpawning[0]).getName()))
									        	                	{
									        	                		canSpawnHere = true;
									        	                		break;
									        	                	}
									        	                }
							            					}
					            						}
						        	            	} else {
						        	            		this.structureNamesPerChunk.remove(ChunkCoordinate.fromChunkCoords((chunkCoord.getChunkX() + i), (chunkCoord.getChunkZ() - scanDistance)));
						        	            	}
						        	                if(!canSpawnHere)
						            				{
						        	                	topEdgeFound = true;
						            				}
						            			}
						            			if(!topEdgeFound)
						            			{
						            				top += 1;
						            			}
						            		}
						            	}
				            		} else {
				            			// When spawning structure at spawn, spawn the structure centered around the spawn point, all chunks should be available.
				            			// TODO: Put the start BO4 at the spawn point. 
				            			left = (int) Math.ceil(((Integer)topLeftAndLowerRightChunkCoordinates[3] + (Integer)topLeftAndLowerRightChunkCoordinates[1]) / 2d);
				            			right = (int) Math.floor(((Integer)topLeftAndLowerRightChunkCoordinates[3] + (Integer)topLeftAndLowerRightChunkCoordinates[1]) / 2d);
				            			top = (int) Math.ceil(((Integer)topLeftAndLowerRightChunkCoordinates[0] + (Integer)topLeftAndLowerRightChunkCoordinates[2]) / 2d);
				            			bottom = (int) Math.floor(((Integer)topLeftAndLowerRightChunkCoordinates[0] + (Integer)topLeftAndLowerRightChunkCoordinates[2]) / 2d);
				            		}

				        			areaLength = left + right + 1;
				        			areaWidth = top + bottom + 1;

					            	// See if the structure will fit
					            	if(
											((fixedRotation == null || fixedRotation == Rotation.NORTH || fixedRotation == Rotation.SOUTH) && structureLength <= areaLength && structureWidth <= areaWidth) ||
													((fixedRotation == null || fixedRotation == Rotation.EAST || fixedRotation == Rotation.WEST) && structureLength <= areaWidth && structureWidth <= areaLength)
				        			)
					            	{
					            		// Determine the coordinates of the start BO4 and spawn the structure.
					            		// Make sure the current chunk is inside the structure's bounding box
					            		// and take into account rotation. Center the structure in the available 
					            		// area as much as possible, this should give structures with randomised 
					            		// branches room to expand in all directions. Hopefully this won't cause 
					            		// large structures to spawn less frequently because of space (placing one 
					            		// structure in the middle of an area vs spawning two structures side by side). 
					            		// This won't guarantee that the structure will spawn a branch in this chunk,
					            		// so we may have to try to spawn more structures afterwards.
					            		
					            		// Get rotated width/length and start chunk.

										Rotation rotation = fixedRotation;
										if(rotation == null)
					            		{
											boolean canSpawnUnrotated = false;
											boolean canSpawnRotated = false;
											if(structureLength <= areaLength && structureWidth <= areaWidth)
											{
												canSpawnUnrotated = true;
											}
											if(structureLength <= areaWidth && structureWidth <= areaLength)
											{
												canSpawnRotated = true;
											}

											rotation = rand.nextBoolean() ? Rotation.NORTH : Rotation.SOUTH;
											if(canSpawnUnrotated && canSpawnRotated)
											{
												rotation = Rotation.getRandomRotation(rand);
											}
											else if(canSpawnRotated)
											{
												rotation = rand.nextBoolean() ? Rotation.EAST : Rotation.WEST;
											}
										}
					            		
					            		int structureLengthRotated = 0;
					            		int structureWidthRotated = 0;						            		
					            		if(rotation == Rotation.NORTH || rotation == Rotation.SOUTH)
					            		{
					            			structureLengthRotated = structureLength;
					            			structureWidthRotated = structureWidth;
					            		} else {
					            			structureLengthRotated = structureWidth;
					            			structureWidthRotated = structureLength;
					            		}
					            		
					            		// Fit the bounding box of the structure in the center of the available area (as much as possible),
					            		// making sure that the current chunk is inside the structure

					            		int structureBBInsideAreaX = (int)Math.floor(chunkCoord.getChunkX() - left + ((left + right + 1) / 2d) - (structureLengthRotated / 2d));
					            		if(structureBBInsideAreaX > chunkCoord.getChunkX())
					            		{
					            			structureBBInsideAreaX = chunkCoord.getChunkX();
					            		}
					            		else if(structureBBInsideAreaX + structureLengthRotated < chunkCoord.getChunkX())
					            		{
					            			structureBBInsideAreaX = chunkCoord.getChunkX() - structureLengthRotated + 1;
					            		}
					            		
					            		int structureBBInsideAreaZ = (int)Math.floor(chunkCoord.getChunkZ() - top + ((top + bottom + 1) / 2d) - (structureWidthRotated / 2d));
					            		if(structureBBInsideAreaZ > chunkCoord.getChunkZ())
					            		{
					            			structureBBInsideAreaZ = chunkCoord.getChunkZ();
					            		}
					            		else if(structureBBInsideAreaZ + structureWidthRotated < chunkCoord.getChunkZ())
					            		{
					            			structureBBInsideAreaZ = chunkCoord.getChunkZ() - structureWidthRotated + 1;
					            		}

					            		// Find the world coords of the structure start inside the rotated bounding box.						            		
					            		int spawnCoordX = structureBBInsideAreaX + (rotation == Rotation.NORTH ? structureLeft : rotation == Rotation.EAST ? structureBottom : rotation == Rotation.SOUTH ? structureRight : structureTop);
					            		int spawnCoordZ = structureBBInsideAreaZ + (rotation == Rotation.NORTH ? structureTop : rotation == Rotation.EAST ? structureLeft : rotation == Rotation.SOUTH ? structureBottom : structureRight);
					                	ChunkCoordinate spawnChunk = ChunkCoordinate.fromChunkCoords(spawnCoordX, spawnCoordZ);
					                							                	
				                		if(isBO4AllowedToSpawnAtByFrequency(spawnChunk, (BO4)currentStructureSpawning[0]))
				                		{
						                	long tBranchStart = plotDiag != null ? System.nanoTime() : 0L;
						                	structureCoord = new BO4CustomStructureCoordinate(world, ((BO4)currentStructureSpawning[0]), null, rotation, spawnCoordX * 16, (short)0, spawnCoordZ * 16, 0, false, false, null);
						                	structureStart2 = new BO4CustomStructure(world, structureCoord, spawningStructureAtSpawn, targetBiomes, chunkCoord);
						                	if (plotDiag != null) {
						                		long branchMs = (System.nanoTime() - tBranchStart) / 1_000_000L;
						                		if (branchMs >= 100L) {
						                			plotDiag[0] = "bo4=" + ((BO4)currentStructureSpawning[0]).getName() + " branchMs=" + branchMs;
						                		}
						                	}

				            	        	if(structureStart2.IsSpawned)
						                	{
				            	        		structureCache.addBo4ToStructureCache(spawnChunk, structureStart2);

						                		((BO4)structureCoord.getObject()).getConfig().timesSpawned.incrementAndGet();
						                		if(OTG.getPluginConfig().spawnLog)
						                		{
						                			OTG.log(LogMarker.INFO, "Plotted structure " + structureCoord.getObject().getName() + " at chunk " + spawnCoordX + " " + spawnCoordZ + " ("+ (spawnCoordX * 16) + " 100 " + (spawnCoordZ * 16) + ")");// + " biome " + biome3.getName());
						                		}

						                		if(((BO4)currentStructureSpawning[0]).getConfig().frequency > 0 || ((BO4)currentStructureSpawning[0]).getConfig().bo4Groups.size() > 0)
						                		{
						                			String bO3Name = ((BO4)currentStructureSpawning[0]).getName();
						                			ChunkCoordinate bo4SpawnCoord = ChunkCoordinate.fromChunkCoords(spawnCoordX, spawnCoordZ);

						                			List<ChunkCoordinate> chunkCoords = this.spawnedStructuresByName.computeIfAbsent(bO3Name, k -> java.util.Collections.synchronizedList(new ArrayList<ChunkCoordinate>()));
						                			chunkCoords.add(bo4SpawnCoord);
						                			if (((BO4)currentStructureSpawning[0]).getConfig().frequency > 0) {
						                				this.nameIndex.add(bO3Name, bo4SpawnCoord, ((BO4)currentStructureSpawning[0]).getConfig().frequency);
						                			}

						                			if(((BO4)currentStructureSpawning[0]).getConfig().bo4Groups.size() > 0)
						                			{
									            		int structureCenterX = structureBBInsideAreaX + (int)Math.floor(((rotation == Rotation.NORTH || rotation == Rotation.SOUTH ? structureLeft + structureRight + 1 : structureBottom + structureTop + 1) / 2d));
									            		int structureCenterZ = structureBBInsideAreaZ + (int)Math.floor(((rotation == Rotation.NORTH || rotation == Rotation.SOUTH ? structureTop + structureBottom + 1 : structureLeft + structureRight + 1) / 2d));
									                	ChunkCoordinate bo4CenterSpawnCoord = ChunkCoordinate.fromChunkCoords(structureCenterX, structureCenterZ);
						                				
						                				for(Entry<String, Integer> entry : ((BO4)currentStructureSpawning[0]).getConfig().bo4Groups.entrySet())
						                				{
					                						String bo4GroupName = entry.getKey();
					                						int bo4GroupFrequency = entry.getValue().intValue();
					                						if(bo4GroupFrequency > 0)
					                						{
					                							Map<ChunkCoordinate, Integer> spawnedStructures = this.spawnedStructuresByGroup.computeIfAbsent(bo4GroupName, k -> new ConcurrentHashMap<ChunkCoordinate, Integer>());
					                							spawnedStructures.merge(bo4CenterSpawnCoord, entry.getValue(), Math::max);
					                							this.groupIndex.add(bo4GroupName, bo4CenterSpawnCoord, bo4GroupFrequency);
					                						}
						                				}
						                			}
						                		}

						                		// Even though we made sure the structure's bounding box contained the current chunk,
						                		// the structure may not have spawned a branch on the current chunk. If so, try to 
						                		// spawn more structures.
						                		// If we're plotting a target structure via /otg spawn, then the chunk isn't being populated
						                		// so it's okay if the structure didn't get plotted on this chunk.
						                		if(structureCacheContainsKey(chunkCoord) || targetStructure != null)
						                		{
						                			
						                			return structureStart2;
						                		}
					                			break;
					                		}
				                		}
				                		// We've found an area big enough and tried to spawn the structure, so stop 
				                		// scanning regardless of whether the structure actually spawned.
				                		break;
					            	}
		        		        }
			        		}
		        		}
	            	}
	            }
            }
    	}
        
        // Set the chunk to plotted so we know not to override it.
        this.addToPlottedChunks(chunkCoord);
        // Let plotter know the chunk is taken (fast cache, optimisation)
        setChunkOccupied(chunkCoord);
        
    	return null;
    }

    private boolean isBO4AllowedToSpawnAtByFrequency(ChunkCoordinate chunkCoord, BO4 BO3ToSpawn)
    {
        int cx = chunkCoord.getChunkX();
        int cz = chunkCoord.getChunkZ();
        // O(1) spatial hash check for same-name BO4 frequency.
        int radius = BO3ToSpawn.getConfig().frequency;
        if (radius > 0 && this.nameIndex.hasWithin(BO3ToSpawn.getName(), cx, cz, radius, false)) {
            return false;
        }
        // O(1) spatial hash check for shared BO3Group frequency.
        if (BO3ToSpawn.getConfig().bo4Groups.size() > 0) {
            for (Entry<String, Integer> entry : BO3ToSpawn.getConfig().bo4Groups.entrySet()) {
                int gRadius = entry.getValue().intValue();
                if (this.groupIndex.hasWithin(entry.getKey(), cx, cz, gRadius, true)) {
                    return false;
                }
            }
        }
        return true;
    }
    
    // Persistence

	public void savePlottedChunks(LocalWorld world)
	{
		CustomStructureFileManager.savePlottedChunksData(world, this.plottedChunks);
	}

	public void loadPlottedChunks(LocalWorld world)
	{
		CustomStructureFileManager.loadPlottedChunksData(world, this.plottedChunks);
	}
	
	public void saveSpawnedStructures(LocalWorld world)
	{
		CustomStructureFileManager.saveChunksMapFile(world, this.spawnedStructuresByName, this.spawnedStructuresByGroup);
	}
	
	public void loadSpawnedStructures(LocalWorld world)
	{		
		CustomStructureFileManager.loadChunksMapFile(world, this.spawnedStructuresByName, this.spawnedStructuresByGroup);
		this.nameIndex.clear();
		this.groupIndex.clear();
		for (Entry<String, List<ChunkCoordinate>> e : this.spawnedStructuresByName.entrySet()) {
			String name = e.getKey();
			List<ChunkCoordinate> coords = e.getValue();
			if (name == null || coords == null) continue;
			for (ChunkCoordinate c : coords) {
				if (c != null) this.nameIndex.add(name, c, 0);
			}
		}
		for (Entry<String, Map<ChunkCoordinate, Integer>> e : this.spawnedStructuresByGroup.entrySet()) {
			String group = e.getKey();
			Map<ChunkCoordinate, Integer> map = e.getValue();
			if (group == null || map == null) continue;
			for (Entry<ChunkCoordinate, Integer> ce : map.entrySet()) {
				if (ce.getKey() != null && ce.getValue() != null) {
					this.groupIndex.add(group, ce.getKey(), ce.getValue().intValue());
				}
			}
		}
	}
	
    public void saveStructureCache(LocalWorld world)
    {
	    if(world.isBo4Enabled())
	    {
	    	savePlottedChunks(world);
	    	saveSpawnedStructures(world);
	    }
    }

	public void loadStructureCache(LocalWorld world, Map<CustomStructure, List<ChunkCoordinate>> loadedStructures)
	{
        this.bo4StructureCache.clear();
        this.flatStructures.clear();
        
		if(world.isBo4Enabled())
		{
			if(loadedStructures != null)
			{
				for(Entry<CustomStructure, List<ChunkCoordinate>> loadedStructure : loadedStructures.entrySet())
				{
					if(loadedStructure == null)
					{
						throw new RuntimeException("This shouldn't happen, please ask for help on the OTG Discord and/or file an issue on the OTG github.");
					}
				
					// loadedStructures contains chunkcoords for every chunk ever plotted.
					// We only need chunks plotted but not yet populated that contain structure parts.
					// objectsToSpawn and smoothingAreasToSpawn contain all unspawned branches and 
					// smoothing areas. Any chunks that have had their bo4's spawned while populating a neighbouring 
					// chunk, but have not yet been fully populated themselves are kept in populatedChunks, along with all
					// fully populated chunks (they are considered fully populated for the purposes of bo4 plotting).
					for(ChunkCoordinate chunkCoord : ((BO4CustomStructure)loadedStructure.getKey()).objectsToSpawn.keySet())
					{
						this.addToStructureCache(chunkCoord, (BO4CustomStructure)loadedStructure.getKey()); // This structure has blocks that need to be spawned
					}
					for(ChunkCoordinate chunkCoord : ((BO4CustomStructure)loadedStructure.getKey()).smoothingAreaManager.getSmoothingAreaChunkCoords())
					{
						this.addToStructureCache(chunkCoord, (BO4CustomStructure)loadedStructure.getKey()); // This structure has smoothing area blocks that need to be spawned
					}
				}
			}

			loadPlottedChunks(world);			
			loadSpawnedStructures(world);

			for(ChunkCoordinate chunkCoord : this.flatStructures.keySet())
			{
				// This is an optimisation so that PlotStructures knows not to plot anything in this chunk
				setChunkOccupied(chunkCoord);
			}

			// If any structure plotting/spawning has occurred, we can assume the spawn chunks have been handled.
			// TODO: What about plotted null chunks?
			if(
				(loadedStructures != null && loadedStructures.size() > 0) || 
				getStructureCount() > 0
			)
			{
				this.structurePlottedAtSpawn = true;
			}
		}
		OTG.log(LogMarker.DEBUG, "Loading done");
	}    
}
