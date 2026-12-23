package net.iderror.leanlauncher;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * All cached icons in one contiguous, append-only file (icons.pack).
 *
 * Record layout, big-endian:
 *   int    magic 'ICON'
 *   short  key length, then key bytes (UTF-8, "package/activity")
 *   long   version (package lastUpdateTime)
 *   int    data length (0 = tombstone: icon removed)
 *   int    CRC32 of the data
 *   bytes  data (PNG)
 *
 * The index lives only in memory and is rebuilt by walking the record headers at
 * start, so there is no second file to fall out of step. A record cut short by a
 * crash is dropped and the file truncated back to the last whole record.
 * Replaced and removed records leave dead bytes; compact() rewrites the file
 * once they outweigh the live ones.
 */
final class IconPack {
    private static final String TAG = "LeanIconPack";
    private static final int MAGIC = 0x49434F4E; // "ICON"
    private static final int FIXED_HEADER = 4 + 2 + 8 + 4 + 4;
    private static final long COMPACT_MIN_DEAD = 256 * 1024;

    private static final class Slot {
        final long dataOffset;
        final int length;
        final long version;
        final int crc;
        final int recordSize;

        Slot(long dataOffset, int length, long version, int crc, int recordSize) {
            this.dataOffset = dataOffset;
            this.length = length;
            this.version = version;
            this.crc = crc;
            this.recordSize = recordSize;
        }
    }

    private final File file;
    private final Map<String, Slot> index = new HashMap<>();
    private RandomAccessFile raf;
    private FileChannel channel;
    private long end;
    private long liveBytes;
    private long deadBytes;

    IconPack(File dir) {
        file = new File(dir, "icons.pack");
    }

    synchronized void open() {
        if (channel != null) return;
        try {
            raf = new RandomAccessFile(file, "rw");
            channel = raf.getChannel();
            scan();
        } catch (IOException e) {
            Log.w(TAG, "Cannot open icon pack, starting fresh", e);
            resetFile();
        }
    }

    private void scan() throws IOException {
        index.clear();
        liveBytes = 0;
        deadBytes = 0;
        long size = channel.size();
        long pos = 0;
        ByteBuffer head = ByteBuffer.allocate(6);
        while (pos + FIXED_HEADER <= size) {
            head.clear();
            if (channel.read(head, pos) != 6) break;
            head.flip();
            if (head.getInt() != MAGIC) break;
            int keyLen = head.getShort() & 0xFFFF;
            ByteBuffer rest = ByteBuffer.allocate(keyLen + 16);
            if (channel.read(rest, pos + 6) != rest.capacity()) break;
            rest.flip();
            byte[] keyBytes = new byte[keyLen];
            rest.get(keyBytes);
            long version = rest.getLong();
            int len = rest.getInt();
            int crc = rest.getInt();
            long dataOffset = pos + 6 + keyLen + 16;
            if (len < 0 || dataOffset + len > size) break; // cut short by a crash
            int recordSize = (int) (dataOffset + len - pos);
            String key = new String(keyBytes, StandardCharsets.UTF_8);
            Slot old = index.remove(key);
            if (old != null) {
                liveBytes -= old.recordSize;
                deadBytes += old.recordSize;
            }
            if (len == 0) {
                deadBytes += recordSize;
            } else {
                index.put(key, new Slot(dataOffset, len, version, crc, recordSize));
                liveBytes += recordSize;
            }
            pos = dataOffset + len;
        }
        if (pos < size) {
            Log.w(TAG, "Dropping " + (size - pos) + " unreadable bytes at the end of the pack");
            channel.truncate(pos);
        }
        end = pos;
    }

    /** The cached PNG for key, or null if missing, out of date or damaged. */
    byte[] get(String key, long version) {
        Slot s;
        FileChannel ch;
        synchronized (this) {
            s = index.get(key);
            ch = channel;
        }
        if (s == null || ch == null || s.version != version) return null;
        try {
            ByteBuffer buf = ByteBuffer.allocate(s.length);
            // Positional read: no shared file pointer, safe beside appends.
            while (buf.hasRemaining()) {
                if (ch.read(buf, s.dataOffset + buf.position()) < 0) return null;
            }
            byte[] data = buf.array();
            CRC32 c = new CRC32();
            c.update(data);
            if ((int) c.getValue() != s.crc) {
                Log.w(TAG, "Damaged icon for " + key + ", will fetch again");
                return null;
            }
            return data;
        } catch (IOException e) {
            Log.w(TAG, "Read failed for " + key, e);
            return null;
        }
    }

