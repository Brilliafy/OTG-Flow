package com.pg85.otg.customobjects.bo4;

import java.io.File;
import java.util.concurrent.ConcurrentHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Random;

import com.pg85.otg.OTG;
import com.pg85.otg.common.LocalBiome;
import com.pg85.otg.common.LocalMaterialData;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.configuration.biome.BiomeConfig;
import com.pg85.otg.configuration.io.FileSettingsReaderOTGPlus;
import com.pg85.otg.configuration.io.FileSettingsWriterOTGPlus;
import com.pg85.otg.configuration.standard.PluginStandardValues;
import com.pg85.otg.configuration.world.WorldConfig.ConfigMode;
import com.pg85.otg.customobjects.bo4.bo4function.BO4BlockFunction;
import com.pg85.otg.customobjects.bo4.bo4function.BO4RandomBlockFunction;
import com.pg85.otg.customobjects.structures.Branch;
import com.pg85.otg.customobjects.structures.StructuredCustomObject;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.logging.LogMarker;
import com.pg85.otg.util.ChunkCoordinate;
import com.pg85.otg.util.bo3.NamedBinaryTag;
import com.pg85.otg.util.bo3.Rotation;
import com.pg85.otg.util.materials.MaterialHelper;
import com.pg85.otg.util.minecraft.defaults.DefaultMaterial;

public class BO4 implements StructuredCustomObject
{	
	public volatile boolean isInvalidConfig;
    private static final int MAX_MATERIAL_CACHE = 256;
    private static final ConcurrentHashMap<String, LocalMaterialData> MATERIAL_CACHE = new ConcurrentHashMap<>();

