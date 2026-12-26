package com.pg85.otg.generator.biome;

/** Thread-confined biome array cache; no shared pool monitor on the biome hot path. */
public class ArraysCacheManager
{
    private static final ThreadLocal<ArraysCache> CACHE = ThreadLocal.withInitial(ArraysCache::new);
    private static final ThreadLocal<Boolean> IN_USE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    static ArraysCache getCache()
    {
        if (Boolean.TRUE.equals(IN_USE.get()))
        {
            // Nested biome call on the same thread: use a temporary cache.
            return new ArraysCache();
        }
        ArraysCache cache = CACHE.get();
        IN_USE.set(Boolean.TRUE);
        return cache;
    }

    static void releaseCache(ArraysCache cache)
    {
        if (cache != null)
        {
            // Reset the array stack bounds; otherwise the thread-local cache leaks
            // slots until smallArraysNext overruns the 128-slot small array pool.
            cache.release();
        }
        if (cache == CACHE.get())
        {
            IN_USE.set(Boolean.FALSE);
        }
    }

    private ArraysCacheManager()
    {
    }
}