    synchronized boolean has(String key, long version) {
        Slot s = index.get(key);
        return s != null && s.version == version;
    }

    synchronized void put(String key, long version, byte[] data) {
        if (channel == null) return;
        try {
            Slot s = append(key, version, data);
            Slot old = index.put(key, s);
            liveBytes += s.recordSize;
            if (old != null) {
                liveBytes -= old.recordSize;
                deadBytes += old.recordSize;
            }
        } catch (IOException e) {
            Log.w(TAG, "Could not save icon for " + key, e);
        }
    }

    /** Write tombstones for every key not in keep (uninstalled apps), then compact if worth it. */
    synchronized void retain(Set<String> keep) {
        if (channel == null) return;
        for (String key : new ArrayList<>(index.keySet())) {
            if (keep.contains(key)) continue;
            try {
                Slot t = append(key, 0, new byte[0]);
                Slot old = index.remove(key);
                liveBytes -= old.recordSize;
                deadBytes += old.recordSize + t.recordSize;
            } catch (IOException e) {
                Log.w(TAG, "Could not drop icon for " + key, e);
            }
        }
        compactIfNeeded();
    }

    private Slot append(String key, long version, byte[] data) throws IOException {
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        CRC32 c = new CRC32();
        c.update(data);
        int crc = (int) c.getValue();
        ByteBuffer buf = ByteBuffer.allocate(FIXED_HEADER + keyBytes.length + data.length);
        buf.putInt(MAGIC).putShort((short) keyBytes.length).put(keyBytes)
                .putLong(version).putInt(data.length).putInt(crc).put(data);
        buf.flip();
        long start = end;
        while (buf.hasRemaining()) {
            channel.write(buf, start + buf.position());
        }
        end = start + buf.capacity();
        long dataOffset = start + FIXED_HEADER + keyBytes.length;
        return new Slot(dataOffset, data.length, version, crc, buf.capacity());
    }

    synchronized void compactIfNeeded() {
        if (deadBytes >= COMPACT_MIN_DEAD && deadBytes > liveBytes) compact();
    }

    /** Rewrite only the live records into a new file, then swap it in. */
    synchronized void compact() {
        if (channel == null) return;
        File tmp = new File(file.getPath() + ".tmp");
        try (RandomAccessFile out = new RandomAccessFile(tmp, "rw")) {
            out.setLength(0);
            FileChannel oc = out.getChannel();
            long pos = 0;
            for (Map.Entry<String, Slot> e : index.entrySet()) {
                Slot s = e.getValue();
                long recStart = s.dataOffset + s.length - s.recordSize;
                long copied = 0;
                while (copied < s.recordSize) {
                    copied += channel.transferTo(recStart + copied, s.recordSize - copied, oc.position(pos + copied));
                }
                pos += s.recordSize;
            }
            oc.force(true);
        } catch (IOException e) {
            Log.w(TAG, "Compaction failed, keeping the old pack", e);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        closeQuietly();
        if (!tmp.renameTo(file)) {
            Log.w(TAG, "Could not swap in the compacted pack");
        }
        open();
    }

    /** Throw every cached icon away (the "Refresh all icons" menu item). */
    synchronized void clear() {
        resetFile();
    }

    private void resetFile() {
        closeQuietly();
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        index.clear();
        liveBytes = 0;
        deadBytes = 0;
        end = 0;
        try {
            raf = new RandomAccessFile(file, "rw");
            channel = raf.getChannel();
        } catch (IOException e) {
            Log.e(TAG, "Icon pack unavailable; icons will come from the system each time", e);
        }
    }

    private void closeQuietly() {
        try {
            if (raf != null) raf.close();
        } catch (IOException ignored) {
        }
        raf = null;
        channel = null;
    }

    synchronized int count() {
        return index.size();
    }

    synchronized long fileBytes() {
        return end;
    }

    synchronized long deadBytes() {
        return deadBytes;
    }
}
