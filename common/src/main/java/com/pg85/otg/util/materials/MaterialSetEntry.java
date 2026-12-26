package com.pg85.otg.util.materials;

import com.pg85.otg.common.LocalMaterialData;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.util.bo3.Rotation;

/** Stock OTG 9.7 API compatibility class used by third-party OTG mixins. */
public class MaterialSetEntry
{
    public LocalMaterialData material;
    private final boolean includesBlockData;

    MaterialSetEntry(LocalMaterialData material, boolean includesBlockData)
    {
        this.material = material;
        this.includesBlockData = includesBlockData;
    }

    boolean includesBlockData()
    {
        return this.includesBlockData;
    }

    @Override
    public boolean equals(Object other)
    {
        if(other instanceof MaterialSetEntry)
        {
            return other.hashCode() == this.hashCode();
        }
        return false;
    }

    @Override
    public int hashCode()
    {
        return this.includesBlockData ? this.material.hashCode() : this.material.getBlockId();
    }

    public void parseForWorld(LocalWorld world)
    {
        LocalMaterialData parsed = this.material.parseForWorld(world);
        if(parsed != null)
        {
            this.material = parsed;
        }
    }

    @Override
    public String toString()
    {
        return this.material.toString();
    }

    MaterialSetEntry rotate()
    {
        if(!this.includesBlockData)
        {
            return new MaterialSetEntry(this.material, false);
        }
        return new MaterialSetEntry(this.material.rotate(Rotation.WEST), true);
    }
}
