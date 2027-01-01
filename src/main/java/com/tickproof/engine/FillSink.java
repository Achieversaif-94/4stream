package com.tickproof.engine;

/**
 * Zero-allocation callback for matched fills.
 * Implementations must not allocate on the hot path.
 */
@FunctionalInterface
public interface FillSink {
    void onFill(
        long seqNum,
        long tsNs,
        long incomingOrderId,
        long restingOrderId,
        long priceTicks,
        int qty,
        byte aggressorSide
    );
}