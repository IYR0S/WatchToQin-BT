package com.w2q.bt;

import android.content.Context;

import com.w2q.protocol.FileOffer;
import com.w2q.protocol.IncomingHandler;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Receives into a private staging folder as "&lt;hash&gt;.part" (resumable), then hands the verified
 * file to a {@link Publisher}. Staging lives on the same volume as the destination where possible
 * so the final move is a cheap rename.
 */
public final class StagingIncomingHandler implements IncomingHandler {
    private static final long SAFETY_MARGIN = 5L * 1024 * 1024;
    private static final long STALE_PART_MS = 7L * 24 * 3600 * 1000;

    private final Context ctx;
    private final File stagingDir;
    private final Publisher publisher;

    public StagingIncomingHandler(Context ctx, Publisher publisher) {
        this.ctx = ctx.getApplicationContext();
        this.publisher = publisher;
        File ext = null;
        try {
            ext = ctx.getExternalFilesDir(null); // no permission needed on 4.4+
        } catch (RuntimeException ignored) {
            // storage not mounted
        }
        File base = ext != null ? ext : ctx.getFilesDir();
        this.stagingDir = new File(base, "incoming");
        //noinspection ResultOfMethodCallIgnored
        stagingDir.mkdirs();
        cleanupStale();
    }

    @Override
    public Target prepare(final FileOffer offer) throws IOException, Rejected {
        final String safeName = FileNames.sanitize(offer.name);
        if (!stagingDir.isDirectory() && !stagingDir.mkdirs()) {
            throw new IOException("storage unavailable (" + stagingDir + ")");
        }
        final File part = new File(stagingDir, hash(offer.resumeKey()) + ".part");
        long existing = part.isFile() ? part.length() : 0;
        if (existing > offer.size) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            existing = 0;
        }
        long need = (offer.size - existing) + publisher.extraSpaceNeeded(offer.size) + SAFETY_MARGIN;
        long free = stagingDir.getUsableSpace();
        if (free < need) {
            throw new Rejected("not enough storage: need " + FileNames.humanSize(need)
                    + ", free " + FileNames.humanSize(free));
        }
        final long resume = existing;
        if (resume > 0) BtLog.i("resuming " + safeName + " at " + resume + "/" + offer.size);
        return new Target() {
            @Override public long resumeOffset() { return resume; }

            @Override public OutputStream openOutput() throws IOException {
                return new FileOutputStream(part, true);
            }

            @Override public InputStream openForVerify() throws IOException {
                return new FileInputStream(part);
            }

            @Override public String commit() throws IOException {
                String where = publisher.publish(ctx, part, safeName, offer);
                BtLog.i("saved " + where);
                return where;
            }

            @Override public void abort(boolean keepPartial) {
                if (!keepPartial || part.length() == 0) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                }
            }
        };
    }

    private void cleanupStale() {
        File[] files = stagingDir.listFiles();
        if (files == null) return;
        long now = System.currentTimeMillis();
        for (File f : files) {
            if (f.getName().endsWith(".part") && now - f.lastModified() > STALE_PART_MS) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    static String hash(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(String.format("%02x", d[i]));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        } catch (java.io.UnsupportedEncodingException e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
