package com.tickproof;

import com.tickproof.collections.LongIntHashMap;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class LongIntHashMapTest {

    @Test
    void oneMillionInsertLookupDeleteStress() {
        final int n = 1_000_000;
        LongIntHashMap map = new LongIntHashMap(n);

        // Insert 1,000,000 sequential keys: key = i + 1, value = i
        for (int i = 0; i < n; i++) {
            assertEquals(-1, map.put(i + 1L, i));
        }
        assertEquals(n, map.size());

        // Look up every key
        for (int i = 0; i < n; i++) {
            assertEquals(i, map.get(i + 1L));
        }

        // Delete every other key (500,000 deletions)
        for (int i = 0; i < n; i += 2) {
            long key = i + 1L;
            assertEquals(i, map.remove(key));
            assertEquals(-1, map.get(key));
            assertEquals(-1, map.remove(key));
        }
        assertEquals(n / 2, map.size());

        // Remaining keys must still be reachable after backward-shift deletion
        for (int i = 0; i < n; i++) {
            long key = i + 1L;
            if (i % 2 == 0) {
                assertFalse(map.containsKey(key));
            } else {
                assertTrue(map.containsKey(key));
                assertEquals(i, map.get(key));
            }
        }

        // Re-insert deleted keys
        for (int i = 0; i < n; i += 2) {
            assertEquals(-1, map.put(i + 1L, i));
        }
        assertEquals(n, map.size());

        for (int i = 0; i < n; i++) {
            assertEquals(i, map.get(i + 1L));
        }
    }

    @Test
    void differentialFuzzAgainstHashMap() {
        LongIntHashMap map = new LongIntHashMap(100_000);
        Map<Long, Integer> oracle = new HashMap<>();
        Random rnd = new Random(123456789L);
        final int ops = 300_000;
        final int keySpace = 50_000;

        for (int op = 0; op < ops; op++) {
            long key = 1L + rnd.nextInt(keySpace); // positive, never 0L
            int action = rnd.nextInt(3);

            if (action == 0) {
                int expected = oracle.getOrDefault(key, -1);
                assertEquals(expected, map.get(key));
            } else if (action == 1) {
                int value = rnd.nextInt(10_000);
                Integer prev = oracle.put(key, value);
                int expectedPrev = (prev == null) ? -1 : prev;
                assertEquals(expectedPrev, map.put(key, value));
            } else {
                Integer prev = oracle.remove(key);
                int expectedPrev = (prev == null) ? -1 : prev;
                assertEquals(expectedPrev, map.remove(key));
            }
        }

        assertEquals(oracle.size(), map.size());
        for (Map.Entry<Long, Integer> e : oracle.entrySet()) {
            assertEquals(e.getValue(), map.get(e.getKey()));
        }
    }

    @Test
    void zeroKeyIsRejectedAsSentinel() {
        LongIntHashMap map = new LongIntHashMap(16);
        assertThrows(IllegalArgumentException.class, () -> map.put(0L, 1));
    }
}