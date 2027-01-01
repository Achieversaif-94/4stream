package com.tickproof.engine;

import com.tickproof.collections.BitsetPriceLevels;
import com.tickproof.model.EventLayout;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Naive object-based oracle using TreeMap + HashMap + ArrayDeque.
 * Used only for differential parity testing and honest baseline benchmarks.
 * Intentionally allocates objects on the hot path.
 */
public final class NaiveOrderBook {
    private static final class NaiveOrder {
        long orderId;
        long price;
        int qty;
        byte side;

        NaiveOrder(long orderId, long price, int qty, byte side) {
            this.orderId = orderId;
            this.price = price;
            this.qty = qty;
            this.side = side;
        }
    }

    private static final class NaiveLevel {
        final ArrayDeque<NaiveOrder> queue = new ArrayDeque<>();
        long volume;
    }

    private final long basePriceTicks;
    private final int numTicks;
    private final TreeMap<Long, NaiveLevel> bids = new TreeMap<>(Comparator.reverseOrder());
    private final TreeMap<Long, NaiveLevel> asks = new TreeMap<>();
    private final Map<Long, NaiveOrder> orderMap = new HashMap<>();

    private FillSink fillSink;
    private long currentSeq;
    private long currentTsNs;
    private long totalFills;
    private long totalFillQty;

    public NaiveOrderBook(long basePriceTicks, int numTicks) {
        this.basePriceTicks = basePriceTicks;
        this.numTicks = numTicks;
    }

    public void setFillSink(FillSink sink) {
        this.fillSink = sink;
    }

    public void beginEvent(long seqNum, long tsNs) {
        this.currentSeq = seqNum;
        this.currentTsNs = tsNs;
    }

    public long totalFills() {
        return totalFills;
    }

    public long totalFillQty() {
        return totalFillQty;
    }

    public int activeOrderCount() {
        return orderMap.size();
    }

    public boolean hasOrder(long orderId) {
        return orderMap.containsKey(orderId);
    }

    private boolean inBand(long priceTicks) {
        long idx = priceTicks - basePriceTicks;
        return idx >= 0L && idx < numTicks;
    }

    private static boolean isValidTif(byte tif) {
        return tif == EventLayout.TIF_GTC
            || tif == EventLayout.TIF_IOC
            || tif == EventLayout.TIF_FOK
            || tif == EventLayout.TIF_MARKET;
    }

    public int addOrder(long orderId, byte side, long priceTicks, int qty, byte tif) {
        if (orderId <= 0L) {
            return EngineStatus.ERR_INVALID_ORDER_ID;
        }
        if (qty <= 0) {
            return EngineStatus.ERR_INVALID_QTY;
        }
        if (side != EventLayout.SIDE_BID && side != EventLayout.SIDE_ASK) {
            return EngineStatus.ERR_INVALID_SIDE;
        }
        if (!isValidTif(tif)) {
            return EngineStatus.ERR_INVALID_TIF;
        }
        if (orderMap.containsKey(orderId)) {
            return EngineStatus.ERR_DUPLICATE_ORDER_ID;
        }

        boolean isMarket = (tif == EventLayout.TIF_MARKET);
        if (!isMarket && !inBand(priceTicks)) {
            return EngineStatus.ERR_OUT_OF_BAND;
        }

        if (tif == EventLayout.TIF_FOK) {
            long avail = availableVolume(side, priceTicks, false);
            if (avail < (long) qty) {
                return EngineStatus.ERR_FOK_REJECTED;
            }
        }

        int remaining = qty;
        boolean aggressorBid = (side == EventLayout.SIDE_BID);

        while (remaining > 0) {
            Map.Entry<Long, NaiveLevel> best = aggressorBid ? asks.firstEntry() : bids.firstEntry();
            if (best == null) {
                break;
            }
            long restingPrice = best.getKey();
            if (!isMarket) {
                if (aggressorBid && restingPrice > priceTicks) {
                    break;
                }
                if (!aggressorBid && restingPrice < priceTicks) {
                    break;
                }
            }

            NaiveLevel level = best.getValue();
            NaiveOrder head = level.queue.peekFirst();
            if (head == null) {
                break;
            }

            int fillQty = Math.min(remaining, head.qty);
            totalFills++;
            totalFillQty += fillQty;
            if (fillSink != null) {
                fillSink.onFill(
                    currentSeq,
                    currentTsNs,
                    -1L,
                    head.orderId,
                    restingPrice,
                    fillQty,
                    side
                );
            }

            remaining -= fillQty;
            if (fillQty == head.qty) {
                level.queue.removeFirst();
                level.volume -= head.qty;
                orderMap.remove(head.orderId);
                if (level.queue.isEmpty()) {
                    if (aggressorBid) {
                        asks.remove(restingPrice);
                    } else {
                        bids.remove(restingPrice);
                    }
                }
            } else {
                head.qty -= fillQty;
                level.volume -= fillQty;
            }
        }

        if (remaining > 0 && tif == EventLayout.TIF_GTC) {
            NaiveOrder order = new NaiveOrder(orderId, priceTicks, remaining, side);
            TreeMap<Long, NaiveLevel> book = (side == EventLayout.SIDE_BID) ? bids : asks;
            NaiveLevel level = book.computeIfAbsent(priceTicks, k -> new NaiveLevel());
            level.queue.addLast(order);
            level.volume += remaining;
            orderMap.put(orderId, order);
        }

        return EngineStatus.OK;
    }

