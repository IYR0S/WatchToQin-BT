package com.w2q.bt;

import android.annotation.TargetApi;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import com.w2q.protocol.FileOffer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Moves a fully received + CRC-verified staging file to where the user can find it.
 *
 * <ul>
 *   <li>API ≥ 29 (watch): MediaStore insert into Pictures/WatchToQin, Music/WatchToQin or
 *   Download/WatchToQin – no storage permission needed under scoped storage.</li>
 *   <li>API &lt; 29 (QIN, 4.4): plain files under /sdcard/Pictures|Music|Download/WatchToQin and
 *   a MediaScanner call so Gallery / Music apps see them immediately (KitKat does NOT rescan
 *   automatically until reboot or SD remount).</li>
 * </ul>
 */
public abstract class Publisher {

    /** @return user-facing location, e.g. "Pictures/WatchToQin/a.jpg". */
    public abstract String publish(Context ctx, File complete, String safeName, FileOffer offer) throws IOException;

    /** Extra free bytes needed at the destination (0 when rename stays on the same volume). */
    public long extraSpaceNeeded(long size) {
        return 0;
    }

    public static Publisher forDevice() {
        return Build.VERSION.SDK_INT >= 29 ? new MediaStorePublisher() : new LegacyPublisher();
    }

    static String publicDirFor(String mime) {
        switch (FileNames.kindOf(mime)) {
            case IMAGE: return Environment.DIRECTORY_PICTURES;
            case AUDIO: return Environment.DIRECTORY_MUSIC;
            case VIDEO: return Environment.DIRECTORY_MOVIES;
            default: return Environment.DIRECTORY_DOWNLOADS;
        }
    }

    /** KitKat / pre-scoped-storage implementation. */
    public static final class LegacyPublisher extends Publisher {
        @Override
        public String publish(Context ctx, File complete, String safeName, FileOffer offer) throws IOException {
            String mime = FileNames.mimeFor(safeName, offer.mime);
            File dir = new File(Environment.getExternalStoragePublicDirectory(publicDirFor(mime)), BtConfig.FOLDER);
            if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
                // SD/USB storage busy (e.g. QIN connected to a PC as USB storage): keep it private.
                dir = new File(ctx.getFilesDir(), "received");
            }
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("cannot create " + dir + " (storage read-only or full?)");
            }
            File dest = FileNames.unique(dir, safeName);
            if (!complete.renameTo(dest)) {
                // Different volume (internal staging vs. SD card): copy then delete.
                copy(new FileInputStream(complete), new FileOutputStream(dest));
                if (dest.length() != complete.length()) {
                    //noinspection ResultOfMethodCallIgnored
                    dest.delete();
                    throw new IOException("copy to " + dir + " incomplete (storage full?)");
                }
                //noinspection ResultOfMethodCallIgnored
                complete.delete();
            }
            if (offer.modifiedMillis > 0) {
                //noinspection ResultOfMethodCallIgnored
                dest.setLastModified(offer.modifiedMillis);
            }
            MediaScannerConnection.scanFile(ctx.getApplicationContext(),
                    new String[]{dest.getAbsolutePath()}, new String[]{mime}, null);
            return dest.getAbsolutePath();
        }
    }

    /** Scoped-storage implementation for the watch (Wear OS 3+ = API 30+). */
    @TargetApi(29)
    public static final class MediaStorePublisher extends Publisher {
        @Override
        public long extraSpaceNeeded(long size) {
            return size; // staging file + MediaStore copy coexist until the copy finishes
        }

        @Override
        public String publish(Context ctx, File complete, String safeName, FileOffer offer) throws IOException {
            String mime = FileNames.mimeFor(safeName, offer.mime);
            FileNames.Kind kind = FileNames.kindOf(mime);
            Uri collection;
            String rootDir;
            switch (kind) {
                case IMAGE:
                    collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                    rootDir = Environment.DIRECTORY_PICTURES;
                    break;
                case AUDIO:
                    collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                    rootDir = Environment.DIRECTORY_MUSIC;
                    break;
                case VIDEO:
                    collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                    rootDir = Environment.DIRECTORY_MOVIES;
                    break;
                default:
                    collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                    rootDir = Environment.DIRECTORY_DOWNLOADS;
            }
            String relPath = rootDir + "/" + BtConfig.FOLDER;
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri item;
            try {
                item = cr.insert(collection, v);
            } catch (IllegalArgumentException e) {
                // MIME not allowed in that collection (e.g. unknown audio type): fall back to Downloads.
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + BtConfig.FOLDER);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_DOWNLOADS + "/" + BtConfig.FOLDER;
                item = cr.insert(collection, v);
            }
            if (item == null) throw new IOException("MediaStore refused the file (storage full?)");
            try {
                OutputStream os = cr.openOutputStream(item, "w");
                if (os == null) throw new IOException("cannot open MediaStore output");
                copy(new FileInputStream(complete), os);
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(item, done, null, null);
            } catch (IOException e) {
                cr.delete(item, null, null);
                throw e;
            }
            //noinspection ResultOfMethodCallIgnored
            complete.delete();
            return relPath + "/" + safeName;
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[32 * 1024];
        try {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            if (out instanceof FileOutputStream) {
                ((FileOutputStream) out).getFD().sync();
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
                // ignore
            }
            out.close();
        }
    }
}
