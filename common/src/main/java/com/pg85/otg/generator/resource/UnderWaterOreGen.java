package com.pg85.otg.generator.resource;

import com.pg85.otg.common.LocalMaterialData;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.configuration.biome.BiomeConfig;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.util.ChunkCoordinate;
import com.pg85.otg.util.materials.MaterialHelper;
import com.pg85.otg.util.materials.MaterialSet;

import java.util.List;
import java.util.Random;

public class UnderWaterOreGen extends Resource
{
    private final int size;
    private final MaterialSet sourceBlocks;

    public UnderWaterOreGen(BiomeConfig biomeConfig, List<String> args) throws InvalidConfigException
    {
        super(biomeConfig);
        assureSize(5, args);
        material = readMaterial(args.get(0));
        size = readInt(args.get(1), 1, 8);
        frequency = readInt(args.get(2), 1, 100);
        rarity = readRarity(args.get(3));
        sourceBlocks = readMaterials(args, 4);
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
        final UnderWaterOreGen compare = (UnderWaterOreGen) other;
        return (this.sourceBlocks == null ? this.sourceBlocks == compare.sourceBlocks
                : this.sourceBlocks.equals(compare.sourceBlocks))
               && this.size == compare.size;
    }

    @Override
    public int getPriority()
    {
        return -12;
    }

    @Override
    public int hashCode()
    {
        int hash = 5;
        hash = 47 * hash + super.hashCode();
        hash = 47 * hash + (this.sourceBlocks != null ? this.sourceBlocks.hashCode() : 0);
        hash = 47 * hash + this.size;
        return hash;
    }

    @Override
    public String toString()
    {
        return "UnderWaterOre(" + material + "," + size + "," + frequency + "," + rarity + makeMaterials(sourceBlocks) + ")";
    }

    @Override
    public void spawn(LocalWorld world, Random rand, boolean villageInChunk, int x, int z, ChunkCoordinate chunkBeingPopulated)
    {
    	// Make sure we stay within population bounds, anything outside won't be spawned (unless it's in an existing chunk).
    	
        int firstSolidBlock = world.getBlockAboveSolidHeight(x, z, chunkBeingPopulated) - 1;
        if (firstSolidBlock < 0 || world.getBlockAboveLiquidHeight(x, z, chunkBeingPopulated) < firstSolidBlock)
        {
            return;
        }
        
        LocalMaterialData effectiveMaterial = this.material.parseForWorld(world);
        sourceBlocks.parseForWorld(world);

        if(world.getConfigs().getWorldConfig().disableOreGen)
        {
        	if(MaterialHelper.isOre(effectiveMaterial))
        	{
        		return;
        	}
        }
        
        int currentSize = rand.nextInt(this.size);
        int currentSizeSq = currentSize * currentSize;
        int minY = Math.max(0, firstSolidBlock - 2);
        int maxY = Math.min(255, firstSolidBlock + 2);
        LocalMaterialData sourceBlock;
        for (int currentX = x - currentSize; currentX <= x + currentSize; currentX++)
        {
            int deltaX = currentX - x;
            int deltaXSq = deltaX * deltaX;
            if (deltaXSq > currentSizeSq)
            {
                continue;
            }
            for (int currentZ = z - currentSize; currentZ <= z + currentSize; currentZ++)
            {
                int deltaZ = currentZ - z;
                if (deltaXSq + deltaZ * deltaZ <= currentSizeSq)
                {
                    for (int y = minY; y <= maxY; y++)
                    {
                        sourceBlock = world.getMaterial(currentX, y, currentZ, chunkBeingPopulated);
                        if (this.sourceBlocks.contains(sourceBlock))
                        {
                            world.setBlock(currentX, y, currentZ, effectiveMaterial, null, chunkBeingPopulated, true);
                        }
                    }
                }
            }
        }
    }
}
