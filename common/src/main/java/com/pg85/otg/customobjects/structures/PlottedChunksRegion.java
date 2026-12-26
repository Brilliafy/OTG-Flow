package com.pg85.otg.customobjects.structures;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

import com.pg85.otg.OTG;
import com.pg85.otg.logging.LogMarker;

public class PlottedChunksRegion
{
    private final AtomicLong saveEpoch = new AtomicLong();
    private volatile long savedEpoch = 0L;
    private final AtomicIntegerArray plottedChunks = new AtomicIntegerArray(CustomStructureCache.REGION_SIZE * CustomStructureCache.REGION_SIZE);

    public boolean requiresSave()
    {
        return this.saveEpoch.get() != this.savedEpoch;
    }

    public void markSaved()
    {
        this.savedEpoch = this.saveEpoch.get();
    }

    public boolean getChunk(int internalX, int internalZ)
    {
        return this.plottedChunks.get(internalX * CustomStructureCache.REGION_SIZE + internalZ) != 0;
    }

    public void setChunk(int internalX, int internalZ)
    {
        int idx = internalX * CustomStructureCache.REGION_SIZE + internalZ;
        if (this.plottedChunks.compareAndSet(idx, 0, 1))
        {
            this.saveEpoch.incrementAndGet();
        }
    }

    public void write(DataOutput out) throws IOException
    {
        write(out, this);
    }

    public static void write(DataOutput out, PlottedChunksRegion region) throws IOException
    {
        out.writeInt(1); // version
        out.writeInt(CustomStructureCache.REGION_SIZE);
        for(int i = 0; i < region.plottedChunks.length(); i++)
        {
            out.writeBoolean(region.plottedChunks.get(i) != 0);
        }
    }

    public static PlottedChunksRegion read(DataInput in) throws IOException
    {
        in.readInt(); // version
        PlottedChunksRegion region = new PlottedChunksRegion();
        if(in.readInt() != CustomStructureCache.REGION_SIZE)
        {
            OTG.log(LogMarker.INFO, "PlottedChunks region files were corrupted or exported with an incompatible version of OTG, ignoring.");
            for (int i = 0; i < region.plottedChunks.length(); i++)
            {
                region.plottedChunks.set(i, 1);
            }
        }
        else
        {
            for(int i = 0; i < region.plottedChunks.length(); i++)
            {
                region.plottedChunks.set(i, in.readBoolean() ? 1 : 0);
            }
        }
        return region;
    }
}
