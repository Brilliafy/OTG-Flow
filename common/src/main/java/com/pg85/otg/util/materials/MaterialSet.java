package com.pg85.otg.util.materials;

import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.pg85.otg.OTGEngine;
import com.pg85.otg.common.LocalMaterialData;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.util.bo3.Rotation;
import com.pg85.otg.util.helpers.StringHelper;
import com.pg85.otg.util.minecraft.defaults.DefaultMaterial;

import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;

/**
 * A material set that accepts special values such as "All" or "Solid". These
 * special values make it almost impossible to know which materials are in
 * this set, and as such, this set can't be iterated over and its size remains
 * unknown.
 */
public class MaterialSet
{
    enum Mode
    {
        ALL
        {
            @Override
            boolean contains(LocalMaterialData material)
            {
                return true;
            }

            @Override
            boolean contains(MaterialSet set, LocalMaterialData material)
            {
                return true;
            }
        },
        SOLID
        {
            @Override
            boolean contains(LocalMaterialData material)
            {
                return material.isSolid();
            }

            @Override
            boolean contains(MaterialSet set, LocalMaterialData material)
            {
                return material.isSolid() || DEFAULT.contains(set, material);
            }
        },
        NON_SOLID
        {
            @Override
            boolean contains(LocalMaterialData material)
            {
                return !material.isSolid();
            }

            @Override
            boolean contains(MaterialSet set, LocalMaterialData material)
            {
                return !material.isSolid() || DEFAULT.contains(set, material);
            }
        },
        DEFAULT
        {
            @Override
            boolean contains(LocalMaterialData material)
            {
                return false;
            }

            @Override
            boolean contains(MaterialSet set, LocalMaterialData material)
            {
                Reference2IntMap<LocalMaterialData> current = set.worldflow$currentMap();
                return (current.getInt(material.withoutBlockData()) & (1 << material.getBlockData())) != 0;
            }
        };

        abstract boolean contains(LocalMaterialData material);

        abstract boolean contains(MaterialSet set, LocalMaterialData material);
    }

    /**
     * Keyword that adds all materials to the set when used in
     * {@link #parseAndAdd(String)}.
     */
    private static final String ALL_MATERIALS = "All";

    /**
     * Keyword that adds all solid materials to the set when used in
     * {@link #parseAndAdd(String)}.
     */
    public static final String SOLID_MATERIALS = "Solid";

    /**
     * Keyword that adds all non solid materials to the set when used in
     * {@link #parseAndAdd(String)}.
     */
    private static final String NON_SOLID_MATERIALS = "NonSolid";

    private static final ConcurrentHashMap<List<String>, MaterialSet> INSTANCES = new ConcurrentHashMap<>();
    private Mode mode = Mode.DEFAULT;
    private final Set<LocalMaterialData> wfMaterials = new LinkedHashSet<>();
    private final Reference2IntMap<LocalMaterialData> map = new Reference2IntOpenHashMap<>();
    private final Map<LocalMaterialData, MaterialSetEntry> wfEntries = new LinkedHashMap<>();
    /** Stock 9.7 public API: third-party OTG mixins iterate this field. */
    public Set<MaterialSetEntry> materials = new LinkedHashSet<MaterialSetEntry>();

    public MaterialSet()
    {

    }

    public static MaterialSet create(DefaultMaterial... materials)
    {
        if(materials.length == 0)
        {
            return _create(Collections.emptyList());
        }
        return _create(Arrays.stream(materials).map(DefaultMaterial::toString).collect(Collectors.toList()));
    }

    public static MaterialSet create(String... materials)
    {
        if(materials.length == 0)
        {
            return _create(Collections.emptyList());
        }
        return _create(Arrays.asList(materials.clone()));
    }

    public static MaterialSet create(List<String> materials)
    {
        if(materials.isEmpty())
        {
            return _create(Collections.emptyList());
        }
        return _create(Arrays.asList(materials.toArray(new String[materials.size()])));
    }

    private static MaterialSet _create(List<String> materials)
    {
        return INSTANCES.computeIfAbsent(materials, k -> {
            MaterialSet v = new MaterialSet();
            try
            {
                for(String material : k)
                {
                    v.parseAndAdd(material);
                }
            }
            catch(InvalidConfigException e)
            {
                throw new RuntimeException(e);
            }
            return v;
        });
    }

