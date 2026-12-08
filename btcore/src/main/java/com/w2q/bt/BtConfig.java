package com.w2q.bt;

import java.util.UUID;

public final class BtConfig {
    private BtConfig() {}

    /** SDP service UUID shared by both apps. Never change it without bumping the protocol. */
    public static final UUID SERVICE_UUID = UUID.fromString("8f3b2c9e-5a41-4d7b-9e61-2c7d0a9b4f11");
    public static final String SERVICE_NAME = "W2Q File Transfer";

    /** Public folder name used on both devices for received files. */
    public static final String FOLDER = "WatchToQin";

    /** Android 4.4 caps discoverability at 300 s unless the firmware allows more. */
    public static final int DISCOVERABLE_SECONDS = 300;
}
