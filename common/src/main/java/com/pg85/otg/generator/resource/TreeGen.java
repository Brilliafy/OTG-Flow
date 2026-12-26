package com.pg85.otg.generator.resource;

import com.pg85.otg.OTG;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.configuration.ConfigFunction;
import com.pg85.otg.configuration.biome.BiomeConfig;
import com.pg85.otg.customobjects.CustomObject;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.logging.LogMarker;
import com.pg85.otg.util.ChunkCoordinate;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class TreeGen extends Resource
{
    private final List<Integer> treeChances;
    private final int[] treeChancesArr;
    private final List<String> treeNames;
    private volatile CustomObject[] treeObjects;
    private volatile int[] treeObjectMinChances;
    private volatile int[] treeObjectMaxChances;
    private volatile boolean treesLoaded = false;

    // Lock-free TreeGen sub-phase profiling (read by WorldFlow Diag via reflection).
    public static final java.util.concurrent.atomic.LongAdder PROF_CALLS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder PROF_SUCCESS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder PROF_NANOS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.AtomicLong PROF_MAX_NANOS = new java.util.concurrent.atomic.AtomicLong();
    public static volatile String PROF_SLOWEST_TREE = "none";
    // Per-tree lock-free stats: [calls, ok, totalNanos]
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.LongAdder[]> PROF_BY_TREE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static java.util.concurrent.atomic.LongAdder[] treeStats(String name)
    {
        java.util.concurrent.atomic.LongAdder[] arr = PROF_BY_TREE.get(name);
        if (arr == null && PROF_BY_TREE.size() < 512)
        {
            arr = PROF_BY_TREE.computeIfAbsent(name, k -> new java.util.concurrent.atomic.LongAdder[] {
                    new java.util.concurrent.atomic.LongAdder(),
                    new java.util.concurrent.atomic.LongAdder(),
                    new java.util.concurrent.atomic.LongAdder()
            });
        }
        return arr;
    }

    public static String snapshotTreeMetrics()
    {
        long calls = PROF_CALLS.sum();
        long ok = PROF_SUCCESS.sum();
        long ms = PROF_NANOS.sum() / 1_000_000L;
        double avg = calls > 0 ? (PROF_NANOS.sum() / 1_000_000.0) / calls : 0.0;
        StringBuilder top = new StringBuilder();
        if (!PROF_BY_TREE.isEmpty())
        {
            java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.LongAdder[]>> list =
                    new java.util.ArrayList<>(PROF_BY_TREE.entrySet());
            list.sort((a, b) -> Long.compare(b.getValue()[2].sum(), a.getValue()[2].sum()));
            int limit = Math.min(5, list.size());
            top.append(" top=[");
            for (int i = 0; i < limit; i++)
            {
                if (i > 0) top.append(", ");
                java.util.Map.Entry<String, java.util.concurrent.atomic.LongAdder[]> e = list.get(i);
                java.util.concurrent.atomic.LongAdder[] v = e.getValue();
                top.append(e.getKey()).append(':')
                        .append(v[2].sum() / 1_000_000L).append("ms(")
                        .append(v[1].sum()).append('/').append(v[0].sum()).append(')');
            }
            top.append(']');
        }
        return String.format(java.util.Locale.ROOT,
                "calls=%d ok=%d tot=%dms avg=%.2fms max=%.1fms slowest=%s%s",
                calls, ok, ms, avg, PROF_MAX_NANOS.get() / 1_000_000.0, PROF_SLOWEST_TREE, top.toString());
    }

    public TreeGen(BiomeConfig biomeConfig, List<String> args) throws InvalidConfigException
    {
        super(biomeConfig);
        assureSize(3, args);

        frequency = readInt(args.get(0), 1, 100);

        treeNames = new ArrayList<String>();
        treeChances = new ArrayList<Integer>();

        for (int i = 1; i < args.size() - 1; i += 2)
        {
            treeNames.add(args.get(i));
            treeChances.add(readInt(args.get(i + 1), 1, 100));
        }
        int[] chances = new int[treeChances.size()];
        for (int i = 0; i < chances.length; i++)
        {
            chances[i] = treeChances.get(i);
        }
        treeChancesArr = chances;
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
        final TreeGen compare = (TreeGen) other;
        return (this.treeNames == null ? this.treeNames == compare.treeNames
                        : this.treeNames.equals(compare.treeNames))
                && (this.treeChances == null ? this.treeChances == compare.treeChances
                        : this.treeChances.equals(compare.treeChances));
    }

    @Override
    public int getPriority()
    {
        return -31;
    }

    @Override
    public int hashCode()
    {
        int hash = 3;
        hash = 53 * hash + super.hashCode();
        hash = 53 * hash + (this.treeNames != null ? this.treeNames.hashCode() : 0);
        hash = 53 * hash + (this.treeChances != null ? this.treeChances.hashCode() : 0);
        return hash;
    }

    @Override
    public boolean isAnalogousTo(ConfigFunction<BiomeConfig> other)
    {
        if (getClass() == other.getClass())
        {
            try
            {
                TreeGen otherO = (TreeGen) other;
                return otherO.treeNames.size() == this.treeNames.size() && otherO.treeNames.containsAll(this.treeNames);
            }
            catch (Exception ex)
            {
                OTG.log(LogMarker.WARN, ex.getMessage());
            }
        }
        return false;
    }

    @Override
    public String toString()
    {
        String output = "Tree(" + frequency;
        for (int i = 0; i < treeNames.size(); i++)
        {
            output += "," + treeNames.get(i) + "," + treeChances.get(i);
        }
        return output + ")";
    }

    @Override
    public void spawn(LocalWorld world, Random random, boolean villageInChunk, int x, int z, ChunkCoordinate chunkBeingPopulated)
    {
        // Left blank, as spawnInChunk already handles this
    }
    
	// TODO: Could this cause problems for developer mode / flushcache, trees not updating during a session?
    private void loadTrees(String worldName)
    {
        if (this.treesLoaded)
        {
            return;
        }
        synchronized (this)
        {
            if (this.treesLoaded)
            {
                return;
            }
            int count = this.treeNames.size();
            CustomObject[] objects = new CustomObject[count];
            int[] minChances = new int[count];
            int[] maxChances = new int[count];
            for (int treeNumber = 0; treeNumber < count; treeNumber++)
            {
                String treeName = this.treeNames.get(treeNumber);
                int minHeight = -1;
                int maxHeight = -1;
                minChances[treeNumber] = minHeight;
                maxChances[treeNumber] = maxHeight;
                CustomObject tree;
                if (treeName.contains("("))
                {
                    String[] params = treeName.replace(")", "").split("\\(");
                    treeName = params[0];
                    tree = OTG.getCustomObjectManager().getGlobalObjects().getObjectByName(treeName, worldName);
                    objects[treeNumber] = tree;
                    if (tree == null)
                    {
                        if (OTG.getPluginConfig().spawnLog)
                        {
                            OTG.log(LogMarker.WARN, "Error: Could not find BO3 for Tree, BO3: " + this.treeNames.get(treeNumber));
                        }
                        continue;
                    }
                    params = params[1].split(";");
                    String sMinHeight = params[0].toLowerCase().replace("minheight=", "");
                    String sMaxHeight = params[1].toLowerCase().replace("maxheight=", "");
                    try
                    {
                        minChances[treeNumber] = Integer.parseInt(sMinHeight);
                        maxChances[treeNumber] = Integer.parseInt(sMaxHeight);
                    } catch (NumberFormatException ignored)
                    {
                    }
                } else {
                    tree = OTG.getCustomObjectManager().getGlobalObjects().getObjectByName(treeName, worldName);
                    objects[treeNumber] = tree;
                    if (tree == null && OTG.getPluginConfig().spawnLog)
                    {
                        OTG.log(LogMarker.WARN, "Error: Could not find BO3 for Tree, BO3: " + this.treeNames.get(treeNumber));
                    }
                }
            }
            this.treeObjects = objects;
            this.treeObjectMinChances = minChances;
            this.treeObjectMaxChances = maxChances;
            this.treesLoaded = true;
        }
    }
    
    @Override
    protected void spawnInChunk(LocalWorld world, Random random, boolean villageInChunk, ChunkCoordinate chunkCoord)
    {    	   	
    	// TODO: Make sure we stay within population bounds, anything outside won't be spawned (unless it's in an existing chunk).
    	
    	loadTrees(world.getName());
    	
    	final int[] chances = this.treeChancesArr;
    	final CustomObject[] objs = this.treeObjects;
    	final int[] minH = this.treeObjectMinChances;
    	final int[] maxH = this.treeObjectMaxChances;
    	final int count = chances.length;
    	final int baseX = chunkCoord.getBlockXCenter();
    	final int baseZ = chunkCoord.getBlockZCenter();

        for (int i = 0; i < frequency; i++)
        {        	
            for (int treeNumber = 0; treeNumber < count; treeNumber++)
            {           	            
                if (random.nextInt(100) < chances[treeNumber])
                {                	
                    int x = baseX + random.nextInt(ChunkCoordinate.CHUNK_SIZE);
                    int z = baseZ + random.nextInt(ChunkCoordinate.CHUNK_SIZE);               	
                    
                    CustomObject tree = objs[treeNumber];
                    if (tree != null)
                    {
                        PROF_CALLS.increment();
                        long t0 = System.nanoTime();
                        boolean spawned = tree.spawnAsTree(world, random, x, z, minH[treeNumber], maxH[treeNumber], chunkCoord);
                        long dur = System.nanoTime() - t0;
                        PROF_NANOS.add(dur);
                        java.util.concurrent.atomic.LongAdder[] ts = treeStats(tree.getName());
                        if (ts != null)
                        {
                            ts[0].increment();
                            if (spawned) ts[1].increment();
                            ts[2].add(dur);
                        }
                        long prevMax = PROF_MAX_NANOS.get();
                        if (dur > prevMax && PROF_MAX_NANOS.compareAndSet(prevMax, dur))
                        {
                            PROF_SLOWEST_TREE = tree.getName();
                        }
                        if (spawned)
                        {
                            PROF_SUCCESS.increment();
                            // Success!
                            break;
                        }
                    }
                }
            }
        }    		
    }	
}