    /**
     * Adds the given material to the list.
     *
     * <p>If the material is "All", all
     * materials in existence are added to the list. If the material is
     * "Solid", all solid materials are added to the list. Otherwise,
     * {@link OTGEngine#readMaterial(String)} is used to read the
     * material.
     *
     * <p>If the material {@link StringHelper#specifiesBlockData(String)
     * specifies block data}, it will match only materials with exactly that
     * block data. If the material doesn't specify block data, it will match
     * materials with any block data.
     *
     * @param input The name of the material to add.
     * @throws InvalidConfigException If the name is invalid.
     */
    public void parseAndAdd(String input) throws InvalidConfigException
    {
        if(this.mode == Mode.ALL)
        {
            return;
        }
        if(input.equalsIgnoreCase(ALL_MATERIALS) || this.mode == Mode.SOLID && input.equalsIgnoreCase(SOLID_MATERIALS) || this.mode == Mode.NON_SOLID && input.equalsIgnoreCase(NON_SOLID_MATERIALS))
        {
            this.mode = Mode.ALL;
            this.wfMaterials.clear();
            this.map.clear();
            this.materials.clear();
            this.wfEntries.clear();
            return;
        }
        if(input.equalsIgnoreCase(SOLID_MATERIALS) && this.mode != Mode.SOLID)
        {
            this.mode = Mode.SOLID;
            if(this.removeMaterialsIf(this.mode::contains))
            {
                this.recomputeMap();
            }
            return;
        }
        if(input.equalsIgnoreCase(NON_SOLID_MATERIALS) && this.mode != Mode.NON_SOLID)
        {
            this.mode = Mode.NON_SOLID;
            if(this.removeMaterialsIf(this.mode::contains))
            {
                this.recomputeMap();
            }
            return;
        }

        LocalMaterialData material = MaterialHelper.readMaterial(input);
        if(!this.mode.contains(material))
        {
            if(this.wfMaterials.add(material))
            {
                this.computeMapEntry(material);
                MaterialSetEntry entry = new MaterialSetEntry(material, StringHelper.specifiesBlockData(input));
                this.wfEntries.put(material, entry);
                this.materials.add(entry);
            }
        }
    }

    private boolean removeMaterialsIf(java.util.function.Predicate<LocalMaterialData> predicate)
    {
        boolean removed = false;
        Iterator<LocalMaterialData> iterator = this.wfMaterials.iterator();
        while(iterator.hasNext())
        {
            LocalMaterialData material = iterator.next();
            if(predicate.test(material))
            {
                iterator.remove();
                MaterialSetEntry entry = this.wfEntries.remove(material);
                if(entry != null)
                {
                    this.materials.remove(entry);
                }
                removed = true;
            }
        }
        return removed;
    }

    private void recomputeMap()
    {
        this.map.clear();
        this.wfMaterials.forEach(this::computeMapEntry);
    }

    private void computeMapEntry(LocalMaterialData material)
    {
        if(material == null || material.isEmpty())
        {
            return;
        }
        LocalMaterialData k = material.withoutBlockData();
        int v = this.map.getInt(k);
        if((v & material.getBlockDataMask()) != material.getBlockDataMask())
        {
            this.map.put(k, v | material.getBlockDataMask());
        }
    }

    @Override
    public int hashCode()
    {
        int hash = 1;
        hash = 31 * hash + this.mode.hashCode();
        hash = 31 * hash + this.wfMaterials.hashCode();
        return hash;
    }

    @Override
    public boolean equals(Object obj)
    {
        if(obj == this)
        {
            return true;
        }
        if(!(obj instanceof MaterialSet))
        {
            return false;
        }
        MaterialSet other = (MaterialSet) obj;
        if(this.mode != other.mode)
        {
            return false;
        }
        if(!this.wfMaterials.equals(other.wfMaterials))
        {
            return false;
        }
        return true;
    }

    private static final class ParsedState
    {
        final Set<LocalMaterialData> materials = new LinkedHashSet<>();
        final Reference2IntMap<LocalMaterialData> map = new Reference2IntOpenHashMap<>();
    }

    private final java.util.concurrent.ConcurrentHashMap<LocalWorld, ParsedState> parsedByWorld =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ThreadLocal<Object[]> currentParsed = ThreadLocal.withInitial(() -> new Object[2]);
    private volatile LocalWorld lastWorld;
    private volatile ParsedState lastParsed;
    private volatile boolean multiWorld;

    private Reference2IntMap<LocalMaterialData> worldflow$currentMap()
    {
        if (!this.multiWorld)
        {
            ParsedState lp = this.lastParsed;
            if (lp != null)
            {
                return lp.map;
            }
        }
        Object[] current = this.currentParsed.get();
        ParsedState state = current[1] instanceof ParsedState ? (ParsedState) current[1] : null;
        if (state == null)
        {
            state = this.lastParsed;
        }
        return state != null ? state.map : this.map;
    }

