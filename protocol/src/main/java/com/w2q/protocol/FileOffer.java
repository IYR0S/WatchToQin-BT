package com.w2q.protocol;

/** Metadata the sender announces before streaming a file. */
public final class FileOffer {
    /** Transfer id chosen by the sender; unique per session and direction. */
    public final int id;
    /** Display name as sent by the peer; ALWAYS sanitise before using it as a path. */
    public final String name;
    public final long size;
    public final String mime;
    /** CRC32 of the whole file, verified by the receiver after DONE. */
    public final long crc32;
    public final long modifiedMillis;

    public FileOffer(int id, String name, long size, String mime, long crc32, long modifiedMillis) {
        this.id = id;
        this.name = name;
        this.size = size;
        this.mime = mime == null ? "application/octet-stream" : mime;
        this.crc32 = crc32;
        this.modifiedMillis = modifiedMillis;
    }

    /** Stable key used to match a partial download for resume. */
    public String resumeKey() {
        return name + "|" + size + "|" + Long.toHexString(crc32);
    }

    @Override
    public String toString() {
        return "FileOffer{" + id + ", " + name + ", " + size + "B, " + mime + "}";
    }
}
