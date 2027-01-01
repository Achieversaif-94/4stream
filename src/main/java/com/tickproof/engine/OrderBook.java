package com.tickproof.engine;

import com.tickproof.collections.BitsetPriceLevels;
import com.tickproof.collections.LongIntHashMap;
import com.tickproof.model.EventLayout;
import com.tickproof.model.OrderPool;

/**
 * Single-threaded, zero-GC price-time priority matching engine.
 *
 * Supported TIF:
 *   - GTC (limit rests unfilled remainder)
 *   - IOC (fills available, drops remainder)
 *   - FOK (all-or-nothing; pre-scans eligible liquidity before any mutation)
 *   - MARKET (sweeps book, drops remainder, never rests)
 *
 * Modify semantics:
 *   - Same price and qty <= old qty: preserves FIFO queue priority
 *   - Price change or qty increase: cancel + add at tail (loses priority)
 */
public final class OrderBook {
    private final OrderPool pool;
    private final BitsetPriceLevels levels;
    private final LongIntHashMap orderMap;

    private FillSink fillSink;
    private long currentSeq;
    private long currentTsNs;
    private long totalFills;
    private long totalFillQty;

    public OrderBook(int poolCapacity, long basePriceTicks, int numTicks) {
        this.pool = new OrderPool(poolCapacity);
        this.levels = new BitsetPriceLevels(pool, basePriceTicks, numTicks);
        this.orderMap = new LongIntHashMap(poolCapacity);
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
        return pool.inUse();
    }

    public int capacity() {
        return pool.capacity();
    }

    public boolean hasOrder(long orderId) {
        return orderMap.containsKey(orderId);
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
        if (!isMarket && !levels.inBand(priceTicks)) {
            return EngineStatus.ERR_OUT_OF_BAND;
        }

        // GTC needs a pool slot if any remainder rests. Reject upfront when full
        // so we never partially match and then fail to rest the remainder.
        if (tif == EventLayout.TIF_GTC && pool.isFull()) {
            return EngineStatus.ERR_POOL_EXHAUSTED;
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
            int oppLevel = aggressorBid ? levels.bestAskLevel() : levels.bestBidLevel();
            if (oppLevel == BitsetPriceLevels.NO_LEVEL) {
                break;
            }
            long restingPrice = levels.priceAt(oppLevel);
            if (!isMarket) {
                if (aggressorBid && restingPrice > priceTicks) {
                    break;
                }
                if (!aggressorBid && restingPrice < priceTicks) {
                    break;
                }
            }

            int head = levels.levelHead(oppLevel);
            if (head == OrderPool.NONE) {
                break;
            }

            int restingQty = pool.qty(head);
            int fillQty = Math.min(remaining, restingQty);
            long restingOrderId = pool.orderId(head);

            emitFill(restingOrderId, restingPrice, fillQty, side);

            remaining -= fillQty;
            if (fillQty == restingQty) {
                levels.unlinkOrder(oppLevel, head, restingQty);
                orderMap.remove(restingOrderId);
                pool.free(head);
            } else {
                pool.setQty(head, restingQty - fillQty);
                levels.adjustVolume(oppLevel, -(long) fillQty);
            }
        }

        if (remaining > 0 && tif == EventLayout.TIF_GTC) {
            int idx = pool.allocate(orderId, priceTicks, remaining, side);
            if (idx == OrderPool.ERR_POOL_EXHAUSTED) {
                return EngineStatus.ERR_POOL_EXHAUSTED;
            }
            int lvl = levels.toLevelIdx(priceTicks);
            levels.appendOrder(lvl, idx, remaining);
            orderMap.put(orderId, idx);
        }

        return EngineStatus.OK;
    }

    private long availableVolume(byte side, long limitPriceTicks, boolean isMarket) {
        long avail = 0L;
        if (side == EventLayout.SIDE_BID) {
            int lvl = levels.bestAskLevel();
            while (lvl != BitsetPriceLevels.NO_LEVEL) {
                long p = levels.priceAt(lvl);
                if (!isMarket && p > limitPriceTicks) {
                    break;
                }
                avail += levels.levelVolume(lvl);
                lvl = levels.nextAskLevelAbove(lvl);
            }
        } else {
            int lvl = levels.bestBidLevel();
            while (lvl != BitsetPriceLevels.NO_LEVEL) {
                long p = levels.priceAt(lvl);
                if (!isMarket && p < limitPriceTicks) {
                    break;
                }
                avail += levels.levelVolume(lvl);
                lvl = levels.nextBidLevelBelow(lvl);
            }
        }
        return avail;
    }