    private ParsedState buildParsed(LocalWorld world)
    {
        ParsedState state = new ParsedState();
        for (LocalMaterialData material : this.wfMaterials)
        {
            LocalMaterialData replacement = material.parseForWorld(world);
            if (replacement == null)
            {
                replacement = material;
            }
            state.materials.add(replacement);
            if (!replacement.isEmpty())
            {
                LocalMaterialData key = replacement.withoutBlockData();
                int v = state.map.getInt(key);
                if ((v & replacement.getBlockDataMask()) != replacement.getBlockDataMask())
                {
                    state.map.put(key, v | replacement.getBlockDataMask());
                }
            }
        }
        return state;
    }

    public void parseForWorld(LocalWorld world)
    {
        if (world == null)
        {
            return;
        }
        if (!this.multiWorld && this.lastWorld == world && this.lastParsed != null)
        {
            return;
        }
        Object[] current = this.currentParsed.get();
        if (current[0] == world && current[1] instanceof ParsedState)
        {
            return;
        }
        ParsedState state = this.parsedByWorld.get(world);
        if (state == null)
        {
            ParsedState built = this.buildParsed(world);
            ParsedState prev = this.parsedByWorld.putIfAbsent(world, built);
            state = prev != null ? prev : built;
            if (this.parsedByWorld.size() > 1)
            {
                this.multiWorld = true;
            }
        }
        current[0] = world;
        current[1] = state;
        if (!this.multiWorld)
        {
            this.lastParsed = state;
            this.lastWorld = world;
        }
        // Keep stock-visible MaterialSetEntry state resolved for the active world.
        for(Map.Entry<LocalMaterialData, MaterialSetEntry> entry : this.wfEntries.entrySet())
        {
            LocalMaterialData replacement = entry.getKey().parseForWorld(world);
            entry.getValue().material = replacement != null ? replacement : entry.getKey();
        }
    }

    /**
     * Gets whether the specified material is in this collection. Returns
     * false if the material is null.
     *
     * @param material The material to check.
     * @return True if the material is in this set.
     */
    public boolean contains(LocalMaterialData material)
    {
        if(material == null || material.isEmpty())
        {
            return false;
        }
        return this.mode.contains(this, material);
    }

    /**
     * Returns a comma (",") seperated list of all materials in this set.
     * Keywords are left intact. No brackets ("[" or "]") are used at the
     * begin and end of the string.
     *
     * @return The string.
     */
    @Override
    public String toString()
    {
        Stream<String> prefix;
        switch(this.mode)
        {
            case ALL:
                return SOLID_MATERIALS;
            case SOLID:
                prefix = Stream.of(SOLID_MATERIALS);
                break;
            case NON_SOLID:
                prefix = Stream.of(NON_SOLID_MATERIALS);
                break;
            default:
                prefix = Stream.empty();
                break;
        }
        return Stream.concat(prefix, this.wfMaterials.stream().map(Object::toString)).collect(Collectors.joining(","));
    }

    /**
     * Gets a new material set where all blocks are rotated.
     *
     * @return The new material set.
     */
    /** Stock OTG 9.7 no-arg rotate (90 degrees clockwise). */
    public MaterialSet rotate()
    {
        return this.rotate(Rotation.WEST);
    }

    public MaterialSet rotate(Rotation rotation)
    {
        switch(rotation)
        {
            case NORTH:
                return this;
            case WEST:
            case SOUTH:
            case EAST:
                MaterialSet rotatedSet = new MaterialSet();
                rotatedSet.mode = this.mode;
                boolean rotatedEqualsThis = true;
                for(LocalMaterialData material : this.wfMaterials)
                {
                    LocalMaterialData rotatedMaterial = material.rotate(rotation);
                    MaterialSetEntry oldEntry = this.wfEntries.get(material);
                    MaterialSetEntry newEntry = new MaterialSetEntry(rotatedMaterial, oldEntry != null && oldEntry.includesBlockData());
                    rotatedSet.wfMaterials.add(rotatedMaterial);
                    rotatedSet.wfEntries.put(rotatedMaterial, newEntry);
                    rotatedSet.materials.add(newEntry);
                    if(rotatedMaterial != material)
                    {
                        rotatedEqualsThis = false;
                    }
                }
                if(rotatedEqualsThis)
                {
                    return this;
                }
                rotatedSet.recomputeMap();
                return rotatedSet;
            default:
                throw new IllegalArgumentException();
        }
    }
}
