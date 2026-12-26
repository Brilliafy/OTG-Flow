package com.pg85.otg;

/** Marker class for OTG-Flow (Flow Edition); stock OTG 9.7 does not contain it. */
public final class OTGFlow {
    public static final String EDITION = "Flow";
    public static final String VERSION = "v9.7.1V";

    private OTGFlow() {
    }

    public static boolean isFlowEdition() {
        return true;
    }
}
