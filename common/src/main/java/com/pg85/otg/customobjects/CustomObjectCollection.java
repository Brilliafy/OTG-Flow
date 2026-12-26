package com.pg85.otg.customobjects;

import com.pg85.otg.OTG;
import com.pg85.otg.configuration.standard.PluginStandardValues;
import com.pg85.otg.logging.LogMarker;
import com.pg85.otg.util.minecraft.defaults.TreeType;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe custom object registry with lock-free cache reads and per-object load locks.
 * Disk I/O and BO3/BO4 parsing never hold the global {@code indexingFilesLock}.
 */
public class CustomObjectCollection
{
    private final Object indexingFilesLock = new Object();

    private final ConcurrentHashMap<String, CustomObject> objectsByNameGlobalObjects = new ConcurrentHashMap<String, CustomObject>();
    private final Set<String> objectsNotFoundGlobalObjects = ConcurrentHashMap.newKeySet();

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, CustomObject>> objectsByNamePerWorld = new ConcurrentHashMap<String, ConcurrentHashMap<String, CustomObject>>();
    private final ConcurrentHashMap<String, Set<String>> objectsNotFoundPerWorld = new ConcurrentHashMap<String, Set<String>>();

    private volatile HashMap<String, File> customObjectFilesGlobalObjects = null;
    private final ConcurrentHashMap<String, HashMap<String, File>> customObjectFilesPerWorld = new ConcurrentHashMap<String, HashMap<String, File>>();

    // Per-object load monitors (supports recursive sub-object loading without CHM.computeIfAbsent deadlock).
    private final ConcurrentHashMap<String, Object> loadLocks = new ConcurrentHashMap<String, Object>();

    // Lock-free telemetry counters (read via reflection by WorldFlow Diag).
    public static final AtomicLong OBJ_HITS = new AtomicLong();
    public static final AtomicLong OBJ_MISSES = new AtomicLong();
    public static final AtomicLong OBJ_NOT_FOUND_HITS = new AtomicLong();
    public static final AtomicLong OBJ_LOAD_NANOS = new AtomicLong();
    public static final AtomicLong OBJ_MAX_LOAD_NANOS = new AtomicLong();
    public static final AtomicLong OBJ_WAIT_NANOS = new AtomicLong();
    public static final AtomicLong OBJ_MAX_WAIT_NANOS = new AtomicLong();

    private static final long SLOW_LOG_NANOS = 50_000_000L;

    public static String snapshotMetrics()
    {
        long hits = OBJ_HITS.get();
        long misses = OBJ_MISSES.get();
        long loadNs = OBJ_LOAD_NANOS.get();
        long maxLoadNs = OBJ_MAX_LOAD_NANOS.get();
        long waitNs = OBJ_WAIT_NANOS.get();
        long maxWaitNs = OBJ_MAX_WAIT_NANOS.get();
        return String.format(Locale.ROOT,
                "hit=%d miss=%d nf=%d loadTot=%.0fms loadMax=%.1fms waitTot=%.0fms waitMax=%.1fms",
                hits, misses, OBJ_NOT_FOUND_HITS.get(),
                loadNs / 1_000_000.0, maxLoadNs / 1_000_000.0,
                waitNs / 1_000_000.0, maxWaitNs / 1_000_000.0);
    }

    private CustomObject loadObject(File file, String worldName)
    {
        long t0 = System.nanoTime();
        CustomObject object = null;
        try
        {
            if (file.isFile())
            {
                String fileName = file.getName();
                int index = fileName.lastIndexOf('.');
                if (index != -1)
                {
                    String objectType = fileName.substring(index + 1);
                    String objectName = fileName.substring(0, index);

                    CustomObjectLoader loader = OTG.getCustomObjectManager().getObjectLoaders().get(
                            objectType.toLowerCase());
                    if (loader != null)
                    {
                        object = loader.loadFromFile(objectName, file);
                        addToObjectList(worldName, object);

                        if (!object.onEnable() || !object.loadChecks())
                        {
                            removeLoadedObject(worldName, object);

                            // Skip redundant re-read/re-parse when the file was already loaded as bo4.
                            if ("bo4".equalsIgnoreCase(objectType))
                            {
                                return null;
                            }

                            // Try bo4 fallback
                            loader = OTG.getCustomObjectManager().getObjectLoaders().get("bo4");
                            if (loader != null)
                            {
                                object = loader.loadFromFile(objectName, file);
                                addToObjectList(worldName, object);

                                if (!object.onEnable() || !object.loadChecks())
                                {
                                    removeLoadedObject(worldName, object);
                                    return null;
                                }
                            }
                        }
                    }
                }
            } else {
                OTG.log(LogMarker.FATAL, "Given path does not exist: " + file.getAbsolutePath());
                throw new RuntimeException("Given path does not exist: " + file.getAbsolutePath());
            }
            return object;
        }
        finally
        {
            long dur = System.nanoTime() - t0;
            OBJ_LOAD_NANOS.addAndGet(dur);
            OBJ_MAX_LOAD_NANOS.accumulateAndGet(dur, Math::max);
            if (dur >= SLOW_LOG_NANOS && OTG.getPluginConfig().spawnLog)
            {
                OTG.log(LogMarker.INFO, String.format(Locale.ROOT,
                        "[OTG-Flow SlowObj] load=%.1fms file=%s world=%s thread=%s",
                        dur / 1_000_000.0, file.getName(), worldName, Thread.currentThread().getName()));
            }
        }
    }

