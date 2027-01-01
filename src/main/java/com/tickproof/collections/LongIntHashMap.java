package com.tickproof.collections;

/**
 * Primitive open-addressed hash map: long key -> int value.
 *
 * Zero boxing, zero node allocation:
 *   - backed by power-of-2 long[] keys and int[] values
 *   - 0L is the empty sentinel (LOBSTER order IDs are positive)
 *   - max 50% load factor
 *   - linear probing with backward-shift deletion (no tombstones)
 *   - MurmurHash3 64-bit finalizer avoids clustering on sequential IDs
 */
public final class LongIntHashMap {
    private static final long EMPTY_KEY = 0L;
    private static final int MIN_CAPACITY = 16;

    private long[] keys;
    private int[] values;
    private int mask;
    private int size;
    private int threshold;

    public LongIntHashMap() {
        this(MIN_CAPACITY);
    }

    public LongIntHashMap(int expectedMaxEntries) {
        int cap = MIN_CAPACITY;
        long needed = (long) expectedMaxEntries * 2L;
        while (cap < needed) {
            cap <<= 1;
        }
        init(cap);
    }

    private void init(int capacity) {
        this.keys = new long[capacity];
        this.values = new int[capacity];
        this.mask = capacity - 1;
        this.threshold = capacity >>> 1; // 50% load factor
        this.size = 0;
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    private static int mix(long k) {
        k ^= k >>> 33;
        k *= 0xff51afd7ed558ccdL;
        k ^= k >>> 33;
        k *= 0xc4ceb9fe1a85ec53L;
        k ^= k >>> 33;
        return (int) k;
    }

    private int slot(long key) {
        return mix(key) & mask;
    }

    private static void checkKey(long key) {
        if (key == EMPTY_KEY) {
            throw new IllegalArgumentException("0L is reserved as the empty sentinel key");
        }
    }

    /** Returns -1 if the key is absent. */
    public int get(long key) {
        checkKey(key);
        int i = slot(key);
        while (true) {
            long k = keys[i];
            if (k == EMPTY_KEY) {
                return -1;
            }
            if (k == key) {
                return values[i];
            }
            i = (i + 1) & mask;
        }
    }

    public boolean containsKey(long key) {
        checkKey(key);
        int i = slot(key);
        while (true) {
            long k = keys[i];
            if (k == EMPTY_KEY) {
                return false;
            }
            if (k == key) {
                return true;
            }
            i = (i + 1) & mask;
        }
    }

    /** Returns the previous value, or -1 if the key was absent. */
    public int put(long key, int value) {
        checkKey(key);
        if (size >= threshold) {
            rehash(keys.length << 1);
        }
        int i = slot(key);
        while (true) {
            long k = keys[i];
            if (k == EMPTY_KEY) {
                keys[i] = key;
                values[i] = value;
                size++;
                return -1;
            }
            if (k == key) {
                int old = values[i];
                values[i] = value;
                return old;
            }
            i = (i + 1) & mask;
        }
    }

    /** Returns the removed value, or -1 if the key was absent. */
    public int remove(long key) {
        checkKey(key);
        int i = slot(key);
        while (true) {
            long k = keys[i];
            if (k == EMPTY_KEY) {
                return -1;
            }
            if (k == key) {
                int old = values[i];
                deleteAt(i);
                return old;
            }
            i = (i + 1) & mask;
        }
    }

    private void deleteAt(int hole) {
        size--;
        int j = (hole + 1) & mask;
        while (true) {
            long k = keys[j];
            if (k == EMPTY_KEY) {
                keys[hole] = EMPTY_KEY;
                return;
            }
            int home = mix(k) & mask;
            // Entry at j can shift back into hole iff hole lies on its probe path.
            if (((hole - home) & mask) < ((j - home) & mask)) {
                keys[hole] = k;
                values[hole] = values[j];
                hole = j;
            }
            j = (j + 1) & mask;
        }
    }

    private void rehash(int newCapacity) {
        long[] oldKeys = keys;
        int[] oldValues = values;
        init(newCapacity);
        for (int i = 0; i < oldKeys.length; i++) {
            long k = oldKeys[i];
            if (k != EMPTY_KEY) {
                insertWithoutResize(k, oldValues[i]);
            }
        }
    }

    private void insertWithoutResize(long key, int value) {
        int i = slot(key);
        while (keys[i] != EMPTY_KEY) {
            if (keys[i] == key) {
                values[i] = value;
                return;
            }
            i = (i + 1) & mask;
        }
        keys[i] = key;
        values[i] = value;
        size++;
    }

    public void clear() {
        java.util.Arrays.fill(keys, EMPTY_KEY);
        size = 0;
    }
}