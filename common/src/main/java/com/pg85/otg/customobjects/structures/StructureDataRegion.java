package com.pg85.otg.customobjects.structures;

import static com.pg85.otg.customobjects.structures.CustomStructureCache.REGION_SIZE;

import java.util.AbstractMap.SimpleEntry;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.pg85.otg.util.ChunkCoordinate;

public class StructureDataRegion
{
    private final AtomicLong saveEpoch = new AtomicLong();
    private volatile long savedEpoch = 0L;
    private final AtomicReferenceArray<CustomStructure> structures = new AtomicReferenceArray<>(REGION_SIZE * REGION_SIZE);

    public boolean requiresSave()
    {
        return this.saveEpoch.get() != this.savedEpoch;
    }

    public void markSaved()
    {
        this.savedEpoch = this.saveEpoch.get();
    }

    public void markSaveRequired()
    {
        this.saveEpoch.incrementAndGet();
    }

    public CustomStructure getStructure(int internalX, int internalZ)
    {
        return this.structures.get(internalX * REGION_SIZE + internalZ);
    }

    public void setStructure(int internalX, int internalZ, CustomStructure structure, boolean requiresSave)
    {
        this.structures.set(internalX * REGION_SIZE + internalZ, structure);
        if (requiresSave)
        {
            this.saveEpoch.incrementAndGet();
        }
    }

    public boolean compareAndSetStructure(int internalX, int internalZ, CustomStructure expect, CustomStructure update, boolean requiresSave)
    {
        boolean ok = this.structures.compareAndSet(internalX * REGION_SIZE + internalZ, expect, update);
        if (ok && requiresSave)
        {
            this.saveEpoch.incrementAndGet();
        }
        return ok;
    }

    // Returns world chunk coordinates (not region-internal coordinates) for each structure in this region.
    public Stream<Map.Entry<ChunkCoordinate, CustomStructure>> getStructures(ChunkCoordinate regionCoord)
    {
        int baseX = regionCoord.getChunkX() * REGION_SIZE;
        int baseZ = regionCoord.getChunkZ() * REGION_SIZE;
        return IntStream.range(0, REGION_SIZE * REGION_SIZE)
                .<Map.Entry<ChunkCoordinate, CustomStructure>>mapToObj(i -> {
                    CustomStructure s = this.structures.get(i);
                    return s == null ? null : new SimpleEntry<>(ChunkCoordinate.fromChunkCoords(baseX + i / REGION_SIZE, baseZ + i % REGION_SIZE), s);
                })
                .filter(e -> e != null);
    }
}
