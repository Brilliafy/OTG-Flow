package com.pg85.otg.util;

import java.util.AbstractMap;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * O(1) bounded concurrent cache: atomic entry count, key-only FIFO queue (no entry-wrapper
 * allocation per insert), null-safe sentinel, and batched eviction to 80% capacity.
 */
public final class BoundedConcurrentCache<K, V> extends AbstractMap<K, V> {
    private static final Object NULL_SENTINEL = new Object();
    private final ConcurrentHashMap<K, Object> map = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<K> order = new ConcurrentLinkedQueue<>();
    private final AtomicInteger count = new AtomicInteger(0);
    private final AtomicBoolean evicting = new AtomicBoolean(false);
    private final int max;

    public BoundedConcurrentCache(int max) {
        this.max = Math.max(1, max);
    }

    @SuppressWarnings("unchecked")
    private static <V> V unwrap(Object v) {
        return v == NULL_SENTINEL ? null : (V) v;
    }

    @Override
    public V get(Object key) {
        return unwrap(this.map.get(key));
    }

    @Override
    public boolean containsKey(Object key) {
        return this.map.containsKey(key);
    }

    public V putIfAbsent(K key, V value) {
        Object wrapped = value == null ? NULL_SENTINEL : value;
        Object prev = this.map.putIfAbsent(key, wrapped);
        if (prev == null) {
            this.count.incrementAndGet();
            this.order.add(key);
            trimIfNeeded();
            return null;
        }
        return unwrap(prev);
    }

    @Override
    public V put(K key, V value) {
        Object wrapped = value == null ? NULL_SENTINEL : value;
        Object prev = this.map.put(key, wrapped);
        if (prev == null) {
            this.count.incrementAndGet();
            this.order.add(key);
            trimIfNeeded();
        }
        return unwrap(prev);
    }

    private void trimIfNeeded() {
        if (this.count.get() <= this.max) {
            return;
        }
        if (!this.evicting.compareAndSet(false, true)) {
            return;
        }
        try {
            int target = Math.max(1, (int) (this.max * 0.8d));
            int budget = Math.max(1, this.count.get() - target);
            while (this.count.get() > target && budget-- > 0) {
                K old = this.order.poll();
                if (old == null) {
                    break;
                }
                Object removed = this.map.remove(old);
                if (removed != null) {
                    this.count.decrementAndGet();
                }
            }
        } finally {
            this.evicting.set(false);
        }
        if (this.count.get() > this.max) {
            trimIfNeeded();
        }
    }

    @Override
    public V remove(Object key) {
        Object removed = this.map.remove(key);
        if (removed != null) {
            this.count.decrementAndGet();
        }
        return unwrap(removed);
    }

    @Override
    public int size() {
        return this.count.get();
    }

    @Override
    public void clear() {
        this.map.clear();
        this.order.clear();
        this.count.set(0);
    }

    @Override
    public Collection<V> values() {
        java.util.ArrayList<V> out = new java.util.ArrayList<>(this.count.get());
        for (Object v : this.map.values()) {
            out.add(unwrap(v));
        }
        return out;
    }

    @Override
    public Set<K> keySet() {
        return this.map.keySet();
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        HashSet<Entry<K, V>> out = new HashSet<>(this.count.get());
        for (Entry<K, Object> e : this.map.entrySet()) {
            out.add(new AbstractMap.SimpleImmutableEntry<>(e.getKey(), unwrap(e.getValue())));
        }
        return out;
    }
}
