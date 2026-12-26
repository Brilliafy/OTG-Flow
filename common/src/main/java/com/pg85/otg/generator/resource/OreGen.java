package com.pg85.otg.generator.resource;

import com.pg85.otg.common.LocalMaterialData;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.configuration.biome.BiomeConfig;
import com.pg85.otg.configuration.standard.PluginStandardValues;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.util.ChunkCoordinate;
import com.pg85.otg.util.helpers.MathHelper;
import com.pg85.otg.util.helpers.RandomHelper;
import com.pg85.otg.util.materials.MaterialHelper;
import com.pg85.otg.util.materials.MaterialSet;

import java.util.List;
import java.util.Random;

public class OreGen extends Resource
{
    private final int maxAltitude;
    private final int maxSize;
    private final int minAltitude;
    private final MaterialSet sourceBlocks;

    public OreGen(BiomeConfig biomeConfig, List<String> args) throws InvalidConfigException
    {
        super(biomeConfig);
        assureSize(7, args);

        material = readMaterial(args.get(0));
        maxSize = readInt(args.get(1), 1, 128);
        frequency = readInt(args.get(2), 1, 100);
        rarity = readRarity(args.get(3));
        minAltitude = readInt(args.get(4), PluginStandardValues.WORLD_DEPTH, PluginStandardValues.WORLD_HEIGHT - 1);
        maxAltitude = readInt(args.get(5), minAltitude, PluginStandardValues.WORLD_HEIGHT - 1);
        sourceBlocks = readMaterials(args, 6);
    }

    @Override
    public boolean equals(Object other)
    {
        if (!super.equals(other))
            return false;
        if (other == null)
            return false;
        if (other == this)
            return true;
        if (getClass() != other.getClass())
            return false;
        final OreGen compare = (OreGen) other;
        return this.maxSize == compare.maxSize
               && this.minAltitude == compare.minAltitude
               && this.maxAltitude == compare.maxAltitude
               && (this.sourceBlocks == null ? this.sourceBlocks == compare.sourceBlocks
                   : this.sourceBlocks.equals(compare.sourceBlocks));
    }

    @Override
    public int getPriority()
    {
        return 10;
    }

    @Override
    public int hashCode()
    {
        int hash = 5;
        hash = 11 * hash + super.hashCode();
        hash = 11 * hash + this.minAltitude;
        hash = 11 * hash + this.maxAltitude;
        hash = 11 * hash + this.maxSize;
        hash = 11 * hash + (this.sourceBlocks != null ? this.sourceBlocks.hashCode() : 0);
        return hash;
    }

    @Override
    public String toString()
    {
        return "Ore(" + material + "," + maxSize + "," + frequency + "," + rarity + "," + minAltitude + "," + maxAltitude + makeMaterials(sourceBlocks) + ")";
    }

    protected void createCache()
    {
    }
    
    protected void clearCache()
    {
    }

    private static final class HeightCache
    {
        final int[] heights = new int[1024];
        final int[] stamps = new int[1024];
        int gen;

        int nextGen()
        {
            int g = ++this.gen;
            if (g == 0)
            {
                java.util.Arrays.fill(this.stamps, 0);
                g = this.gen = 1;
            }
            return g;
        }
    }

    private static final ThreadLocal<HeightCache> HEIGHT_CACHE = ThreadLocal.withInitial(HeightCache::new);

