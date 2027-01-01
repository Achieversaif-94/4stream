package com.tickproof.model;

/**
 * Fixed 40-byte little-endian binary layout for events.bin.
 *
 * Why 40 bytes (not 32):
 *   seqNum[8] + tsNs[8] + orderId[8] + priceTicks[8] = 32 bytes
 *   qty[4] + op[1] + side[1] + tif[1] + padding[1]   =  8 bytes
 *   Total = 40 bytes. Clean 8-byte aligned, zero string parsing on the hot path.
 *
 * Prices are stored as long ticks (1 tick = $0.0001, matching LOBSTER).
 * Example: $150.25 -> 1502500L.
 */
public final class EventLayout {
    private EventLayout() {}

    public static final int EVENT_BYTES = 40;

    public static final int OFF_SEQ_NUM     = 0;   // long  (8 bytes)
    public static final int OFF_TS_NS       = 8;   // long  (8 bytes)
    public static final int OFF_ORDER_ID    = 16;  // long  (8 bytes)
    public static final int OFF_PRICE_TICKS = 24;  // long  (8 bytes)
    public static final int OFF_QTY         = 32;  // int   (4 bytes)
    public static final int OFF_OP          = 36;  // byte  (1 byte)
    public static final int OFF_SIDE        = 37;  // byte  (1 byte)
    public static final int OFF_TIF         = 38;  // byte  (1 byte)
    public static final int OFF_PADDING     = 39;  // byte  (1 byte)

    // Operation codes aligned with LOBSTER message types
    public static final byte OP_ADD            = 1;
    public static final byte OP_CANCEL         = 2;
    public static final byte OP_DELETE         = 3;
    public static final byte OP_EXECUTE        = 4;
    public static final byte OP_HIDDEN_EXECUTE = 5; // LOBSTER type 5: hidden liquidity
    public static final byte OP_CROSS_TRADE    = 6;
    public static final byte OP_HALT           = 7;

    // Side codes
    public static final byte SIDE_NONE = 0;
    public static final byte SIDE_BID  = 1;
    public static final byte SIDE_ASK  = 2;

    // Time-in-force / order type codes
    public static final byte TIF_NONE   = 0;
    public static final byte TIF_GTC    = 1;
    public static final byte TIF_IOC    = 2;
    public static final byte TIF_FOK    = 3;
    public static final byte TIF_MARKET = 4;
}