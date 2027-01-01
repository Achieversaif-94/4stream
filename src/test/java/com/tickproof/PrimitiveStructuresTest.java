package com.tickproof;

import com.tickproof.collections.BitsetPriceLevels;
import com.tickproof.model.EventLayout;
import com.tickproof.model.OrderPool;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PrimitiveStructuresTest {

    @Test
    void orderPoolAllocationAndExhaustion() {
        OrderPool pool = new OrderPool(4);
        assertEquals(4, pool.capacity());
        assertEquals(0, pool.inUse());

        int a = pool.allocate(101L, 1502500L, 100, EventLayout.SIDE_BID);
        int b = pool.allocate(102L, 1502400L, 200, EventLayout.SIDE_BID);
        int c = pool.allocate(103L, 1502600L, 300, EventLayout.SIDE_ASK);
        int d = pool.allocate(104L, 1502700L, 400, EventLayout.SIDE_ASK);

        assertTrue(a >= 0 && b >= 0 && c >= 0 && d >= 0);
        assertEquals(4, pool.inUse());
        assertTrue(pool.isFull());

        int exhausted = pool.allocate(105L, 1502800L, 500, EventLayout.SIDE_ASK);
        assertEquals(OrderPool.ERR_POOL_EXHAUSTED, exhausted);

        pool.free(b);
        assertEquals(3, pool.inUse());
        assertEquals(1, pool.freeCount());

        int reused = pool.allocate(106L, 1502300L, 600, EventLayout.SIDE_BID);
        assertEquals(b, reused);
        assertEquals(106L, pool.orderId(reused));
        assertEquals(1502300L, pool.price(reused));
        assertEquals(600, pool.qty(reused));
        assertEquals(EventLayout.SIDE_BID, pool.side(reused));
        assertEquals(OrderPool.NONE, pool.prev(reused));
        assertEquals(OrderPool.NONE, pool.next(reused));
    }

    @Test
    void bitsetEmptyAndSingleLevels() {
        OrderPool pool = new OrderPool(64);
        BitsetPriceLevels levels = new BitsetPriceLevels(pool, 1_500_000L, 256);

        assertEquals(BitsetPriceLevels.NO_LEVEL, levels.bestBidLevel());
        assertEquals(BitsetPriceLevels.NO_LEVEL, levels.bestAskLevel());

        int bidIdx = levels.toLevelIdx(1_500_100L);
        int askIdx = levels.toLevelIdx(1_500_200L);

        int o1 = pool.allocate(1L, 1_500_100L, 10, EventLayout.SIDE_BID);
        int o2 = pool.allocate(2L, 1_500_200L, 20, EventLayout.SIDE_ASK);

        levels.appendOrder(bidIdx, o1, 10);
        levels.appendOrder(askIdx, o2, 20);

        assertEquals(bidIdx, levels.bestBidLevel());
        assertEquals(askIdx, levels.bestAskLevel());
        assertEquals(10L, levels.levelVolume(bidIdx));
        assertEquals(20L, levels.levelVolume(askIdx));

        levels.unlinkOrder(bidIdx, o1, 10);
        assertEquals(BitsetPriceLevels.NO_LEVEL, levels.bestBidLevel());
        assertEquals(askIdx, levels.bestAskLevel());
        assertEquals(0L, levels.levelVolume(bidIdx));
    }

    @Test
    void bitsetMultiWordAndBoundaryBits() {
        OrderPool pool = new OrderPool(128);
        BitsetPriceLevels levels = new BitsetPriceLevels(pool, 10_000L, 128);

        int idx63 = 63;
        int o63 = pool.allocate(1L, levels.priceAt(idx63), 5, EventLayout.SIDE_BID);
        levels.appendOrder(idx63, o63, 5);
        assertEquals(idx63, levels.bestBidLevel());
        assertEquals(BitsetPriceLevels.NO_LEVEL, levels.bestAskLevel());

        int idx127 = 127;
        int o127 = pool.allocate(2L, levels.priceAt(idx127), 7, EventLayout.SIDE_BID);
        levels.appendOrder(idx127, o127, 7);
        assertEquals(idx127, levels.bestBidLevel());
        assertEquals(BitsetPriceLevels.NO_LEVEL, levels.bestAskLevel());

        int idx64 = 64;
        int o64 = pool.allocate(3L, levels.priceAt(idx64), 9, EventLayout.SIDE_ASK);
        levels.appendOrder(idx64, o64, 9);
        assertEquals(idx64, levels.bestAskLevel());

        levels.unlinkOrder(idx127, o127, 7);
        assertEquals(idx63, levels.bestBidLevel());

        levels.unlinkOrder(idx64, o64, 9);
        assertEquals(BitsetPriceLevels.NO_LEVEL, levels.bestAskLevel());
        assertEquals(idx63, levels.bestBidLevel());
    }

    @Test
    void fifoQueueOrderAndJumps() {
        OrderPool pool = new OrderPool(16);
        BitsetPriceLevels levels = new BitsetPriceLevels(pool, 1_000L, 32);

        int lvl1 = levels.toLevelIdx(1_005L);
        int lvl2 = levels.toLevelIdx(1_003L);

        int a = pool.allocate(1L, 1_005L, 10, EventLayout.SIDE_BID);
        int b = pool.allocate(2L, 1_005L, 20, EventLayout.SIDE_BID);
        int c = pool.allocate(3L, 1_003L, 30, EventLayout.SIDE_BID);

        levels.appendOrder(lvl1, a, 10);
        levels.appendOrder(lvl1, b, 20);
        levels.appendOrder(lvl2, c, 30);

        assertEquals(a, levels.levelHead(lvl1));
        assertEquals(b, levels.levelTail(lvl1));
        assertEquals(b, pool.next(a));
        assertEquals(a, pool.prev(b));
        assertEquals(30L, levels.levelVolume(lvl1));

        assertEquals(lvl1, levels.bestBidLevel());

        levels.unlinkOrder(lvl1, b, 20);
        assertEquals(a, levels.levelHead(lvl1));
        assertEquals(a, levels.levelTail(lvl1));
        assertEquals(10L, levels.levelVolume(lvl1));

        levels.unlinkOrder(lvl1, a, 10);
        assertEquals(OrderPool.NONE, levels.levelHead(lvl1));
        assertEquals(lvl2, levels.bestBidLevel());
    }

    @Test
    void outOfBandPriceFailsCleanly() {
        OrderPool pool = new OrderPool(8);
        BitsetPriceLevels levels = new BitsetPriceLevels(pool, 1_000L, 10);

        assertTrue(levels.inBand(1_000L));
        assertTrue(levels.inBand(1_009L));
        assertFalse(levels.inBand(999L));
        assertFalse(levels.inBand(1_010L));

        IllegalArgumentException low = assertThrows(
            IllegalArgumentException.class,
            () -> levels.toLevelIdx(999L)
        );
        assertTrue(low.getMessage().contains("out of tick band"));

        IllegalArgumentException high = assertThrows(
            IllegalArgumentException.class,
            () -> levels.toLevelIdx(1_010L)
        );
        assertTrue(high.getMessage().contains("out of tick band"));
    }
}