    private static long packCol(int x, int z)
    {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private LocalMaterialData resolveCachedMaterial(String name, LocalMaterialData fallback, String fieldName, boolean infoLog)
    {
        LocalMaterialData cached = MATERIAL_CACHE.get(name);
        if (cached != null)
        {
            return cached;
        }
        try
        {
            LocalMaterialData parsed = MaterialHelper.readMaterial(name);
            if (parsed != null && MATERIAL_CACHE.size() < MAX_MATERIAL_CACHE)
            {
                MATERIAL_CACHE.putIfAbsent(name, parsed);
            }
            return parsed;
        }
        catch (InvalidConfigException e1)
        {
            if (OTG.getPluginConfig().spawnLog)
            {
                OTG.log(infoLog ? LogMarker.INFO : LogMarker.WARN,
                        "Value " + name + " for " + fieldName + " in BO4 " + this.getName() + " was not recognised. Using " + fallback + " instead.");
            }
            return fallback;
        }
    }
    private BO4Config config;
    private final String name;
    private final File file;

    /**
     * Creates a BO3 from a file.
     *
     * @param name Name of the BO3.
     * @param file File of the BO3. If the file does not exist, a BO3 with the default settings is created.
     */
    public BO4(String name, File file)
    {
        this.name = name;
        this.file = file;
    }
    
    // Used by BO4Creator to export BO4's from WorldEdit selection, prevents instant writing on onEnable.
    public BO4(String name, File file, BO4Config settings)
    {
        this.name = name;
        this.file = file;
        this.config = settings;
    }
    
    @Override
    public String getName()
    {
        return name;
    }

    public BO4Config getConfig()
    {
        return config;
    }
    
    @Override
    public boolean onEnable()
    {
    	if(isInvalidConfig)
    	{
    		return false;
    	}
    	if(this.config != null)
    	{
    		return true;
    	}
    	
    	try
    	{
    		this.config = new BO4Config(new FileSettingsReaderOTGPlus(name, file), true);
    		if(this.config.settingsMode != ConfigMode.WriteDisable && !this.config.isBO4Data)
    		{
    			FileSettingsWriterOTGPlus.writeToFile(this.config, this.config.settingsMode);
    		}
    	}
    	catch(InvalidConfigException ex)
    	{
    		OTG.log(LogMarker.INFO, ex.getMessage());
    		isInvalidConfig = true;
    		return false;
    	}
    	return true;
    }

    @Override
    public boolean canSpawnAsTree()
    {
        return false;
    }

    @Override
    public boolean canRotateRandomly()
    {
    	return false;
    }   

	@Override
	public boolean loadChecks() {
		return true;
	}
    
    @Override
    public boolean spawnFromSapling(LocalWorld world, Random random, Rotation rotation, int x, int y, int z)
    {
        return false;
    }
            
    // BO4 CustomStructures cannot be force-spawned, only plotted in unloaded chunks and then spawned when the chunk is populated.
    @Override
    public boolean spawnForced(LocalWorld world, Random random, Rotation rotation, int x, int y, int z)
    {
    	return false;
    }
    
	@Override
	public boolean spawnAsTree(LocalWorld world, Random random, int x, int z, int minY, int maxY, ChunkCoordinate chunkBeingPopulated)
	{
		return false;
	}

	// TODO: Implement this, move code?
    @Override
    public boolean process(LocalWorld world, Random random, ChunkCoordinate chunkCoord)
    {
    	return false;
    }

    public Branch[] getBranches()
    {
        return config.getbranches();
    }
      
    public boolean isCollidable()
    {
    	return getConfig().isCollidable();
    }
    
    // BO4's should always spawn within population bounds, so there is no SpawnForced, only TrySpawnAt
    public boolean trySpawnAt(LocalWorld world, Random random, Rotation rotation, ChunkCoordinate chunkCoord, int x, int y, int z, String replaceAbove, String replaceBelow, boolean replaceWithBiomeBlocks, String replaceWithSurfaceBlock, String replaceWithGroundBlock, String replaceWithStoneBlock, boolean spawnUnderWater, int waterLevel, boolean isStructureAtSpawn, boolean doReplaceAboveBelowOnly, ChunkCoordinate chunkBeingPopulated, boolean doBiomeConfigReplaceBlocks)
    {
   		//OTG.log(LogMarker.INFO, "Spawning " + this.getName() + " in Chunk X" + chunkCoord.getChunkX() + "Z" + chunkCoord.getChunkZ() + " at pos " + x + " " + y + " " + z);

    	LocalMaterialData replaceBelowMaterial = null;
    	LocalMaterialData replaceAboveMaterial = null;

    	LocalMaterialData bo3SurfaceBlock = null;
    	LocalMaterialData bo3GroundBlock = null;
    	LocalMaterialData bo3StoneBlock = null;    

		if(config == null)
		{
			OTG.log(LogMarker.FATAL, "Settings was null for BO4 " + this.getName() + ". This should not be happening, please contact the developer.");
			throw new RuntimeException("Settings was null for BO4 " + this.getName() + ". This should not be happening, please contact the developer.");
		}

    	bo3SurfaceBlock = (replaceWithSurfaceBlock != null && replaceWithSurfaceBlock.length() > 0)
    			? resolveCachedMaterial(replaceWithSurfaceBlock, MaterialHelper.GRASS, "replaceWithSurfaceBlock", false)
    			: MaterialHelper.GRASS;
    	bo3GroundBlock = (replaceWithGroundBlock != null && replaceWithGroundBlock.length() > 0)
    			? resolveCachedMaterial(replaceWithGroundBlock, MaterialHelper.DIRT, "replaceWithGroundBlock", false)
    			: MaterialHelper.DIRT;
    	bo3StoneBlock = (replaceWithStoneBlock != null && replaceWithStoneBlock.length() > 0)
    			? resolveCachedMaterial(replaceWithStoneBlock, MaterialHelper.STONE, "replaceWithStoneBlock", false)
    			: MaterialHelper.STONE;
    	replaceBelowMaterial = (config.replaceBelow != null && config.replaceBelow.equalsIgnoreCase("none"))
    			? null
    			: (replaceBelow != null && replaceBelow.length() > 0)
    				? resolveCachedMaterial(replaceBelow, MaterialHelper.DIRT, "replaceBelow", true)
    				: null;
    	replaceAboveMaterial = (config.replaceAbove != null && config.replaceAbove.equalsIgnoreCase("none"))
    			? null
    			: (replaceAbove != null && replaceAbove.length() > 0)
    				? resolveCachedMaterial(replaceAbove, MaterialHelper.AIR, "replaceAbove", true)
    				: null;

    	boolean isOnBiomeBorder = false;

    	LocalBiome biome = null;
    	LocalBiome biome2 = null;
    	LocalBiome biome3 = null;
    	LocalBiome biome4 = null;

    	BiomeConfig biomeConfig = null;
    	biome = world.getBiomeForPopulation(x, z, chunkBeingPopulated);
    	if(replaceWithBiomeBlocks)
    	{
	    	biome2 = world.getBiomeForPopulation(x + 15, z, chunkBeingPopulated);
	    	biome3 = world.getBiomeForPopulation(x, z + 15, chunkBeingPopulated);
	    	biome4 = world.getBiomeForPopulation(x + 15, z + 15, chunkBeingPopulated);

	        if(!(biome == biome2 && biome == biome3 && biome == biome4))
	        {
	        	isOnBiomeBorder = true;
	        }
    	}
    	biomeConfig = biome.getBiomeConfig();

    	// See if replaceBelow matches the replacing blocks
		boolean followGround = false, followStone = false, followSurface = false;
		if (replaceBelowMaterial != null)
		{
			if (replaceBelowMaterial.matches(bo3GroundBlock)) followGround = true;
			else if (replaceBelowMaterial.matches(bo3StoneBlock)) followStone = true;
			else if (replaceBelowMaterial.matches(bo3SurfaceBlock)) followSurface = true;
		}

    	// Get the right coordinates based on rotation

    	LongOpenHashSet coordsAboveDone = null;
    	LongOpenHashSet coordsBelowDone = null;
    	final int targetCx = chunkCoord.getChunkX();
    	final int targetCz = chunkCoord.getChunkZ();
    	LocalMaterialData sourceBlockMaterial;
    	boolean outOfBounds = false;
    	LocalMaterialData blockAbove;
    	BO4RandomBlockFunction randomBlockFunction;
    	BO4BlockFunction newBlock;
		int blockY;
		int highestBlockToReplace;
    	
        // Spawn
    	long startTime = System.currentTimeMillis();
    	BO4BlockFunction[] blocks = config.getBlocks();
    	if(blocks != null)
    	{
            Rotation blockRotation;
            switch(rotation)
            {
                case NORTH:
                    blockRotation = Rotation.NORTH;
                    break;
                case WEST:
                    blockRotation = Rotation.EAST;
                    break;
                case SOUTH:
                    blockRotation = Rotation.SOUTH;
                    break;
                case EAST:
                    blockRotation = Rotation.WEST;
                    break;
                default:
                    throw new IllegalArgumentException();
            }
	        for (BO4BlockFunction block : blocks)
	        {
	        	if(block instanceof BO4RandomBlockFunction)
	        	{
	        		randomBlockFunction = ((BO4RandomBlockFunction)block);
	        		boolean blockSelected = false;
	                for (int i = 0; i < randomBlockFunction.blockCount; i++)
	                {
	                    if (random.nextInt(100) < randomBlockFunction.blockChances[i])
	                    {
	                    	block.blockContainer = randomBlockFunction.blockContainers[i];
	                    	blockSelected = true;
	                    	break;
	                    }
	                }
	                if(!blockSelected)
	                {
	                    continue;
	                }
	        	}
	
	            if(block.material() == null)
	            {
	            	continue;
	            }
	
	        	if(blockRotation != Rotation.NORTH)
	        	{
                    newBlock = block.rotate(blockRotation);
	
	                if(isOnBiomeBorder)
	                {
		                biome = world.getBiomeForPopulation(x + newBlock.x(), z + newBlock.z(), chunkBeingPopulated);
		                biomeConfig = biome.getBiomeConfig();
	                }
		        	
		        	// TODO: See BlockFunction.Spawn for what should be done with metadata
	
		        	if(replaceAboveMaterial != null && doReplaceAboveBelowOnly)
		        	{
		        		int wx = x + newBlock.x();
		        		int wz = z + newBlock.z();
		        		if(coordsAboveDone == null) coordsAboveDone = new LongOpenHashSet();
		        		if(coordsAboveDone.add(packCol(wx, wz)))
		        		{
		        			blockY = y + newBlock.y() + 1;
		        			highestBlockToReplace = world.getHighestBlockYAt(wx, wz, true, true, false, false, true, chunkBeingPopulated);
		        			while(blockY <= highestBlockToReplace && blockY > y + newBlock.y())
		        			{
		        				if((wx >> 4) == targetCx && (wz >> 4) == targetCz)
		        				{
		        					LocalMaterialData placeMat = (spawnUnderWater && blockY >= waterLevel) ? MaterialHelper.AIR : replaceAboveMaterial;
		        					setBlock(world, wx, blockY, wz, placeMat, null, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
		        				} else {
		        					outOfBounds = true;
		        				}
		        				blockY += 1;
		        			}
		        		}
		        	}
		        	if(replaceBelowMaterial != null && newBlock.y() == 0 && !newBlock.material().isEmpty() && doReplaceAboveBelowOnly)
		        	{
		        		int wx = x + newBlock.x();
		        		int wz = z + newBlock.z();
		        		if(coordsBelowDone == null) coordsBelowDone = new LongOpenHashSet();
		        		if(coordsBelowDone.add(packCol(wx, wz)))
		        		{
		        			blockY = y + newBlock.y() - 1;
		        			while(blockY > PluginStandardValues.WORLD_DEPTH)
		        			{
		        				if(blockY < PluginStandardValues.WORLD_HEIGHT)
		        				{
		        					sourceBlockMaterial = world.getMaterial(wx, blockY, wz, chunkBeingPopulated);
		        					if(sourceBlockMaterial != null)
		        					{
		        						if(!sourceBlockMaterial.isSolid())
		        						{
		        							if((wx >> 4) == targetCx && (wz >> 4) == targetCz)
		        							{
		        								LocalMaterialData placeMat;
		        								if(replaceWithBiomeBlocks)
		        								{
		        									if (followGround)
		        										placeMat = biomeConfig.surfaceAndGroundControl.getGroundBlockAtHeight(world, biomeConfig, wx, blockY, wz);
		        									else if (followStone)
		        										placeMat = biomeConfig.getStoneBlockReplaced(world, y);
		        									else if (followSurface)
		        										placeMat = biomeConfig.surfaceAndGroundControl.getSurfaceBlockAtHeight(world, biomeConfig, wx, blockY, wz);
		        									else
		        										placeMat = doBiomeConfigReplaceBlocks ? replaceBelowMaterial.parseWithBiomeAndHeight(world, biomeConfig, blockY) : replaceBelowMaterial;
		        								} else {
		        									placeMat = doBiomeConfigReplaceBlocks ? replaceBelowMaterial.parseWithBiomeAndHeight(world, biomeConfig, blockY) : replaceBelowMaterial;
		        									if(placeMat == null) placeMat = MaterialHelper.DIRT;
		        								}
		        								setBlock(world, wx, blockY, wz, placeMat, null, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
		        							} else {
		        								outOfBounds = true;
		        							}
		        						}
		        						else
		        						{
		        							break;
		        						}
		        					}
		        				}
		        				blockY -= 1;
		        			}
		        		}
		        	}
		        	if(y + newBlock.y() > 0 && y + newBlock.y() < 256 && !doReplaceAboveBelowOnly)
		        	{
		        		int wx = x + newBlock.x();
		        		int wy = y + newBlock.y();
		        		int wz = z + newBlock.z();
		        		LocalMaterialData placeMat = newBlock.material();
		        		NamedBinaryTag placeTag = newBlock.tag();
		        		if((wx >> 4) == targetCx && (wz >> 4) == targetCz)
		        		{
		        			if(replaceWithBiomeBlocks)
		        			{
		        				if(placeMat.equals(bo3GroundBlock))
		        				{
		        					placeMat = biomeConfig.surfaceAndGroundControl.getGroundBlockAtHeight(world, biomeConfig, wx, wy, wz);
		        					setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
		        					continue;
		        				}
		        				else if(placeMat.equals(bo3StoneBlock))
		        				{
		        					placeMat = biomeConfig.getStoneBlockReplaced(world, wy);
		        					setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
		        					continue;
		        				}
		        				else if(placeMat.equals(bo3SurfaceBlock))
		        				{
		        					blockAbove = world.getMaterial(wx, wy + 1, wz, chunkBeingPopulated);
		        					if(blockAbove != null && (blockAbove.isSolid() || blockAbove.isLiquid()))
		        						placeMat = biomeConfig.surfaceAndGroundControl.getGroundBlockAtHeight(world, biomeConfig, wx, wy, wz);
		        					else
		        						placeMat = biomeConfig.surfaceAndGroundControl.getSurfaceBlockAtHeight(world, biomeConfig, wx, wy, wz);
		        					if(placeMat.isAir())
		        					{
		        						if(wy < biomeConfig.waterLevelMax)
		        							placeMat = MaterialHelper.WATER;
		        						else
		        							placeMat = doBiomeConfigReplaceBlocks ? newBlock.material().parseWithBiomeAndHeight(world, biomeConfig, wy) : newBlock.material();
		        					}
		        					setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
		        					continue;
		        				}
		        			}
		        			if(spawnUnderWater && placeMat.isMaterial(DefaultMaterial.TORCH) && world.getMaterial(wx, wy, wz, chunkBeingPopulated).isLiquid())
		        			{
		        				continue;
		        			}
		        			setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, doBiomeConfigReplaceBlocks);
		        		} else {
		        			outOfBounds = true;
		        		}
		        	}
	        	} else {
	
	                if(isOnBiomeBorder)
	                {
		                biome = world.getBiomeForPopulation(x + block.x(), z + block.z(), chunkBeingPopulated);
		                biomeConfig = biome.getBiomeConfig();
	                }
	        		
	    			if(replaceAboveMaterial != null && doReplaceAboveBelowOnly)
	    			{
	    				int wx = x + block.x();
	    				int wz = z + block.z();
	    				if(coordsAboveDone == null) coordsAboveDone = new LongOpenHashSet();
	    				if(coordsAboveDone.add(packCol(wx, wz)))
	    				{
	    					blockY = y + block.y() + 1;
	    					highestBlockToReplace = world.getHighestBlockYAt(wx, wz, true, true, false, false, true, chunkBeingPopulated);
	    					while(blockY <= highestBlockToReplace && blockY > y + block.y())
	    					{
	    						if((wx >> 4) == targetCx && (wz >> 4) == targetCz)
	    						{
	    							LocalMaterialData placeMat = (spawnUnderWater && blockY >= waterLevel) ? MaterialHelper.AIR : replaceAboveMaterial;
	    							setBlock(world, wx, blockY, wz, placeMat, null, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
	    						} else {
	    							outOfBounds = true;
	    						}
	    						blockY += 1;
	    					}
	    				}
	    			}
	    			if(replaceBelowMaterial != null && block.y() == 0 && !block.material().isEmpty() && doReplaceAboveBelowOnly)
	    			{
	    				int wx = x + block.x();
	    				int wz = z + block.z();
	    				if(coordsBelowDone == null) coordsBelowDone = new LongOpenHashSet();
	    				if(coordsBelowDone.add(packCol(wx, wz)))
	    				{
	    					blockY = y + block.y() - 1;
	    					while(blockY > PluginStandardValues.WORLD_DEPTH)
	    					{
	    						if(blockY < PluginStandardValues.WORLD_HEIGHT)
	    						{
	    							sourceBlockMaterial = world.getMaterial(wx, blockY, wz, chunkBeingPopulated);
	    							if(sourceBlockMaterial != null)
	    							{
	    								if(!sourceBlockMaterial.isSolid())
	    								{
	    									if((wx >> 4) == targetCx && (wz >> 4) == targetCz)
	    									{
	    										LocalMaterialData placeMat;
	    										if(replaceWithBiomeBlocks)
	    										{
	    											if (followGround)
	    												placeMat = biomeConfig.surfaceAndGroundControl.getGroundBlockAtHeight(world, biomeConfig, wx, blockY, wz);
	    											else if (followStone)
	    												placeMat = biomeConfig.getStoneBlockReplaced(world, y);
	    											else if (followSurface)
	    												placeMat = biomeConfig.surfaceAndGroundControl.getSurfaceBlockAtHeight(world, biomeConfig, wx, blockY, wz);
	    											else
	    												placeMat = doBiomeConfigReplaceBlocks ? replaceBelowMaterial.parseWithBiomeAndHeight(world, biomeConfig, blockY) : replaceBelowMaterial;
	    										} else {
	    											placeMat = doBiomeConfigReplaceBlocks ? replaceBelowMaterial.parseWithBiomeAndHeight(world, biomeConfig, blockY) : replaceBelowMaterial;
	    											if(placeMat == null) placeMat = MaterialHelper.DIRT;
	    										}
	    										setBlock(world, wx, blockY, wz, placeMat, null, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
	    									} else {
	    										outOfBounds = true;
	    									}
	    								}
	    								else
	    								{
	    									break;
	    								}
	    							}
	    						}
	    						blockY -= 1;
	    					}
	    				}
	    			}
	    			if(y + block.y() > 0 && y + block.y() < 256 && !doReplaceAboveBelowOnly)
	    			{
	    				int wx = x + block.x();
	    				int wy = y + block.y();
	    				int wz = z + block.z();
	    				LocalMaterialData placeMat = block.material();
	    				NamedBinaryTag placeTag = block.tag();
	    				if((wx >> 4) == targetCx && (wz >> 4) == targetCz)
	    				{
	    					if(replaceWithBiomeBlocks)
	    					{
	    						if(placeMat.equals(bo3GroundBlock))
	    						{
	    							placeMat = biomeConfig.surfaceAndGroundControl.getGroundBlockAtHeight(world, biomeConfig, wx, wy, wz);
	    							setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
	    							continue;
	    						}
	    						else if(placeMat.equals(bo3StoneBlock))
	    						{
	    							placeMat = biomeConfig.getStoneBlockReplaced(world, wy);
	    							setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
	    							continue;
	    						}
	    						else if(placeMat.equals(bo3SurfaceBlock))
	    						{
	    							blockAbove = world.getMaterial(wx, wy + 1, wz, chunkBeingPopulated);
	    							if(blockAbove != null && (blockAbove.isSolid() || blockAbove.isLiquid()))
	    								placeMat = biomeConfig.surfaceAndGroundControl.getGroundBlockAtHeight(world, biomeConfig, wx, wy, wz);
	    							else
	    								placeMat = biomeConfig.surfaceAndGroundControl.getSurfaceBlockAtHeight(world, biomeConfig, wx, wy, wz);
	    							if(placeMat.isAir())
	    							{
	    								if(wy < biomeConfig.waterLevelMax)
	    									placeMat = MaterialHelper.WATER;
	    								else
	    									placeMat = doBiomeConfigReplaceBlocks ? block.material().parseWithBiomeAndHeight(world, biomeConfig, wy) : block.material();
	    							}
	    							setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, false);
	    							continue;
	    						}
	    					}
	    					if(spawnUnderWater && placeMat.isMaterial(DefaultMaterial.TORCH) && world.getMaterial(wx, wy, wz, chunkBeingPopulated).isLiquid())
	    					{
	    						continue;
	    					}
	    					setBlock(world, wx, wy, wz, placeMat, placeTag, isStructureAtSpawn, chunkBeingPopulated, biomeConfig, doBiomeConfigReplaceBlocks);
	    				} else {
	    					outOfBounds = true;
	    				}
	    			}
	        	}
	        }
	        if(outOfBounds)
	        {
	        	if(OTG.getPluginConfig().spawnLog)
	        	{
	        		OTG.log(LogMarker.WARN, "BO4 " + this.getName() + " tried to spawn blocks outside of the chunk being populated, the blocks have been ignored. This can happen if a BO3 is not sliced into 16x16 pieces or has branches positioned in such a way that they cross a chunk border. OTG is more strict than TC in how branching BO4's used as CustomStructures() should be designed, BO4 creators have to design their BO4's and position their branches so that they fit neatly into a 16x16 grid. Hopefully in a future release OTG can be made to automatically slice branching structures instead of forcing the BO4 creator to do it.");
	        	}
	        }
	
	        if(OTG.getPluginConfig().spawnLog && (System.currentTimeMillis() - startTime) > 50)
	        {
	        	OTG.log(LogMarker.WARN, "Warning: Spawning BO4 " + this.getName()  + " took " + (System.currentTimeMillis() - startTime) + " Ms.");
	        }
    	}

        return true;
    }
    
    private void setBlock(LocalWorld world, int x, int y, int z, LocalMaterialData material, NamedBinaryTag metaDataTag, boolean isStructureAtSpawn, ChunkCoordinate chunkBeingPopulated, BiomeConfig biomeConfig, boolean needsReplaceBlock)
    {
    	/* TODO: Don't think anyone actually uses this? Remove if noone complains about missing it..
	    HashMap<LocalMaterialData,LocalMaterialData> blocksToReplace = world.getConfigs().getWorldConfig().getReplaceBlocksDict();
	    if(blocksToReplace != null && blocksToReplace.size() > 0)
	    {
	    	LocalMaterialData targetBlock = blocksToReplace.get(material);
	    	if(targetBlock != null)
	    	{
	    		material = targetBlock;
	    	}
	    }
	    */
	    if(OTG.getPluginConfig().developerMode)
	    {
		    LocalMaterialData worldMaterial = world.getMaterial(x, y, z, chunkBeingPopulated);
		    if(
	    		worldMaterial.isMaterial(DefaultMaterial.GOLD_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.IRON_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.REDSTONE_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.DIAMOND_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.LAPIS_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.COAL_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.QUARTZ_BLOCK) ||
	    		worldMaterial.isMaterial(DefaultMaterial.EMERALD_BLOCK)
    		)
		    {
		    	if(
		    		material.isMaterial(DefaultMaterial.GOLD_BLOCK) ||
					material.isMaterial(DefaultMaterial.IRON_BLOCK) ||
					material.isMaterial(DefaultMaterial.REDSTONE_BLOCK) ||
					material.isMaterial(DefaultMaterial.DIAMOND_BLOCK) ||
					material.isMaterial(DefaultMaterial.LAPIS_BLOCK) ||
					material.isMaterial(DefaultMaterial.COAL_BLOCK) ||
					material.isMaterial(DefaultMaterial.QUARTZ_BLOCK) ||
					material.isMaterial(DefaultMaterial.EMERALD_BLOCK)
    			)
		    	{
		    		world.setBlock(x, y, z, MaterialHelper.GLOWSTONE, null, chunkBeingPopulated, false);
			    	return;		    		
		    	}
		    }
	    }
	    world.setBlock(x, y, z, material, metaDataTag, chunkBeingPopulated, biomeConfig, needsReplaceBlock);
    }
    
	@Override
	public boolean doReplaceBlocks()
	{
		return this.config.doReplaceBlocks;
	}
}
