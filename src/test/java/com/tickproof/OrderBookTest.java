package com.tickproof;

import com.tickproof.engine.EngineStatus;
import com.tickproof.engine.OrderBook;
import com.tickproof.model.EventLayout;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OrderBookTest {

    private static final long BASE = 1_500_000L;
    private static final int TICKS = 1000;

    private static final class Fill {
        final long restingId;
        final long price;
        final int qty;
        final byte side;

        Fill(long restingId, long price, int qty, byte side) {
            this.restingId = restingId;
            this.price = price;
            this.qty = qty;
            this.side = side;
        }
    }

    private static OrderBook newBook(int cap) {
        return new OrderBook(cap, BASE, TICKS);
    }

    private static List<Fill> captureFills(OrderBook book) {
        List<Fill> fills = new ArrayList<>();
        book.setFillSink((seq, ts, incoming, resting, price, qty, side) ->
            fills.add(new Fill(resting, price, qty, side))
        );
        return fills;
    }

    @Test
    void gtcRestsAndMatchesPriceTimePriority() {
        OrderBook book = newBook(64);
        List<Fill> fills = captureFills(book);

        assertEquals(EngineStatus.OK, book.addOrder(1L, EventLayout.SIDE_ASK, BASE + 10, 50, EventLayout.TIF_GTC));
        assertEquals(EngineStatus.OK, book.addOrder(2L, EventLayout.SIDE_ASK, BASE + 10, 30, EventLayout.TIF_GTC));
        assertEquals(1L, book.bestAskOrderId());
        assertEquals(80L, book.bestAskQty());

        // Bid 60 at BASE+10 sweeps order 1 (50) then 10 from order 2
        assertEquals(EngineStatus.OK, book.addOrder(3L, EventLayout.SIDE_BID, BASE + 10, 60, EventLayout.TIF_GTC));
        assertEquals(2, fills.size());
        assertEquals(1L, fills.get(0).restingId);
        assertEquals(50, fills.get(0).qty);
        assertEquals(BASE + 10, fills.get(0).price);
        assertEquals(2L, fills.get(1).restingId);
        assertEquals(10, fills.get(1).qty);
        assertEquals(BASE + 10, fills.get(1).price);

        // Order 2 remains with 20 qty and is now head of asks
        assertEquals(2L, book.bestAskOrderId());
        assertEquals(20L, book.bestAskQty());
        assertEquals(1, book.activeOrderCount());
    }

    @Test
    void iocDropsRemainder() {
        OrderBook book = newBook(64);
        captureFills(book);
        book.addOrder(1L, EventLayout.SIDE_ASK, BASE + 10, 20, EventLayout.TIF_GTC);

        assertEquals(EngineStatus.OK, book.addOrder(2L, EventLayout.SIDE_BID, BASE + 10, 50, EventLayout.TIF_IOC));
        assertEquals(0, book.activeOrderCount());
        assertFalse(book.hasOrder(2L));
    }

    @Test
    void fokRejectsWithZeroStateMutation() {
        OrderBook book = newBook(64);
        captureFills(book);
        book.addOrder(1L, EventLayout.SIDE_ASK, BASE + 10, 20, EventLayout.TIF_GTC);
        book.addOrder(2L, EventLayout.SIDE_ASK, BASE + 11, 20, EventLayout.TIF_GTC);

        long askQtyBefore = book.bestAskQty();
        int activeBefore = book.activeOrderCount();

        assertEquals(EngineStatus.ERR_FOK_REJECTED,
            book.addOrder(3L, EventLayout.SIDE_BID, BASE + 11, 50, EventLayout.TIF_FOK));
        assertEquals(askQtyBefore, book.bestAskQty());
        assertEquals(activeBefore, book.activeOrderCount());
        assertFalse(book.hasOrder(3L));

        assertEquals(EngineStatus.OK,
            book.addOrder(4L, EventLayout.SIDE_BID, BASE + 11, 40, EventLayout.TIF_FOK));
        assertEquals(0, book.activeOrderCount());
        assertEquals(Long.MAX_VALUE, book.bestAskPriceTicks());
    }

    @Test
    void marketOrderSweepsAndNeverRests() {
        OrderBook book = newBook(64);
        List<Fill> fills = captureFills(book);
        book.addOrder(1L, EventLayout.SIDE_ASK, BASE + 10, 15, EventLayout.TIF_GTC);
        book.addOrder(2L, EventLayout.SIDE_ASK, BASE + 20, 25, EventLayout.TIF_GTC);

        assertEquals(EngineStatus.OK,
            book.addOrder(3L, EventLayout.SIDE_BID, 0L, 100, EventLayout.TIF_MARKET));
        assertEquals(2, fills.size());
        assertEquals(40L, book.totalFillQty());
        assertEquals(0, book.activeOrderCount());
        assertFalse(book.hasOrder(3L));
    }

    @Test
    void modifyDecreasePreservesPriorityIncreaseLosesPriority() {
        OrderBook book = newBook(64);
        book.addOrder(1L, EventLayout.SIDE_BID, BASE + 10, 100, EventLayout.TIF_GTC);
        book.addOrder(2L, EventLayout.SIDE_BID, BASE + 10, 100, EventLayout.TIF_GTC);
        assertEquals(1L, book.bestBidOrderId());

        assertEquals(EngineStatus.OK, book.modifyOrder(1L, BASE + 10, 50));
        assertEquals(1L, book.bestBidOrderId());
        assertEquals(150L, book.bestBidQty());

        assertEquals(EngineStatus.OK, book.modifyOrder(1L, BASE + 10, 80));
        assertEquals(2L, book.bestBidOrderId());
        assertEquals(180L, book.bestBidQty());
    }

    @Test
    void poolExhaustionRejectsGtcButIocStillWorks() {
        OrderBook book = newBook(2);
        assertEquals(EngineStatus.OK, book.addOrder(1L, EventLayout.SIDE_ASK, BASE + 10, 10, EventLayout.TIF_GTC));
        assertEquals(EngineStatus.OK, book.addOrder(2L, EventLayout.SIDE_ASK, BASE + 20, 10, EventLayout.TIF_GTC));

        assertEquals(EngineStatus.ERR_POOL_EXHAUSTED,
            book.addOrder(3L, EventLayout.SIDE_BID, BASE + 5, 10, EventLayout.TIF_GTC));

        assertEquals(EngineStatus.OK,
            book.addOrder(4L, EventLayout.SIDE_BID, BASE + 10, 10, EventLayout.TIF_IOC));
        assertEquals(1, book.activeOrderCount());
    }

    @Test
    void duplicateAndInvalidInputsRejected() {
        OrderBook book = newBook(16);
        book.addOrder(1L, EventLayout.SIDE_BID, BASE + 5, 10, EventLayout.TIF_GTC);

        assertEquals(EngineStatus.ERR_DUPLICATE_ORDER_ID,
            book.addOrder(1L, EventLayout.SIDE_BID, BASE + 5, 10, EventLayout.TIF_GTC));
        assertEquals(EngineStatus.ERR_INVALID_QTY,
            book.addOrder(2L, EventLayout.SIDE_BID, BASE + 5, 0, EventLayout.TIF_GTC));
        assertEquals(EngineStatus.ERR_OUT_OF_BAND,
            book.addOrder(3L, EventLayout.SIDE_BID, BASE - 1, 10, EventLayout.TIF_GTC));
        assertEquals(EngineStatus.ERR_UNKNOWN_ORDER, book.cancelOrder(999L));
    }
}