    private long availableVolume(byte side, long limitPriceTicks, boolean isMarket) {
        long avail = 0L;
        if (side == EventLayout.SIDE_BID) {
            for (Map.Entry<Long, NaiveLevel> e : asks.entrySet()) {
                if (!isMarket && e.getKey() > limitPriceTicks) {
                    break;
                }
                avail += e.getValue().volume;
            }
        } else {
            for (Map.Entry<Long, NaiveLevel> e : bids.entrySet()) {
                if (!isMarket && e.getKey() < limitPriceTicks) {
                    break;
                }
                avail += e.getValue().volume;
            }
        }
        return avail;
    }

    public int cancelOrder(long orderId) {
        if (orderId <= 0L) {
            return EngineStatus.ERR_INVALID_ORDER_ID;
        }
        NaiveOrder order = orderMap.get(orderId);
        if (order == null) {
            return EngineStatus.ERR_UNKNOWN_ORDER;
        }
        TreeMap<Long, NaiveLevel> book = (order.side == EventLayout.SIDE_BID) ? bids : asks;
        NaiveLevel level = book.get(order.price);
        level.queue.remove(order);
        level.volume -= order.qty;
        if (level.queue.isEmpty()) {
            book.remove(order.price);
        }
        orderMap.remove(orderId);
        return EngineStatus.OK;
    }

    public int modifyOrder(long orderId, long newPriceTicks, int newQty) {
        if (orderId <= 0L) {
            return EngineStatus.ERR_INVALID_ORDER_ID;
        }
        NaiveOrder order = orderMap.get(orderId);
        if (order == null) {
            return EngineStatus.ERR_UNKNOWN_ORDER;
        }
        if (newQty < 0) {
            return EngineStatus.ERR_INVALID_QTY;
        }
        if (newQty == 0) {
            return cancelOrder(orderId);
        }
        if (!inBand(newPriceTicks)) {
            return EngineStatus.ERR_OUT_OF_BAND;
        }

        if (newPriceTicks == order.price && newQty <= order.qty) {
            if (newQty < order.qty) {
                TreeMap<Long, NaiveLevel> book = (order.side == EventLayout.SIDE_BID) ? bids : asks;
                NaiveLevel level = book.get(order.price);
                level.volume += (long) newQty - order.qty;
                order.qty = newQty;
            }
            return EngineStatus.OK;
        }

        byte side = order.side;
        cancelOrder(orderId);
        return addOrder(orderId, side, newPriceTicks, newQty, EventLayout.TIF_GTC);
    }

    public int bestBidLevel() {
        if (bids.isEmpty()) {
            return BitsetPriceLevels.NO_LEVEL;
        }
        return (int) (bids.firstKey() - basePriceTicks);
    }

    public int bestAskLevel() {
        if (asks.isEmpty()) {
            return BitsetPriceLevels.NO_LEVEL;
        }
        return (int) (asks.firstKey() - basePriceTicks);
    }

    public long bestBidPriceTicks() {
        return bids.isEmpty() ? Long.MIN_VALUE : bids.firstKey();
    }

    public long bestAskPriceTicks() {
        return asks.isEmpty() ? Long.MAX_VALUE : asks.firstKey();
    }

    public long bestBidQty() {
        return bids.isEmpty() ? 0L : bids.firstEntry().getValue().volume;
    }

    public long bestAskQty() {
        return asks.isEmpty() ? 0L : asks.firstEntry().getValue().volume;
    }

    public long bestBidOrderId() {
        if (bids.isEmpty()) {
            return -1L;
        }
        NaiveOrder head = bids.firstEntry().getValue().queue.peekFirst();
        return head == null ? -1L : head.orderId;
    }

    public long bestAskOrderId() {
        if (asks.isEmpty()) {
            return -1L;
        }
        NaiveOrder head = asks.firstEntry().getValue().queue.peekFirst();
        return head == null ? -1L : head.orderId;
    }
}