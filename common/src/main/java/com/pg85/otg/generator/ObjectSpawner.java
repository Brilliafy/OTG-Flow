package com.pg85.otg.generator;

import com.pg85.otg.OTG;
import com.pg85.otg.common.LocalBiome;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.configuration.ConfigFunction;
import com.pg85.otg.configuration.ErroredFunction;
import com.pg85.otg.configuration.biome.BiomeConfig;
import com.pg85.otg.configuration.world.WorldConfig;
import com.pg85.otg.customobjects.CustomObject;
import com.pg85.otg.customobjects.bo3.BO3;
import com.pg85.otg.customobjects.bo3.BO3Settings.SpawnHeightEnum;
import com.pg85.otg.generator.resource.AboveWaterGen;
import com.pg85.otg.generator.resource.BoulderGen;
import com.pg85.otg.generator.resource.CactusGen;
import com.pg85.otg.generator.resource.CustomObjectGen;
import com.pg85.otg.generator.resource.CustomStructureGen;
import com.pg85.otg.generator.resource.DungeonGen;
import com.pg85.otg.generator.resource.FossilGen;
import com.pg85.otg.generator.resource.GrassGen;
import com.pg85.otg.generator.resource.IceSpikeGen;
import com.pg85.otg.generator.resource.LiquidGen;
import com.pg85.otg.generator.resource.OreGen;
import com.pg85.otg.generator.resource.PlantGen;
import com.pg85.otg.generator.resource.ReedGen;
import com.pg85.otg.generator.resource.Resource;
import com.pg85.otg.generator.resource.SmallLakeGen;
import com.pg85.otg.generator.resource.SurfacePatchGen;
import com.pg85.otg.generator.resource.TreeGen;
import com.pg85.otg.generator.resource.UnderWaterOreGen;
import com.pg85.otg.generator.resource.UnderWaterPlantGen;
import com.pg85.otg.generator.resource.UndergroundLakeGen;
import com.pg85.otg.generator.resource.VeinGen;
import com.pg85.otg.generator.resource.VinesGen;
import com.pg85.otg.generator.resource.WellGen;
import com.pg85.otg.generator.surface.FrozenSurfaceHelper;
import com.pg85.otg.logging.LogMarker;
import com.pg85.otg.network.ConfigProvider;
import com.pg85.otg.util.ChunkCoordinate;
import com.pg85.otg.util.bo3.Rotation;
import com.pg85.otg.util.helpers.RandomHelper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;


public class ObjectSpawner
{
	// Populate runs concurrently; a tiny monitor only guards the active counter increment
	// and save gate (no worker-worker serialization, no spin/park polling).
	private final Object saveMonitor = new Object();
	private int activePopulations = 0;
	// Stock public fields kept for third-party OTG mixins/ASM (FermiumMixins shadows
	// `processing`, `world`, `saveRequired`; other mods may inspect the lock flags).
	public Object lockingObject = new Object();
	public boolean populating = false;
	public boolean processing = false;
	public boolean saving = false;
	private final ThreadLocal<Boolean> wfProcessing = ThreadLocal.withInitial(() -> Boolean.FALSE);
	public volatile boolean saveRequired;
	
    private final LocalWorld world;
    private final Random rand;
    private final WorldConfig worldConfig;
    
    public ObjectSpawner(ConfigProvider configProvider, LocalWorld localWorld)
    {
        this.worldConfig = configProvider.getWorldConfig();
        this.rand = new Random();
        this.world = localWorld;
    }

