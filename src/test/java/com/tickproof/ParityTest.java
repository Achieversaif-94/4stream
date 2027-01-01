package com.tickproof;

import com.tickproof.engine.NaiveOrderBook;
import com.tickproof.engine.OrderBook;
import com.tickproof.model.EventLayout;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ParityTest {

    private static final long BASE = 1_500_000L;
    private static final int TICKS = 200;

    private static final class FillRec {
        final long restingId;
        final long price;
        final int qty;
        final byte side;

        FillRec(long restingId, long price, int qty, byte side) {
            this.restingId = restingId;
            this.price = price;
            this.qty = qty;
            this.side = side;
        }

        @Override
        public String toString() {
            return "Fill{resting=" + restingId + ", price=" + price + ", qty=" + qty + ", side=" + side + "}";
        }
    }

    private static void assertTopOfBookEqual(OrderBook fast, NaiveOrderBook naive, String ctx) {
        assertEquals(naive.bestBidLevel(), fast.bestBidLevel(), ctx + " bidLevel");
        assertEquals(naive.bestAskLevel(), fast.bestAskLevel(), ctx + " askLevel");
        assertEquals(naive.bestBidPriceTicks(), fast.bestBidPriceTicks(), ctx + " bidPrice");
        assertEquals(naive.bestAskPriceTicks(), fast.bestAskPriceTicks(), ctx + " askPrice");
        assertEquals(naive.bestBidQty(), fast.bestBidQty(), ctx + " bidQty");
        assertEquals(naive.bestAskQty(), fast.bestAskQty(), ctx + " askQty");
        assertEquals(naive.bestBidOrderId(), fast.bestBidOrderId(), ctx + " bidHeadId");
        assertEquals(naive.bestAskOrderId(), fast.bestAskOrderId(), ctx + " askHeadId");
        assertEquals(naive.activeOrderCount(), fast.activeOrderCount(), ctx + " activeCount");
        assertEquals(naive.totalFills(), fast.totalFills(), ctx + " totalFills");
        assertEquals(naive.totalFillQty(), fast.totalFillQty(), ctx + " totalFillQty");
    }

    @Test
    void hundredThousandRandomOpsDifferentialFuzz() {
        OrderBook fast = new OrderBook(20_000, BASE, TICKS);
        NaiveOrderBook naive = new NaiveOrderBook(BASE, TICKS);

        List<FillRec> fastFills = new ArrayList<>();
        List<FillRec> naiveFills = new ArrayList<>();

        fast.setFillSink((seq, ts, incoming, resting, price, qty, side) ->
            fastFills.add(new FillRec(resting, price, qty, side))
        );
        naive.setFillSink((seq, ts, incoming, resting, price, qty, side) ->
            naiveFills.add(new FillRec(resting, price, qty, side))
        );

        Random rnd = new Random(20260101L);
        final int ops = 100_000;
        final int idSpace = 15_000;

        byte[] sides = { EventLayout.SIDE_BID, EventLayout.SIDE_ASK };
        byte[] tifs = {
            EventLayout.TIF_GTC,
            EventLayout.TIF_IOC,
            EventLayout.TIF_FOK,
            EventLayout.TIF_MARKET
        };

        for (int step = 0; step < ops; step++) {
            long seq = step + 1L;
            fast.beginEvent(seq, seq * 1000L);
            naive.beginEvent(seq, seq * 1000L);

            int beforeFastFills = fastFills.size();
            int beforeNaiveFills = naiveFills.size();

            int action = rnd.nextInt(100);
            int statusFast;
            int statusNaive;
            String opDesc;

            if (action < 55) {
                long orderId = 1L + rnd.nextInt(idSpace);
                byte side = sides[rnd.nextInt(sides.length)];
                long price = BASE + rnd.nextInt(TICKS);
                int qty = 1 + rnd.nextInt(500);
                byte tif = tifs[rnd.nextInt(tifs.length)];
                if (tif == EventLayout.TIF_MARKET) {
                    price = 0L;
                }
                opDesc = "ADD id=" + orderId + " side=" + side + " px=" + price + " qty=" + qty + " tif=" + tif;
                statusFast = fast.addOrder(orderId, side, price, qty, tif);
                statusNaive = naive.addOrder(orderId, side, price, qty, tif);
            } else if (action < 75) {
                long orderId = 1L + rnd.nextInt(idSpace);
                opDesc = "CANCEL id=" + orderId;
                statusFast = fast.cancelOrder(orderId);
                statusNaive = naive.cancelOrder(orderId);
            } else if (action < 98) {
                long orderId = 1L + rnd.nextInt(idSpace);
                long newPrice = BASE + rnd.nextInt(TICKS);
                int newQty = rnd.nextInt(600); // includes 0 -> cancel
                opDesc = "MODIFY id=" + orderId + " newPx=" + newPrice + " newQty=" + newQty;
                statusFast = fast.modifyOrder(orderId, newPrice, newQty);
                statusNaive = naive.modifyOrder(orderId, newPrice, newQty);
            } else {
                // Occasional invalid qty / out-of-band add
                long orderId = 1L + rnd.nextInt(idSpace);
                byte side = sides[rnd.nextInt(sides.length)];
                int badMode = rnd.nextInt(3);
                long price = (badMode == 0) ? BASE - 1 : BASE + rnd.nextInt(TICKS);
                int qty = (badMode == 1) ? 0 : 10;
                opDesc = "BAD_ADD id=" + orderId + " px=" + price + " qty=" + qty;
                statusFast = fast.addOrder(orderId, side, price, qty, EventLayout.TIF_GTC);
                statusNaive = naive.addOrder(orderId, side, price, qty, EventLayout.TIF_GTC);
            }

            String ctx = "step=" + step + " op=[" + opDesc + "] statusFast=" + statusFast + " statusNaive=" + statusNaive;
            assertEquals(statusNaive, statusFast, ctx + " status mismatch");

            // Compare fills emitted during this exact op
            List<FillRec> fNew = fastFills.subList(beforeFastFills, fastFills.size());
            List<FillRec> nNew = naiveFills.subList(beforeNaiveFills, naiveFills.size());
            assertEquals(nNew.size(), fNew.size(), ctx + " fill count mismatch");
            for (int i = 0; i < nNew.size(); i++) {
                FillRec a = nNew.get(i);
                FillRec b = fNew.get(i);
                assertEquals(a.restingId, b.restingId, ctx + " fill[" + i + "] restingId");
                assertEquals(a.price, b.price, ctx + " fill[" + i + "] price");
                assertEquals(a.qty, b.qty, ctx + " fill[" + i + "] qty");
                assertEquals(a.side, b.side, ctx + " fill[" + i + "] side");
            }

            assertTopOfBookEqual(fast, naive, ctx);
        }

        assertEquals(naiveFills.size(), fastFills.size(), "final total fills");
    }
}