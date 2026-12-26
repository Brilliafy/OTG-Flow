package com.pg85.otg.generator.biome;

import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.util.ChunkCoordinate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Wraps uncached biome generators.
 * @see BiomeModeManager#createCached(Class, LocalWorld)
 */
class CachedBiomeGenerator extends BiomeGenerator
{
    private static final int CACHE_SIZE = 1024;

    private static final class Chunk
    {
        private int[] biomes = new int[ChunkCoordinate.CHUNK_SIZE * ChunkCoordinate.CHUNK_SIZE];

        Chunk(BiomeGenerator generator, ChunkCoordinate chunkCoord)
        {
            biomes = generator.getBiomes(biomes, chunkCoord.getBlockX(), chunkCoord.getBlockZ(), ChunkCoordinate.CHUNK_SIZE,
                    ChunkCoordinate.CHUNK_SIZE, OutputType.DEFAULT_FOR_WORLD);
        }

        int getCalculatedBiomeId(int blockX, int blockZ)
        {
            return biomes[blockX & 15 | (blockZ & 15) << 4];
        }
    }

    private static int cacheMax() {
        long maxMb = Math.max(1L, Runtime.getRuntime().maxMemory() / (1024L * 1024L));
        return (int) Math.max(1024L, Math.min(8192L, (long) (maxMb * 0.5D)));
    }

    private final com.pg85.otg.util.BoundedConcurrentCache<ChunkCoordinate, Chunk> cacheMap =
            new com.pg85.otg.util.BoundedConcurrentCache<>(cacheMax());

    private final BiomeGenerator generator;

    public CachedBiomeGenerator(BiomeGenerator generator)
    {
        super(generator.world);
        this.generator = generator;
    }

    static BiomeGenerator makeCached(BiomeGenerator generator)
    {
        if (generator.isCached())
        {
            return generator;
        }
        return new CachedBiomeGenerator(generator);
    }

    @Override
    public void cleanupCache()
    {
        this.cacheMap.clear();
    }

    @Override
    public int getBiome(int x, int z)
    {
        ChunkCoordinate chunkCoord = ChunkCoordinate.fromBlockCoords(x, z);
        CachedBiomeGenerator.Chunk cacheBlock = getBiomeCacheChunk(chunkCoord);
        return cacheBlock.getCalculatedBiomeId(x, z);
    }

    private CachedBiomeGenerator.Chunk getBiomeCacheChunk(ChunkCoordinate chunkCoord)
    {
        Chunk chunk = this.cacheMap.get(chunkCoord);
        if (chunk == null)
        {
            chunk = new CachedBiomeGenerator.Chunk(this.generator, chunkCoord);
            Chunk prev = this.cacheMap.putIfAbsent(chunkCoord, chunk);
            if (prev != null)
            {
                chunk = prev;
            }
        }
        return chunk;
    }

    @Override
    public int[] getBiomes(int[] biomeArray, int x, int z, int xSize, int zSize, OutputType type)
    {
        if (xSize == ChunkCoordinate.CHUNK_SIZE && zSize == ChunkCoordinate.CHUNK_SIZE && (x & 0xF) == 0 && (z & 0xF) == 0)
        {
            if (biomeArray == null || biomeArray.length < xSize * zSize)
            {
                biomeArray = new int[xSize * zSize];
            }
            int[] cachedBiomes = getCachedBiomes(ChunkCoordinate.fromBlockCoords(x, z));
            System.arraycopy(cachedBiomes, 0, biomeArray, 0, xSize * zSize);
            return biomeArray;
        }
        return this.generator.getBiomes(biomeArray, x, z, xSize, zSize, type);
    }

    @Override
    public int[] getBiomesUnZoomed(int[] biomeArray, int x, int z, int xSize, int zSize, OutputType type)
    {
        return this.generator.getBiomesUnZoomed(biomeArray, x, z, xSize, zSize, type);
    }

    @Override
    public boolean canGenerateUnZoomed()
    {
        return this.generator.canGenerateUnZoomed();
    }

    private int[] getCachedBiomes(ChunkCoordinate chunkCoord)
    {
        return this.getBiomeCacheChunk(chunkCoord).biomes;
    }

    @Override
    public boolean isCached()
    {
        return true;
    }

    @Override
    public BiomeGenerator unwrap()
    {
        return this.generator.unwrap();
    }
}