    private final java.util.concurrent.atomic.AtomicInteger wfActivePopulations =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private final java.util.concurrent.atomic.AtomicBoolean wfSaving =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private boolean beginPopulate()
    {
        // Lock-free fast path: zero monitor acquisition on 99.99% of chunk populates.
        if (!this.wfSaving.get())
        {
            this.wfActivePopulations.incrementAndGet();
            if (!this.wfSaving.get())
            {
                return true;
            }
            if (this.wfActivePopulations.decrementAndGet() == 0)
            {
                synchronized (this.saveMonitor)
                {
                    this.saveMonitor.notifyAll();
                }
            }
        }
        synchronized (this.saveMonitor)
        {
            while (this.saving)
            {
                try
                {
                    this.saveMonitor.wait();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            this.wfActivePopulations.incrementAndGet();
            return true;
        }
    }

    private void endPopulate()
    {
        if (this.wfActivePopulations.decrementAndGet() == 0 && this.wfSaving.get())
        {
            synchronized (this.saveMonitor)
            {
                this.saveMonitor.notifyAll();
            }
        }
    }

    /** Sets the save gate, drains active populates, then returns true; timeout returns false. */
    public boolean beginSave(long timeoutMs)
    {
        long deadline = System.currentTimeMillis() + Math.max(1L, timeoutMs);
        synchronized (this.saveMonitor)
        {
            while (this.saving)
            {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0L) return false;
                try
                {
                    this.saveMonitor.wait(remain);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            this.saving = true;
            this.wfSaving.set(true);
            while (this.wfActivePopulations.get() > 0 || this.activePopulations > 0)
            {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0L)
                {
                    this.saving = false;
                    this.wfSaving.set(false);
                    this.saveMonitor.notifyAll();
                    return false;
                }
                try
                {
                    this.saveMonitor.wait(remain);
                }
                catch (InterruptedException e)
                {
                    this.saving = false;
                    this.wfSaving.set(false);
                    this.saveMonitor.notifyAll();
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    public void endSave()
    {
        synchronized (this.saveMonitor)
        {
            this.saving = false;
            this.wfSaving.set(false);
            this.saveMonitor.notifyAll();
        }
    }

    public void populate(ChunkCoordinate chunkCoord)
    {
        if (!beginPopulate())
        {
            return;
        }
        try
        {
            this.saveRequired = true;
            boolean recursive = Boolean.TRUE.equals(this.wfProcessing.get());
            this.wfProcessing.set(Boolean.TRUE);
            boolean prevProcessing = this.processing;
            this.processing = true;
            try
            {
                if (!recursive)
                {
                    // Cache all biomes in the area being populated (2x2 chunks)
                    this.world.cacheBiomesForPopulation(chunkCoord);
                }
                else
                {
                    this.world.invalidatePopulationBiomeCache();
                    if (OTG.getPluginConfig().developerMode)
                    {
                        OTG.log(LogMarker.INFO, "Cascading chunk generation detected.");
                        OTG.log(LogMarker.INFO, Arrays.toString(Thread.currentThread().getStackTrace()));
                    }
                }
                doPopulate(chunkCoord);
            }
            finally
            {
                this.processing = prevProcessing;
                this.wfProcessing.set(Boolean.FALSE);
            }
        }
        finally
        {
            endPopulate();
        }

		// Resource spawning may have changed terrain dramatically, update 
		// the spawnpoint so players don't spawn mid-air or underground
		if(chunkCoord.equals(this.world.getSpawnChunk()))
		{
			this.world.updateSpawnPointY();
		}
    }

    private void doPopulate(ChunkCoordinate chunkCoord)
    {
        // Get the corner block coords
        int x = chunkCoord.getChunkX() * 16;
        int z = chunkCoord.getChunkZ() * 16;
     
        LocalBiome biome = this.world.getBiomeForPopulation(x + 8, z + 8, chunkCoord);
        
        // Null check
        if (biome == null)
        {
            OTG.log(LogMarker.WARN, "Unknown biome at {},{}  (chunk {}). Could not populate chunk.", x + 8, z + 8, chunkCoord);
            return;
        }

        BiomeConfig biomeConfig = biome.getBiomeConfig();
        
        // Use BO4 logic for BO4 worlds
		if(this.world.isBo4Enabled())
		{
			// DETERMINISTIC_PARALLEL: coordinate-seeded per-chunk plotting (no carry-over RNG).
			this.rand.setSeed(chunkSeed(chunkCoord));
			plotBo4Deterministic(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + 1, chunkCoord.getChunkZ()));
			plotBo4Deterministic(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX(), chunkCoord.getChunkZ() + 1));
			plotBo4Deterministic(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + 1, chunkCoord.getChunkZ() + 1));
			plotBo4Deterministic(chunkCoord);

	        ChunkCoordinate spawnChunk = this.world.getSpawnChunk();

	        boolean hasVillage = false;

	        // If a BO3AtSpawn has been defined, spawn it.
	        if(spawnChunk.equals(chunkCoord) && this.world.getConfigs().getWorldConfig().bo3AtSpawn != null && this.world.getConfigs().getWorldConfig().bo3AtSpawn.trim().length() > 0)
	        {
	        	CustomObject customObject = OTG.getCustomObjectManager().getGlobalObjects().getObjectByName(this.world.getConfigs().getWorldConfig().bo3AtSpawn, this.world.getConfigs().getWorldConfig().getName());
	        	if(customObject != null)
	        	{
	        		if(customObject instanceof BO3)
	        		{
	        			int y = 1;

	        			if(((BO3)customObject).getSettings().spawnHeight == SpawnHeightEnum.highestBlock)
	        			{
	        				 y = this.world.getHighestBlockAboveYAt(spawnChunk.getBlockXCenter(), spawnChunk.getBlockZCenter(), chunkCoord) - 1;
	        			}
	        			else if(((BO3)customObject).getSettings().spawnHeight == SpawnHeightEnum.highestSolidBlock)
	        			{
	        				y = this.world.getBlockAboveSolidHeight(spawnChunk.getBlockXCenter(), spawnChunk.getBlockZCenter(), chunkCoord) - 1;
	        			}
	        			else if(((BO3)customObject).getSettings().spawnHeight == SpawnHeightEnum.randomY)
	        			{
							if (this.worldConfig.spawnPointSet)
							{
								y = this.worldConfig.spawnPointY;
							}
							else y = (int) (((BO3)customObject).getSettings().minHeight + (this.rand.nextDouble() * (((BO3)customObject).getSettings().maxHeight - ((BO3)customObject).getSettings().minHeight)));
	        			}

	        			y += ((BO3)customObject).getSettings().spawnHeightOffset;
	        			// TODO: This may spawn the structure across chunk borders if its larger than 16 in any direction from its center.
	        			((BO3)customObject).spawnForced(this.world, this.rand, Rotation.NORTH, spawnChunk.getBlockX() + 15, y, spawnChunk.getBlockZ() + 15);
	        		}
	        	}
	        } else {
		        // Generate structures
		        hasVillage = this.world.placeDefaultStructures(this.rand, chunkCoord);
	        }

			// Get the random generator
			long resourcesSeed = this.worldConfig.resourcesSeed != 0L ? this.worldConfig.resourcesSeed : this.world.getSeed();
			this.rand.setSeed(resourcesSeed);
			long l1 = this.rand.nextLong() / 2L * 2L + 1L;
			long l2 = this.rand.nextLong() / 2L * 2L + 1L;
			this.rand.setSeed(chunkCoord.getChunkX() * l1 + chunkCoord.getChunkZ() * l2 ^ resourcesSeed);

			// Mark population started
			OTG.firePopulationStartEvent(this.world, this.rand, hasVillage, chunkCoord);

			// Spawn any resources that should be part of the base terrain
			// Ores, veins, surfacepatch etc.
			processResourcesBeforeBo4s(chunkCoord, biome, biomeConfig);

			spawnBO4s(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX(), chunkCoord.getChunkZ()), chunkCoord);
			
			// Generate structures

			// Spawn any resources that should spawn on top of base terrain and bo4's.
			processResourcesAfterBo4s(chunkCoord, hasVillage, biome, biomeConfig);

			// Mark population ended
			OTG.firePopulationEndEvent(world, rand, hasVillage, chunkCoord);

		} else {
	        this.rand.setSeed(chunkSeed(chunkCoord));
	        // Get the random generator
	        long resourcesSeed = this.worldConfig.resourcesSeed != 0L ? this.worldConfig.resourcesSeed : this.world.getSeed();
	        this.rand.setSeed(resourcesSeed);
	        long l1 = this.rand.nextLong() / 2L * 2L + 1L;
	        long l2 = this.rand.nextLong() / 2L * 2L + 1L;
	        this.rand.setSeed(chunkCoord.getChunkX() * l1 + chunkCoord.getChunkZ() * l2 ^ resourcesSeed);

	        ChunkCoordinate spawnChunk = this.world.getSpawnChunk();

	        boolean hasVillage = false;

	        // If a BO3AtSpawn has been defined, spawn it.
	        if(spawnChunk.equals(chunkCoord) && this.world.getConfigs().getWorldConfig().bo3AtSpawn != null && this.world.getConfigs().getWorldConfig().bo3AtSpawn.trim().length() > 0)
	        {
	        	CustomObject customObject = OTG.getCustomObjectManager().getGlobalObjects().getObjectByName(this.world.getConfigs().getWorldConfig().bo3AtSpawn, this.world.getConfigs().getWorldConfig().getName());
	        	if(customObject != null)
	        	{
	        		if(customObject instanceof BO3)
	        		{
	        			int y = 1;

	        			if(((BO3)customObject).getSettings().spawnHeight == SpawnHeightEnum.highestBlock)
	        			{
	        				 y = this.world.getHighestBlockAboveYAt(spawnChunk.getBlockXCenter(), spawnChunk.getBlockZCenter(), chunkCoord) - 1;
	        			}
	        			else if(((BO3)customObject).getSettings().spawnHeight == SpawnHeightEnum.highestSolidBlock)
	        			{
	        				y = this.world.getBlockAboveSolidHeight(spawnChunk.getBlockXCenter(), spawnChunk.getBlockZCenter(), chunkCoord) - 1;
	        			}
	        			else if(((BO3)customObject).getSettings().spawnHeight == SpawnHeightEnum.randomY)
	        			{
							if (this.worldConfig.spawnPointSet)
							{
								y = this.worldConfig.spawnPointY;
							}
							else y = (int) (((BO3)customObject).getSettings().minHeight + (this.rand.nextDouble() * (((BO3)customObject).getSettings().maxHeight - ((BO3)customObject).getSettings().minHeight)));
	        			}

	        			y += ((BO3)customObject).getSettings().spawnHeightOffset;
	        			// TODO: This may spawn the structure across chunk borders if its larger than 16 in any direction from its center.
	        			boolean ret = ((BO3)customObject).spawnForced(this.world, this.rand, Rotation.NORTH, spawnChunk.getBlockX() + 15, y, spawnChunk.getBlockZ() + 15);
	        			if (!ret && OTG.getPluginConfig().spawnLog)
	        			{
	        				OTG.log(LogMarker.WARN, "Failed to spawn bo3AtSpawn object");
						}
	        		}
	        	}
	        } else {
		        // Generate structures
		        hasVillage = this.world.placeDefaultStructures(this.rand, chunkCoord);
	        }

	        // Mark population started
	        OTG.firePopulationStartEvent(this.world, this.rand, hasVillage, chunkCoord);

	        // Resource sequence
	        for (ConfigFunction<BiomeConfig> res : biomeConfig.resourceSequence)
	        {
	            if (res instanceof Resource)
	            {
	                ((Resource)res).process(this.world, this.rand, hasVillage, chunkCoord);
	            }
	        }

	        // Animals
	        this.world.placePopulationMobs(biome, this.rand, chunkCoord);

	        // Snow and ice
			// TODO: Fire PopulateChunkEvent.Populate.EventType.ICE for Forge
	        new FrozenSurfaceHelper(this.world).freezeChunk(chunkCoord);

	        // Replace blocks
	        this.world.replaceBlocks(chunkCoord);

	        // Mark population ended
	        OTG.firePopulationEndEvent(this.world, this.rand, hasVillage, chunkCoord);
		}
    }

	private void processResourcesBeforeBo4s(ChunkCoordinate chunkCoord, LocalBiome biome, BiomeConfig biomeConfig)
	{
		ArrayList<Resource> miscResources = new ArrayList<Resource>();
		for (ConfigFunction<BiomeConfig> res : biomeConfig.resourceSequence)
		{
			if (!(res instanceof CustomObjectGen) && !(res instanceof CustomStructureGen))
			{
				if(!(res instanceof ErroredFunction))
				{
					miscResources.add((Resource) res);
				} else {
					if(OTG.getPluginConfig().spawnLog)
					{
						OTG.log(LogMarker.WARN, "Could not parse resource \"" + res.toString() + "\" for biome " + biome.getName());
					}
				}
			}
		}

		for (Resource res : miscResources)
		{
			if (
				(res instanceof OreGen) ||
				(res instanceof SmallLakeGen && !this.world.getStructureCache().isBo4ChunkOccupied(chunkCoord)) ||
				(res instanceof UndergroundLakeGen) || // TODO: look at potential size bug in UnderGroundLakeGen
				(res instanceof UnderWaterOreGen) || // TODO: This seems to be bugged, generate a plains only world with default settings and no sand appears where it does in TC
				(res instanceof VeinGen) || // TODO: Test this
				(res instanceof SurfacePatchGen)
			)
			{
				res.process(this.world, this.rand, false, chunkCoord);
			}
		}
	}

	private void processResourcesAfterBo4s(ChunkCoordinate chunkCoord, boolean hasGeneratedAVillage, LocalBiome biome, BiomeConfig biomeConfig)
	{
		// Get the random generator
		long resourcesSeed = this.worldConfig.resourcesSeed != 0L ? this.worldConfig.resourcesSeed : this.world.getSeed();
		this.rand.setSeed(resourcesSeed);
		long l1 = this.rand.nextLong() / 2L * 2L + 1L;
		long l2 = this.rand.nextLong() / 2L * 2L + 1L;
		this.rand.setSeed(chunkCoord.getChunkX() * l1 + chunkCoord.getChunkZ() * l2 ^ resourcesSeed);

		// Resource sequence
		// Processes all resources including bo2 and bo3's but also trees and such

		// Bo2's
		ArrayList<Resource> customObjects = new ArrayList<Resource>();
		// Every other type of resource
		ArrayList<Resource> miscResources = new ArrayList<Resource>();
		for (ConfigFunction<BiomeConfig> res : biomeConfig.resourceSequence)
		{
			if(!(res instanceof ErroredFunction))
			{
				if (res instanceof CustomObjectGen)
				{
					// Small (<32x32) custom objects like trees and rocks.
					customObjects.add((Resource) res);
				}
				else if (!(res instanceof CustomStructureGen))
				{
					miscResources.add((Resource) res);
				}
			} else {
				if(OTG.getPluginConfig().spawnLog)
				{
					OTG.log(LogMarker.WARN, "Could not parse resource \"" + res.toString() + "\" for biome " + biome.getName());
				}
			}
		}

		for (Resource res : customObjects)
		{
			res.process(this.world, this.rand, hasGeneratedAVillage, chunkCoord);
		}
		for (Resource res : miscResources)
		{
			// TODO: Find out if these are always in the same order, trees
			// should spawn first?
			if (
				(res instanceof DungeonGen) ||
				(res instanceof AboveWaterGen) ||
				(res instanceof PlantGen) ||
				(res instanceof UnderWaterPlantGen) ||
				(res instanceof GrassGen) ||
				(res instanceof TreeGen) ||
				(res instanceof ReedGen) ||
				(res instanceof LiquidGen) ||
				(res instanceof BoulderGen) ||
				(res instanceof CactusGen) ||
				(res instanceof IceSpikeGen) ||
				(res instanceof WellGen) ||
				(res instanceof VinesGen) ||
				(res instanceof FossilGen)
			)
			{
				res.process(this.world, this.rand, hasGeneratedAVillage, chunkCoord);
			}
		}

		// don't use world.placePopulationMobs, it bypasses EntityLiving.getCanSpawnHere() :(
		//if(!worldConfig.improvedMobSpawning)
		{
			this.world.placePopulationMobs(biome, this.rand, chunkCoord);
		}

		// Snow and ice
		// TODO: Fire PopulateChunkEvent.Populate.EventType.ICE for Forge
		new FrozenSurfaceHelper(this.world).freezeChunk(chunkCoord);

		// Replace blocks 
		this.world.replaceBlocks(chunkCoord);
	}

	private long chunkSeed(ChunkCoordinate chunkCoord)
	{
		long resourcesSeed = this.worldConfig.resourcesSeed != 0L ? this.worldConfig.resourcesSeed : this.world.getSeed();
		long l1 = (resourcesSeed * 6364136223846793005L + 1442695040888963407L) | 1L;
		long l2 = (l1 * 6364136223846793005L + 1442695040888963407L) | 1L;
		return chunkCoord.getChunkX() * l1 + chunkCoord.getChunkZ() * l2 ^ resourcesSeed;
	}

	private void plotBo4Deterministic(ChunkCoordinate chunkCoord)
	{
		Random plotRandom = RandomHelper.getRandomForCoords(
				chunkCoord.getChunkX() * 16 + 8, chunkCoord.getChunkZ() * 16 + 7, this.world.getSeed());
		this.world.getStructureCache().plotBo4Structures(plotRandom, chunkCoord);
	}

	private void spawnBO4(ChunkCoordinate chunkCoord, ChunkCoordinate chunkBeingPopulated)
	{
		this.world.getStructureCache().spawnBo4Chunk(chunkCoord, chunkBeingPopulated);
		
		// Complex surface blocks
		// TODO: Reimplement placeComplexSurfaceBlocks?
		//placeComplexSurfaceBlocks(chunkCoord);
	}
	
	// BO4's should always stay within chunk borders, so we can spawn them for all
	// 4 of the chunk in the populated area, ensuring all resources that should be
	// placed afterwards spawn on top of bo4's. 
	private void spawnBO4s(ChunkCoordinate chunkCoord, ChunkCoordinate chunkBeingPopulated)
	{
		spawnBO4(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + 1, chunkCoord.getChunkZ()), chunkCoord);
		spawnBO4(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX(), chunkCoord.getChunkZ() + 1), chunkCoord);
		spawnBO4(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX() + 1, chunkCoord.getChunkZ() + 1), chunkCoord);
		spawnBO4(ChunkCoordinate.fromChunkCoords(chunkCoord.getChunkX(), chunkCoord.getChunkZ()), chunkCoord);
	}
}