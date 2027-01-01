package com.tickproof.model;

/**
 * Structure-of-Arrays (SoA) primitive order pool.
 *
 * Why not Order[]:
 *   Order[] is an array of references pointing to scattered heap objects,
 *   which destroys CPU cache locality and forces the GC to trace every object.
 *   Parallel primitive arrays contain zero object references, so the GC never
 *   scans inside them.
 *
 * Index sentinel:
 *   NONE = -1 means "no index" for linked-list pointers (prevIdx / nextIdx).
 *   ERR_POOL_EXHAUSTED = -1 means allocation failed because capacity is full.
 */
public final class OrderPool {
    public static final int NONE = -1;
    public static final int ERR_POOL_EXHAUSTED = -1;

    private final int capacity;
    private final long[] orderIds;
    private final long[] prices;
    private final int[] qtys;
    private final byte[] sides;
    private final int[] prevIdx;
    private final int[] nextIdx;
    private final int[] freeStack;

    private int freeTop;
    private int inUse;

    public OrderPool(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be > 0");
        }
        this.capacity = capacity;
        this.orderIds = new long[capacity];
        this.prices = new long[capacity];
        this.qtys = new int[capacity];
        this.sides = new byte[capacity];
        this.prevIdx = new int[capacity];
        this.nextIdx = new int[capacity];
        this.freeStack = new int[capacity];

        // Initialize free stack so index 0 is allocated first, then 1, ...
        // Pop from the top: freeStack[--freeTop].
        for (int i = 0; i < capacity; i++) {
            freeStack[i] = i;
            prevIdx[i] = NONE;
            nextIdx[i] = NONE;
        }
        this.freeTop = capacity;
        this.inUse = 0;
    }

    public int capacity() {
        return capacity;
    }

    public int inUse() {
        return inUse;
    }

    public int freeCount() {
        return freeTop;
    }

    public boolean isFull() {
        return freeTop == 0;
    }

    /**
     * Allocates one slot and populates it.
     * Returns ERR_POOL_EXHAUSTED (-1) if no slots remain.
     */
    public int allocate(long orderId, long priceTicks, int qty, byte side) {
        if (freeTop == 0) {
            return ERR_POOL_EXHAUSTED;
        }
        int idx = freeStack[--freeTop];
        orderIds[idx] = orderId;
        prices[idx] = priceTicks;
        qtys[idx] = qty;
        sides[idx] = side;
        prevIdx[idx] = NONE;
        nextIdx[idx] = NONE;
        inUse++;
        return idx;
    }

    /**
     * Releases a slot back to the free stack.
     * Does not throw if called twice on the same slot in release builds,
     * but clears fields so stale data cannot leak.
     */
    public void free(int idx) {
        if (idx < 0 || idx >= capacity) {
            throw new IllegalArgumentException("Invalid pool index: " + idx);
        }
        orderIds[idx] = 0L;
        prices[idx] = 0L;
        qtys[idx] = 0;
        sides[idx] = 0;
        prevIdx[idx] = NONE;
        nextIdx[idx] = NONE;
        freeStack[freeTop++] = idx;
        inUse--;
    }

    public long orderId(int idx) {
        return orderIds[idx];
    }

    public long price(int idx) {
        return prices[idx];
    }

    public int qty(int idx) {
        return qtys[idx];
    }

    public void setQty(int idx, int newQty) {
        qtys[idx] = newQty;
    }

    public byte side(int idx) {
        return sides[idx];
    }

    public int prev(int idx) {
        return prevIdx[idx];
    }

    public void setPrev(int idx, int prev) {
        prevIdx[idx] = prev;
    }

    public int next(int idx) {
        return nextIdx[idx];
    }

    public void setNext(int idx, int next) {
        nextIdx[idx] = next;
    }
}