package com.w2q.bt;

import android.webkit.MimeTypeMap;

import java.io.File;
import java.nio.charset.Charset;
import java.util.Locale;

/** File name / type helpers. Peer-supplied names are untrusted. */
public final class FileNames {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    /** FAT32/vfat (QIN SD card) and MediaStore both reject these. */
    private static final String ILLEGAL = "\\/:*?\"<>|";
    private static final int MAX_BYTES = 120;

    private FileNames() {}

    public enum Kind { IMAGE, AUDIO, VIDEO, OTHER }

    public static String sanitize(String raw) {
        if (raw == null) raw = "";
        // Drop any path component ("../../x", "/sdcard/x") – path traversal protection.
        int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String s = slash >= 0 ? raw.substring(slash + 1) : raw;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || ILLEGAL.indexOf(c) >= 0) {
                b.append('_');
            } else if (Character.isISOControl(c) || c == '\u202E' || c == '\u202D') {
                // RTL override chars can disguise extensions ("gpj.exe") – strip them.
                continue;
            } else {
                b.append(c);
            }
        }
        s = b.toString().trim();
        while (s.startsWith(".")) s = s.substring(1); // no hidden files
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) s = "file";
        return truncateUtf8(s, MAX_BYTES);
    }

    /** Keeps the extension while trimming the base name to fit {@code maxBytes} UTF-8 bytes. */
    static String truncateUtf8(String s, int maxBytes) {
        if (s.getBytes(UTF8).length <= maxBytes) return s;
        String ext = extension(s);
        String dotExt = ext.isEmpty() ? "" : "." + ext;
        String base = s.substring(0, s.length() - dotExt.length());
        while (!base.isEmpty() && (base + dotExt).getBytes(UTF8).length > maxBytes) {
            int cut = base.length() - 1;
            if (cut > 0 && Character.isLowSurrogate(base.charAt(cut))) cut--;
            base = base.substring(0, cut);
        }
        if (base.isEmpty()) base = "file";
        return base + dotExt;
    }

    public static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) return "";
        String ext = name.substring(dot + 1);
        return ext.length() <= 8 ? ext : "";
    }

    /** Returns a non-existing file in dir: "a.jpg", "a (1).jpg", "a (2).jpg"... */
    public static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String ext = extension(name);
        String dotExt = ext.isEmpty() ? "" : "." + ext;
        String base = name.substring(0, name.length() - dotExt.length());
        for (int i = 1; i < 10000; i++) {
            f = new File(dir, base + " (" + i + ")" + dotExt);
            if (!f.exists()) return f;
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + dotExt);
    }

    /** Trust the extension over the peer's MIME when they disagree or the MIME is generic. */
    public static String mimeFor(String name, String announced) {
        String ext = extension(name).toLowerCase(Locale.US);
        String fromExt = ext.isEmpty() ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (fromExt == null) {
            // Not in KitKat's MimeTypeMap.
            if ("m4a".equals(ext)) fromExt = "audio/mp4";
            else if ("opus".equals(ext)) fromExt = "audio/ogg";
            else if ("heic".equals(ext) || "heif".equals(ext)) fromExt = "image/heif";
            else if ("webp".equals(ext)) fromExt = "image/webp";
            else if ("amr".equals(ext)) fromExt = "audio/amr";
            else if ("3ga".equals(ext)) fromExt = "audio/3gpp";
        }
        if (fromExt != null) return fromExt;
        if (announced != null && !announced.isEmpty() && !"application/octet-stream".equals(announced)) {
            return announced;
        }
        return "application/octet-stream";
    }

    public static Kind kindOf(String mime) {
        if (mime == null) return Kind.OTHER;
        if (mime.startsWith("image/")) return Kind.IMAGE;
        if (mime.startsWith("audio/")) return Kind.AUDIO;
        if (mime.startsWith("video/")) return Kind.VIDEO;
        return Kind.OTHER;
    }

    /**
     * Formats Android 4.4 cannot open even after a successful transfer. The transfer is still
     * allowed (the file is intact), the UI just warns the user.
     */
    public static boolean unsupportedOnKitKat(String name, String mime) {
        String ext = extension(name).toLowerCase(Locale.US);
        // FLAC, MP3, AAC/M4A, AMR, OGG-Vorbis, WAV, JPEG, PNG, GIF, static WebP are fine on 4.4.
        return ext.equals("heic") || ext.equals("heif") || ext.equals("opus") || ext.equals("avif")
                || "image/heif".equals(mime) || "image/heic".equals(mime) || "image/avif".equals(mime)
                || "audio/opus".equals(mime);
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