    @Override
    public void spawn(LocalWorld world, Random rand, boolean villageInChunk, int x, int z, ChunkCoordinate chunkBeingPopulated)
    {
    	// Make sure we stay within population bounds, anything outside won't be spawned (unless it's in an existing chunk).
    	
        LocalMaterialData effectiveMaterial = this.material.parseForWorld(world);
        sourceBlocks.parseForWorld(world);
        
        if(world.getConfigs().getWorldConfig().disableOreGen)
        {
        	if(MaterialHelper.isOre(effectiveMaterial))
        	{
        		return;
        	}
        }
        
        int y = RandomHelper.numberInRange(rand, this.minAltitude, this.maxAltitude);
       
        float f = rand.nextFloat() * (float)Math.PI;
        float sinF = MathHelper.sin(f);
        float cosF = MathHelper.cos(f);
        double maxSizeHalf = (double)this.maxSize / 8.0D;
        double d0 = (double)(x + 8) + (double)sinF * maxSizeHalf;
        double d1 = (double)(x + 8) - (double)sinF * maxSizeHalf;
        double d2 = (double)(z + 8) + (double)cosF * maxSizeHalf;
        double d3 = (double)(z + 8) - (double)cosF * maxSizeHalf;
        double d4 = (double)(y + rand.nextInt(3) - 2);
        double d5 = (double)(y + rand.nextInt(3) - 2);
        
        final int chunkBlockX = chunkBeingPopulated.getBlockX();
        final int chunkBlockZ = chunkBeingPopulated.getBlockZ();
        final int areaBeingPoulatedSize = 32;
        final int chunkMaxX = chunkBlockX + areaBeingPoulatedSize - 1;
        final int chunkMaxZ = chunkBlockZ + areaBeingPoulatedSize - 1;
        final double sizeScale = (double)this.maxSize / 16.0D;
        HeightCache hc = null;
        int stamp = 0;
        
        for (int i = 0; i < this.maxSize; i++)
        {
            float iFactor = (float) i / (float) this.maxSize;
            double d6 = d0 + (d1 - d0) * (double)iFactor;
            double d7 = d4 + (d5 - d4) * (double)iFactor;
            double d8 = d2 + (d3 - d2) * (double)iFactor;

            double d9 = rand.nextDouble() * sizeScale;
            double d10 = (double)(MathHelper.sin((float)Math.PI * iFactor) + 1.0F) * d9 + 1.0D;
            double halfD10 = d10 * 0.5D;
            double invHalfD10 = 1.0D / halfD10;
            
            int j = MathHelper.floor(d6 - halfD10);
            int k = MathHelper.floor(d7 - halfD10);
            int l = MathHelper.floor(d8 - halfD10);

            int i1 = MathHelper.floor(d6 + halfD10);
            int j1 = MathHelper.floor(d7 + halfD10);
            int k1 = MathHelper.floor(d8 + halfD10);            
            
            if(j < chunkBlockX || j > chunkMaxX || i1 < chunkBlockX || i1 > chunkMaxX)
            {
            	continue;
            }
            if(l < chunkBlockZ || l > chunkMaxZ || k1 < chunkBlockZ || k1 > chunkMaxZ)
            {
            	continue;
            }
    		if(k < PluginStandardValues.WORLD_DEPTH || k > PluginStandardValues.WORLD_HEIGHT - 1)
    		{
    			continue;
    		}
            
            for (int i3 = j; i3 <= i1; i3++)
            {
                double d13 = ((double)i3 + 0.5D - d6) * invHalfD10;
                double d13Sq = d13 * d13;
                if (d13Sq < 1.0D)
                {                	
                    int cxOff = (i3 - chunkBlockX) << 5;
                    for (int i5 = l; i5 <= k1; i5++)
                    {
                    	if(j1 > 63) // Optimisation, don't look for highestblock if we're already looking below 63, default worlds have base terrain height at 63.
                    	{
                    		if (hc == null)
                    		{
                    			hc = HEIGHT_CACHE.get();
                    			stamp = hc.nextGen();
                    		}
                    		int cacheIdx = cxOff | (i5 - chunkBlockZ);
                    		int highestSolidBlock;
                    		if (hc.stamps[cacheIdx] == stamp)
                    		{
                    			highestSolidBlock = hc.heights[cacheIdx];
                    		}
                    		else
                    		{
                    			highestSolidBlock = world.getHeightMapHeight(i3, i5, chunkBeingPopulated);
                    			hc.stamps[cacheIdx] = stamp;
                    			hc.heights[cacheIdx] = highestSolidBlock;
                    		}
                    		if(highestSolidBlock == -1)
                    		{
                    			break;
                    		}
                    		if(j1 > highestSolidBlock)
                    		{
                    			j1 = highestSolidBlock;
                    		}
                    	}
                    	double d15 = ((double)i5 + 0.5D - d8) * invHalfD10;
                    	double d13d15Sq = d13Sq + d15 * d15;
                    	if (d13d15Sq >= 1.0D)
                    	{
                    		continue;
                    	}
	                    for (int i4 = k; i4 <= j1; i4++)
	                    {
	                        double d14 = ((double)i4 + 0.5D - d7) * invHalfD10;
	                        if (d13d15Sq + d14 * d14 < 1.0D)
	                        {
                            	LocalMaterialData material = world.getMaterial(i3, i4, i5, chunkBeingPopulated);
	                            if(this.sourceBlocks.contains(material))
	                            {
	                                world.setBlock(i3, i4, i5, effectiveMaterial, null, chunkBeingPopulated, true);
	                            }
                            }
                    	}
                	}
                }
            }
        }
    }
}
