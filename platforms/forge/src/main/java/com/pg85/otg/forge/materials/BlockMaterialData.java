package com.pg85.otg.forge.materials;

import com.pg85.otg.util.bo3.Rotation;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;

class BlockMaterialData extends ForgeMaterialData
{
    private static final java.util.concurrent.ConcurrentHashMap<Block, BlockMaterialData> INSTANCES = new java.util.concurrent.ConcurrentHashMap<>();
    private StateMaterialData withDefaultBlockData;
    private final Block block;

    private BlockMaterialData(Block block)
    {
        super(Block.getIdFromBlock(block));
        this.block = block;
    }

    static BlockMaterialData of(Block block)
    {
        return INSTANCES.computeIfAbsent(block, BlockMaterialData::new);
    }

    @Override
    public BlockMaterialData withoutBlockData()
    {
        return this;
    }

    @Override
    public StateMaterialData withBlockData()
    {
        return withDefaultBlockData();
    }

    @Override
    public StateMaterialData withDefaultBlockData()
    {
        StateMaterialData withDefaultBlockData;
        if((withDefaultBlockData = this.withDefaultBlockData) == null)
        {
            this.withDefaultBlockData = withDefaultBlockData = StateMaterialData.of(this.getBlockState());
        }
        return withDefaultBlockData;
    }

    @SuppressWarnings("deprecation")
    @Override
    public StateMaterialData withBlockData(int newData)
    {
        return StateMaterialData.of(this.block.getStateFromMeta(newData));
    }

    @Override
    public String getName()
    {
        if(this.defaultMaterial != null)
        {
            return this.defaultMaterial.name();
        }
        return Block.REGISTRY.getNameForObject(this.block).toString();
    }

    @Override
    public Block getBlock()
    {
        return this.block;
    }

    @Override
    public IBlockState getBlockState()
    {
        return this.block.getDefaultState();
    }

    @Override
    public byte getBlockData()
    {
        return 0;
    }

    @Override
    public int getBlockDataMask()
    {
        return -1;
    }

    @Override
    public BlockMaterialData rotate(Rotation rotation)
    {
        return this;
    }
}