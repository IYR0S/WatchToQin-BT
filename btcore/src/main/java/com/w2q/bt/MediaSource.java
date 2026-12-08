package com.w2q.bt;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import com.w2q.protocol.OutgoingFile;
import com.w2q.protocol.Session;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Lists images/audio from MediaStore and wraps them as {@link OutgoingFile}s. */
public final class MediaSource {
    private MediaSource() {}

    public static final class Entry implements OutgoingFile {
        private final ContentResolver resolver;
        public final Uri uri;
        private final String name;
        private final long size;
        private final String mime;
        private final long modified;
        private long crc = -1;

        public Entry(ContentResolver resolver, Uri uri, String name, long size, String mime, long modified) {
            this.resolver = resolver;
            this.uri = uri;
            this.name = name;
            this.size = size;
            this.mime = mime;
            this.modified = modified;
        }

        @Override public String name() { return name; }
        @Override public long size() { return size; }
        @Override public String mime() { return mime; }
        @Override public long modifiedMillis() { return modified; }

        @Override
        public synchronized long crc32() throws IOException {
            if (crc < 0) {
                long[] r = Session.crcOf(openRaw());
                if (r[1] != size) {
                    throw new IOException("file size changed (" + r[1] + " vs " + size
                            + ") – is it still being recorded/synced?");
                }
                crc = r[0];
            }
            return crc;
        }

        @Override
        public InputStream open(long offset) throws IOException {
            InputStream is = openRaw();
            skipFully(is, offset);
            return is;
        }

        private InputStream openRaw() throws IOException {
            InputStream is = resolver.openInputStream(uri);
            if (is == null) throw new FileNotFoundException("cannot open " + uri);
            return is;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** A plain file (e.g. something previously received into the app folder). */
    public static final class FileEntry implements OutgoingFile {
        private final File file;
        private final String mime;
        private long crc = -1;

        public FileEntry(File file) {
            this.file = file;
            this.mime = FileNames.mimeFor(file.getName(), null);
        }

        @Override public String name() { return file.getName(); }
        @Override public long size() { return file.length(); }
        @Override public String mime() { return mime; }
        @Override public long modifiedMillis() { return file.lastModified(); }

        @Override
        public synchronized long crc32() throws IOException {
            if (crc < 0) crc = Session.crcOf(new FileInputStream(file))[0];
            return crc;
        }

        @Override
        public InputStream open(long offset) throws IOException {
            InputStream is = new FileInputStream(file);
            skipFully(is, offset);
            return is;
        }
    }

    public static List<Entry> list(Context ctx, FileNames.Kind kind, int limit) {
        Uri collection = kind == FileNames.Kind.AUDIO
                ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        ContentResolver cr = ctx.getContentResolver();
        String[] proj = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATA, // deprecated on Q+, but the only name source on some 4.4 ROMs
        };
        String selection = null;
        if (Build.VERSION.SDK_INT >= 29) {
            selection = MediaStore.MediaColumns.IS_PENDING + "=0"; // skip files still being written
        }
        List<Entry> out = new ArrayList<Entry>();
        Cursor c = null;
        try {
            c = cr.query(collection, proj, selection, null, MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (c == null) return out;
            while (c.moveToNext() && out.size() < limit) {
                long id = c.getLong(0);
                Uri uri = Uri.withAppendedPath(collection, String.valueOf(id));
                String name = c.getString(1);
                String data = c.getString(5);
                if ((name == null || name.isEmpty()) && data != null) name = new File(data).getName();
                if (name == null || name.isEmpty()) name = (kind == FileNames.Kind.AUDIO ? "audio_" : "image_") + id;
                long size = c.getLong(2);
                if (size <= 0) size = statSize(cr, uri);
                if (size < 0) continue; // unreadable (e.g. cloud placeholder) – hide it
                String mime = FileNames.mimeFor(name, c.getString(3));
                long modified = c.getLong(4) * 1000L;
                out.add(new Entry(cr, uri, name, size, mime, modified));
            }
        } catch (SecurityException e) {
            BtLog.w("media permission missing", e);
        } catch (RuntimeException e) {
            BtLog.w("MediaStore query failed", e);
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    static long statSize(ContentResolver cr, Uri uri) {
        AssetFileDescriptor fd = null;
        try {
            fd = cr.openAssetFileDescriptor(uri, "r");
            return fd == null ? -1 : fd.getLength();
        } catch (IOException e) {
            return -1;
        } catch (RuntimeException e) {
            return -1;
        } finally {
            if (fd != null) {
                try {
                    fd.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
        }
    }

    static void skipFully(InputStream is, long n) throws IOException {
        byte[] scratch = null;
        while (n > 0) {
            long s = is.skip(n);
            if (s > 0) {
                n -= s;
                continue;
            }
            // Some content providers' streams return 0 from skip(): read and discard instead.
            if (scratch == null) scratch = new byte[16 * 1024];
            int r = is.read(scratch, 0, (int) Math.min(scratch.length, n));
            if (r < 0) throw new IOException("file shorter than resume offset");
            n -= r;
        }
    }
}
