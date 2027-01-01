package com.tickproof.collections;

import com.tickproof.model.EventLayout;
import com.tickproof.model.OrderPool;

/**
 * O(1) tick-indexed price levels + hardware bitset scanning.
 *
 * Separate occupancy bitsets for bids and asks:
 *   - bestBidLevel(): scans bid bitset high-to-low using Long.numberOfLeadingZeros()
 *   - bestAskLevel(): scans ask bitset low-to-high using Long.numberOfTrailingZeros()
 */
public final class BitsetPriceLevels {
    public static final int NO_LEVEL = -1;

    private final OrderPool pool;
    private final long basePriceTicks;
    private final int numTicks;

    private final int[] levelHead;
    private final int[] levelTail;
    private final long[] levelVol;
    private final long[] bidOccupancyBits;
    private final long[] askOccupancyBits;

    public BitsetPriceLevels(OrderPool pool, long basePriceTicks, int numTicks) {
        if (pool == null) {
            throw new IllegalArgumentException("pool must not be null");
        }
        if (numTicks <= 0) {
            throw new IllegalArgumentException("numTicks must be > 0");
        }
        this.pool = pool;
        this.basePriceTicks = basePriceTicks;
        this.numTicks = numTicks;
        this.levelHead = new int[numTicks];
        this.levelTail = new int[numTicks];
        this.levelVol = new long[numTicks];
        int words = (numTicks + 63) >>> 6;
        this.bidOccupancyBits = new long[words];
        this.askOccupancyBits = new long[words];

        for (int i = 0; i < numTicks; i++) {
            levelHead[i] = OrderPool.NONE;
            levelTail[i] = OrderPool.NONE;
        }
    }

    public long basePriceTicks() {
        return basePriceTicks;
    }

    public int numTicks() {
        return numTicks;
    }

    public boolean inBand(long priceTicks) {
        long idx = priceTicks - basePriceTicks;
        return idx >= 0L && idx < numTicks;
    }

    public int toLevelIdx(long priceTicks) {
        long idx = priceTicks - basePriceTicks;
        if (idx < 0L || idx >= numTicks) {
            throw new IllegalArgumentException(
                "Price out of tick band: priceTicks=" + priceTicks
                + " base=" + basePriceTicks
                + " max=" + (basePriceTicks + (long) numTicks - 1L)
            );
        }
        return (int) idx;
    }

    public long priceAt(int levelIdx) {
        return basePriceTicks + (long) levelIdx;
    }

    public int levelHead(int levelIdx) {
        return levelHead[levelIdx];
    }

    public int levelTail(int levelIdx) {
        return levelTail[levelIdx];
    }

    public long levelVolume(int levelIdx) {
        return levelVol[levelIdx];
    }

    private void setOccupied(int levelIdx, byte side) {
        long mask = 1L << (levelIdx & 63);
        int word = levelIdx >>> 6;
        if (side == EventLayout.SIDE_BID) {
            bidOccupancyBits[word] |= mask;
        } else if (side == EventLayout.SIDE_ASK) {
            askOccupancyBits[word] |= mask;
        }
    }

    private void clearOccupied(int levelIdx, byte side) {
        long mask = ~(1L << (levelIdx & 63));
        int word = levelIdx >>> 6;
        if (side == EventLayout.SIDE_BID) {
            bidOccupancyBits[word] &= mask;
        } else if (side == EventLayout.SIDE_ASK) {
            askOccupancyBits[word] &= mask;
        }
    }

    public void appendOrder(int levelIdx, int orderIdx, long qty) {
        byte side = pool.side(orderIdx);
        int tail = levelTail[levelIdx];
        if (tail == OrderPool.NONE) {
            levelHead[levelIdx] = orderIdx;
            pool.setPrev(orderIdx, OrderPool.NONE);
            setOccupied(levelIdx, side);
        } else {
            pool.setNext(tail, orderIdx);
            pool.setPrev(orderIdx, tail);
        }
        pool.setNext(orderIdx, OrderPool.NONE);
        levelTail[levelIdx] = orderIdx;
        levelVol[levelIdx] += qty;
    }

    public void unlinkOrder(int levelIdx, int orderIdx, long qty) {
        byte side = pool.side(orderIdx);
        int prev = pool.prev(orderIdx);
        int next = pool.next(orderIdx);

        if (prev == OrderPool.NONE) {
            levelHead[levelIdx] = next;
        } else {
            pool.setNext(prev, next);
        }

        if (next == OrderPool.NONE) {
            levelTail[levelIdx] = prev;
        } else {
            pool.setPrev(next, prev);
        }

        pool.setPrev(orderIdx, OrderPool.NONE);
        pool.setNext(orderIdx, OrderPool.NONE);

        levelVol[levelIdx] -= qty;
        if (levelHead[levelIdx] == OrderPool.NONE) {
            levelVol[levelIdx] = 0L;
            clearOccupied(levelIdx, side);
        }
    }

    public void adjustVolume(int levelIdx, long deltaQty) {
        levelVol[levelIdx] += deltaQty;
    }

    public int bestBidLevel() {
        for (int w = bidOccupancyBits.length - 1; w >= 0; w--) {
            long word = bidOccupancyBits[w];
            if (word != 0L) {
                int bit = 63 - Long.numberOfLeadingZeros(word);
                return (w << 6) + bit;
            }
        }
        return NO_LEVEL;
    }

    public int bestAskLevel() {
        for (int w = 0; w < askOccupancyBits.length; w++) {
            long word = askOccupancyBits[w];
            if (word != 0L) {
                int bit = Long.numberOfTrailingZeros(word);
                return (w << 6) + bit;
            }
        }
        return NO_LEVEL;
    }

    /**
     * Highest occupied bid level strictly below levelIdx, or NO_LEVEL.
     */
    public int nextBidLevelBelow(int levelIdx) {
        int start = levelIdx - 1;
        if (start < 0) {
            return NO_LEVEL;
        }
        int w = start >>> 6;
        int bit = start & 63;
        long mask = (bit == 63) ? -1L : ((1L << (bit + 1)) - 1L);
        long word = bidOccupancyBits[w] & mask;
        if (word != 0L) {
            return (w << 6) + (63 - Long.numberOfLeadingZeros(word));
        }
        for (int i = w - 1; i >= 0; i--) {
            long wv = bidOccupancyBits[i];
            if (wv != 0L) {
                return (i << 6) + (63 - Long.numberOfLeadingZeros(wv));
            }
        }
        return NO_LEVEL;
    }

    /**
     * Lowest occupied ask level strictly above levelIdx, or NO_LEVEL.
     */
    public int nextAskLevelAbove(int levelIdx) {
        int start = levelIdx + 1;
        if (start >= numTicks) {
            return NO_LEVEL;
        }
        int w = start >>> 6;
        int bit = start & 63;
        long word = askOccupancyBits[w] & (-1L << bit);
        if (word != 0L) {
            return (w << 6) + Long.numberOfTrailingZeros(word);
        }
        for (int i = w + 1; i < askOccupancyBits.length; i++) {
            long wv = askOccupancyBits[i];
            if (wv != 0L) {
                return (i << 6) + Long.numberOfTrailingZeros(wv);
            }
        }
        return NO_LEVEL;
    }
}