    private void addToObjectList(String worldName, CustomObject object)
    {
        // Removed unused CopyOnWriteArrayList tracking (O(N^2) copy on every BO3/BO4 load).
    }

    private void removeLoadedObject(String worldName, CustomObject object)
    {
        if (worldName != null)
        {
            ConcurrentHashMap<String, CustomObject> worldObjectsByName = objectsByNamePerWorld.get(worldName);
            if (worldObjectsByName != null)
            {
                worldObjectsByName.remove(toLowerIfNeeded(object.getName()));
            }
        }
    }

    private static String toLowerIfNeeded(String s)
    {
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c >= 128)
            {
                return s.toLowerCase(Locale.ROOT);
            }
        }
        return s;
    }

    /**
     * Adds an object to the list of loaded objects. If an object with the same name
     * (case insensitive) already exists, nothing happens.
     */
    public void addLoadedGlobalObject(CustomObject object)
    {
        objectsByNameGlobalObjects.putIfAbsent(toLowerIfNeeded(object.getName()), object);
    }

    public void unloadCustomObjectFiles()
    {
        synchronized (indexingFilesLock)
        {
            objectsByNameGlobalObjects.clear();
            objectsNotFoundGlobalObjects.clear();

            objectsByNamePerWorld.clear();
            objectsNotFoundPerWorld.clear();
            loadLocks.clear();
        }
    }

    public void reloadCustomObjectFiles()
    {
        synchronized (indexingFilesLock)
        {
            objectsByNameGlobalObjects.clear();
            objectsNotFoundGlobalObjects.clear();

            objectsByNamePerWorld.clear();
            objectsNotFoundPerWorld.clear();

            customObjectFilesGlobalObjects = null;
            customObjectFilesPerWorld.clear();
            loadLocks.clear();
        }
    }

    public ArrayList<String> getAllBONamesForWorld(String worldName)
    {
        HashMap<String, File> files = customObjectFilesPerWorld.get(worldName);
        return files == null ? null : new ArrayList<String>(files.keySet());
    }

    public CustomObject getObjectByName(String name, String worldName)
    {
        return getObjectByName(name, worldName, true);
    }

    public void indexGlobalObjectsFolder()
    {
        if (customObjectFilesGlobalObjects != null)
        {
            return;
        }
        synchronized (indexingFilesLock)
        {
            if (customObjectFilesGlobalObjects == null)
            {
                OTG.log(LogMarker.INFO, "Indexing GlobalObjects folder.");
                HashMap<String, File> map = new HashMap<String, File>();
                if (new File(OTG.getEngine().getOTGRootFolder() + File.separator + "GlobalObjects").exists())
                {
                    indexAllCustomObjectFilesInDir(new File(OTG.getEngine().getOTGRootFolder() + File.separator + "GlobalObjects"), map);
                }

                // Add vanilla custom objects
                for (TreeType type : TreeType.values())
                {
                    addLoadedGlobalObject(new TreeObject(type));
                }
                customObjectFilesGlobalObjects = map;
                OTG.log(LogMarker.INFO, "GlobalObjects folder indexed.");
            }
        }
    }

    public void indexWorldObjectsFolder(String worldName)
    {
        if (worldName == null || customObjectFilesPerWorld.containsKey(worldName))
        {
            return;
        }
        synchronized (indexingFilesLock)
        {
            if (!customObjectFilesPerWorld.containsKey(worldName))
            {
                OTG.log(LogMarker.INFO, "Indexing WorldObjects folder for world " + worldName);
                HashMap<String, File> worldCustomObjectFiles = new HashMap<String, File>();
                if (new File(OTG.getEngine().getOTGRootFolder() + File.separator + PluginStandardValues.PresetsDirectoryName + File.separator + worldName + File.separator + "WorldObjects").exists())
                {
                    indexAllCustomObjectFilesInDir(
                            new File(OTG.getEngine().getOTGRootFolder() + File.separator + PluginStandardValues.PresetsDirectoryName + File.separator + worldName + File.separator + "WorldObjects"),
                            worldCustomObjectFiles);
                }
                customObjectFilesPerWorld.put(worldName, worldCustomObjectFiles);
                OTG.log(LogMarker.INFO, "WorldObjects folder for world " + worldName + " indexed.");
            }
        }
    }

    /**
     * Gets the object with the given name.
     * Fast path is completely lock-free; disk loads synchronize only per-object key.
     */
    public CustomObject getObjectByName(String name, String worldName, boolean searchGlobalObjects)
    {
        worldName = worldName == null ? null : OTG.getEngine().getPresetName(worldName);
        if (worldName != null && worldName.equals("overworld"))
        {
            worldName = OTG.getEngine().getPresetName("overworld");
        }
        final String lowerName = toLowerIfNeeded(name);

        // 1. Lock-free fast path
        CustomObject object = lookupCached(lowerName, worldName, searchGlobalObjects);
        if (object != null)
        {
            OBJ_HITS.incrementAndGet();
            return object;
        }

        if (lowerName.equals("useworld") || lowerName.equals("useworldall")
                || lowerName.equals("usebiome") || lowerName.equals("usebiomeall"))
        {
            return null;
        }

        boolean bSearchedWorldObjects = false;
        if (worldName != null)
        {
            Set<String> nfWorld = objectsNotFoundPerWorld.get(worldName);
            if (nfWorld != null && nfWorld.contains(lowerName))
            {
                bSearchedWorldObjects = true;
            }
        }
        boolean bSearchedGlobalObjects = objectsNotFoundGlobalObjects.contains(lowerName);
        if ((!searchGlobalObjects || bSearchedGlobalObjects) && (worldName == null || bSearchedWorldObjects))
        {
            OBJ_NOT_FOUND_HITS.incrementAndGet();
            return null;
        }

        // 2. Ensure directories are indexed (no-op fast path after first init)
        indexGlobalObjectsFolder();
        indexWorldObjectsFolder(worldName);

        // 3. Per-object load lock so distinct BO3/BO4 files parse in true parallel
        OBJ_MISSES.incrementAndGet();
        String lockKey = (worldName != null ? worldName : "") + "\0" + lowerName;
        Object keyLock = loadLocks.computeIfAbsent(lockKey, k -> new Object());
        long waitStart = System.nanoTime();
        synchronized (keyLock)
        {
            long waited = System.nanoTime() - waitStart;
            if (waited > 100_000L)
            {
                OBJ_WAIT_NANOS.addAndGet(waited);
                OBJ_MAX_WAIT_NANOS.accumulateAndGet(waited, Math::max);
                if (waited >= SLOW_LOG_NANOS && OTG.getPluginConfig().spawnLog)
                {
                    OTG.log(LogMarker.INFO, String.format(Locale.ROOT,
                            "[OTG-Flow SlowObjWait] wait=%.1fms obj=%s world=%s thread=%s",
                            waited / 1_000_000.0, lowerName, worldName, Thread.currentThread().getName()));
                }
            }

            // Re-check cache after acquiring per-object lock
            object = lookupCached(lowerName, worldName, searchGlobalObjects);
            if (object != null)
            {
                return object;
            }

            // Search WorldObjects
            if (worldName != null && !bSearchedWorldObjects)
            {
                Set<String> nfWorld = objectsNotFoundPerWorld.computeIfAbsent(worldName, k -> ConcurrentHashMap.newKeySet());
                if (!nfWorld.contains(lowerName))
                {
                    HashMap<String, File> worldCustomObjectFiles = customObjectFilesPerWorld.get(worldName);
                    if (worldCustomObjectFiles != null)
                    {
                        File searchForFile = worldCustomObjectFiles.get(lowerName);
                        if (searchForFile != null)
                        {
                            object = loadObject(searchForFile, worldName);
                            if (object != null)
                            {
                                ConcurrentHashMap<String, CustomObject> worldObjectsByName = objectsByNamePerWorld.computeIfAbsent(
                                        worldName, k -> new ConcurrentHashMap<String, CustomObject>());
                                worldObjectsByName.put(lowerName, object);
                                return object;
                            } else {
                                if (OTG.getPluginConfig().spawnLog)
                                {
                                    OTG.log(LogMarker.WARN,
                                            "Could not load BO2/BO3, it probably contains errors: " + searchForFile);
                                }
                                return null;
                            }
                        }
                    }
                    nfWorld.add(lowerName);
                }
            }

            // Search GlobalObjects
            if (searchGlobalObjects && !bSearchedGlobalObjects && !objectsNotFoundGlobalObjects.contains(lowerName))
            {
                object = objectsByNameGlobalObjects.get(lowerName);
                if (object != null)
                {
                    return object;
                }

                HashMap<String, File> globalFiles = customObjectFilesGlobalObjects;
                File searchForFile = globalFiles != null ? globalFiles.get(lowerName) : null;
                if (searchForFile != null)
                {
                    object = loadObject(searchForFile, worldName);
                    if (object != null)
                    {
                        objectsByNameGlobalObjects.put(lowerName, object);
                        return object;
                    } else {
                        if (OTG.getPluginConfig().spawnLog)
                        {
                            OTG.log(LogMarker.WARN,
                                    "Could not load BO2/BO3, it probably contains errors: " + searchForFile);
                        }
                        return null;
                    }
                }

                objectsNotFoundGlobalObjects.add(lowerName);
            }
        }

        if (OTG.getPluginConfig().spawnLog)
        {
            OTG.log(LogMarker.WARN,
                    "Could not find BO2/BO3 " + name + " in GlobalObjects " + (worldName != null ? "and WorldObjects" : "") + " directory " + (worldName != null ? "for world " + worldName : "") + ".");
        }

        return null;
    }

    private CustomObject lookupCached(String lowerName, String worldName, boolean searchGlobalObjects)
    {
        if (worldName != null)
        {
            ConcurrentHashMap<String, CustomObject> worldObjectsByName = objectsByNamePerWorld.get(worldName);
            if (worldObjectsByName != null)
            {
                CustomObject obj = worldObjectsByName.get(lowerName);
                if (obj != null)
                {
                    return obj;
                }
            }
            if (searchGlobalObjects)
            {
                Set<String> nfWorld = objectsNotFoundPerWorld.get(worldName);
                if (nfWorld != null && nfWorld.contains(lowerName))
                {
                    return objectsByNameGlobalObjects.get(lowerName);
                }
            }
            return null;
        }
        return searchGlobalObjects ? objectsByNameGlobalObjects.get(lowerName) : null;
    }

    private void indexAllCustomObjectFilesInDir(File searchDir, HashMap<String, File> customObjectFiles)
    {
        if (searchDir.exists())
        {
            if (searchDir.isDirectory())
            {
                File[] files = searchDir.listFiles();
                if (files == null)
                {
                    return;
                }
                for (File fileInDir : files)
                {
                    if (fileInDir.isDirectory())
                    {
                        indexAllCustomObjectFilesInDir(fileInDir, customObjectFiles);
                    } else
                    {
                        String lower = fileInDir.getName().toLowerCase();
                        if (lower.endsWith(".bo4data") || lower.endsWith(".bo4") || lower.endsWith(".bo3") || lower.endsWith(".bo2"))
                        {
                            String key = lower.replace(".bo4data", "").replace(".bo4", "").replace(".bo3", "").replace(".bo2", "");
                            if (lower.endsWith(".bo4data") || !customObjectFiles.containsKey(key))
                            {
                                customObjectFiles.put(key, fileInDir);
                            } else {
                                if (OTG.getPluginConfig().spawnLog)
                                {
                                    OTG.log(LogMarker.WARN, "Duplicate file found: " + fileInDir.getName() + ".");
                                }
                            }
                        }
                    }
                }
            } else {
                String lower = searchDir.getName().toLowerCase();
                if (lower.endsWith(".bo4data") || lower.endsWith(".bo4") || lower.endsWith(".bo3") || lower.endsWith(".bo2"))
                {
                    String key = lower.replace(".bo4data", "").replace(".bo4", "").replace(".bo3", "").replace(".bo2", "");
                    if (lower.endsWith(".bo4data") || !customObjectFiles.containsKey(key))
                    {
                        customObjectFiles.put(key, searchDir);
                    } else {
                        if (OTG.getPluginConfig().spawnLog)
                        {
                            OTG.log(LogMarker.WARN, "Duplicate file found: " + searchDir.getName() + ".");
                        }
                    }
                }
            }
        }
    }
}
