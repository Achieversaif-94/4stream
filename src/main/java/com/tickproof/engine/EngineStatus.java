package com.tickproof.engine;

public final class EngineStatus {
    private EngineStatus() {}

    public static final int OK = 0;

    public static final int ERR_INVALID_QTY         = -1;
    public static final int ERR_INVALID_ORDER_ID    = -2;
    public static final int ERR_DUPLICATE_ORDER_ID  = -3;
    public static final int ERR_OUT_OF_BAND         = -4;
    public static final int ERR_POOL_EXHAUSTED      = -5;
    public static final int ERR_UNKNOWN_ORDER       = -6;
    public static final int ERR_FOK_REJECTED        = -7;
    public static final int ERR_INVALID_TIF         = -8;
    public static final int ERR_INVALID_SIDE        = -9;
    public static final int ERR_UNSUPPORTED_OP      = -10;
}