    private void emitFill(long restingOrderId, long priceTicks, int qty, byte aggressorSide) {
        totalFills++;
        totalFillQty += qty;
        if (fillSink != null) {
            fillSink.onFill(
                currentSeq,
                currentTsNs,
                -1L,
                restingOrderId,
                priceTicks,
                qty,
                aggressorSide
            );
        }
    }

    public int cancelOrder(long orderId) {
        if (orderId <= 0L) {
            return EngineStatus.ERR_INVALID_ORDER_ID;
        }
        int idx = orderMap.get(orderId);
        if (idx < 0) {
            return EngineStatus.ERR_UNKNOWN_ORDER;
        }
        long price = pool.price(idx);
        int qty = pool.qty(idx);
        int lvl = levels.toLevelIdx(price);
        levels.unlinkOrder(lvl, idx, qty);
        orderMap.remove(orderId);
        pool.free(idx);
        return EngineStatus.OK;
    }

    public int modifyOrder(long orderId, long newPriceTicks, int newQty) {
        if (orderId <= 0L) {
            return EngineStatus.ERR_INVALID_ORDER_ID;
        }
        int idx = orderMap.get(orderId);
        if (idx < 0) {
            return EngineStatus.ERR_UNKNOWN_ORDER;
        }
        if (newQty < 0) {
            return EngineStatus.ERR_INVALID_QTY;
        }
        if (newQty == 0) {
            return cancelOrder(orderId);
        }
        if (!levels.inBand(newPriceTicks)) {
            return EngineStatus.ERR_OUT_OF_BAND;
        }

        long oldPrice = pool.price(idx);
        int oldQty = pool.qty(idx);
        byte side = pool.side(idx);
        int oldLvl = levels.toLevelIdx(oldPrice);

        if (newPriceTicks == oldPrice && newQty <= oldQty) {
            if (newQty < oldQty) {
                pool.setQty(idx, newQty);
                levels.adjustVolume(oldLvl, (long) newQty - oldQty);
            }
            return EngineStatus.OK;
        }

        // Price change or qty increase: cancel + add at tail.
        levels.unlinkOrder(oldLvl, idx, oldQty);
        orderMap.remove(orderId);
        pool.free(idx);

        return addOrder(orderId, side, newPriceTicks, newQty, EventLayout.TIF_GTC);
    }

    public int processEvent(
        long seqNum,
        long tsNs,
        long orderId,
        long priceTicks,
        int qty,
        byte op,
        byte side,
        byte tif
    ) {
        beginEvent(seqNum, tsNs);
        if (op == EventLayout.OP_ADD) {
            return addOrder(orderId, side, priceTicks, qty, tif);
        }
        if (op == EventLayout.OP_CANCEL || op == EventLayout.OP_DELETE) {
            return cancelOrder(orderId);
        }
        return EngineStatus.ERR_UNSUPPORTED_OP;
    }

    private static boolean isValidTif(byte tif) {
        return tif == EventLayout.TIF_GTC
            || tif == EventLayout.TIF_IOC
            || tif == EventLayout.TIF_FOK
            || tif == EventLayout.TIF_MARKET;
    }

    public int bestBidLevel() {
        return levels.bestBidLevel();
    }

    public int bestAskLevel() {
        return levels.bestAskLevel();
    }

    public long bestBidPriceTicks() {
        int lvl = levels.bestBidLevel();
        return lvl == BitsetPriceLevels.NO_LEVEL ? Long.MIN_VALUE : levels.priceAt(lvl);
    }

    public long bestAskPriceTicks() {
        int lvl = levels.bestAskLevel();
        return lvl == BitsetPriceLevels.NO_LEVEL ? Long.MAX_VALUE : levels.priceAt(lvl);
    }

    public long bestBidQty() {
        int lvl = levels.bestBidLevel();
        return lvl == BitsetPriceLevels.NO_LEVEL ? 0L : levels.levelVolume(lvl);
    }

    public long bestAskQty() {
        int lvl = levels.bestAskLevel();
        return lvl == BitsetPriceLevels.NO_LEVEL ? 0L : levels.levelVolume(lvl);
    }

    public long bestBidOrderId() {
        int lvl = levels.bestBidLevel();
        if (lvl == BitsetPriceLevels.NO_LEVEL) {
            return -1L;
        }
        int head = levels.levelHead(lvl);
        return head == OrderPool.NONE ? -1L : pool.orderId(head);
    }

    public long bestAskOrderId() {
        int lvl = levels.bestAskLevel();
        if (lvl == BitsetPriceLevels.NO_LEVEL) {
            return -1L;
        }
        int head = levels.levelHead(lvl);
        return head == OrderPool.NONE ? -1L : pool.orderId(head);
    }
}