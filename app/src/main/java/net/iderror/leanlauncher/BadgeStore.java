package net.iderror.leanlauncher;

import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Notification counts per package. Kept apart from the icons and drawn on top of
 * them, so a badge changing never touches the icon cache. Saved to a tiny file
 * (badges.dat) so the map can be dropped under low memory and read back without
 * waiting for the notification listener.
 */
final class BadgeStore {
    private static final String TAG = "LeanBadges";
    private static final int MAGIC = 0x4C424447; // "LBDG"

    interface Listener {
        void onBadgesChanged();
    }

    private final AtomicFile file;
    private final Executor io;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Map<String, Integer> counts; // null = dropped, read again on demand
    private boolean loading;
    private Listener listener;

    BadgeStore(File dir, Executor io) {
        this.file = new AtomicFile(new File(dir, "badges.dat"));
        this.io = io;
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** Main thread. 0 while the map is dropped; it reloads in the background and redraws. */
    int get(String pkg) {
        Map<String, Integer> m = counts;
        if (m == null) {
            if (!loading) {
                loading = true;
                io.execute(() -> {
                    Map<String, Integer> read = readFile();
                    main.post(() -> {
                        loading = false;
                        if (counts == null) counts = read;
                        notifyChanged();
                    });
                });
            }
            return 0;
        }
        Integer n = m.get(pkg);
        return n == null ? 0 : n;
    }

    /** From the listener service (main thread): the full, fresh set of counts. */
    void setAll(Map<String, Integer> fresh) {
        counts = fresh;
        final Map<String, Integer> copy = new HashMap<>(fresh);
        io.execute(() -> writeFile(copy));
        notifyChanged();
    }

    void dropMemory() {
        counts = null;
    }

    private void notifyChanged() {
        if (listener != null) listener.onBadgesChanged();
    }

    private Map<String, Integer> readFile() {
        Map<String, Integer> m = new HashMap<>();
        try (DataInputStream in = new DataInputStream(file.openRead())) {
            if (in.readInt() != MAGIC) return m;
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                String pkg = in.readUTF();
                m.put(pkg, in.readInt());
            }
        } catch (java.io.FileNotFoundException e) {
            // No badges saved yet.
        } catch (IOException e) {
            Log.w(TAG, "Badge file unreadable", e);
            m.clear();
        }
        return m;
    }

    private void writeFile(Map<String, Integer> m) {
        FileOutputStream fos = null;
        try {
            fos = file.startWrite();
            DataOutputStream out = new DataOutputStream(fos);
            out.writeInt(MAGIC);
            out.writeInt(m.size());
            for (Map.Entry<String, Integer> e : m.entrySet()) {
                out.writeUTF(e.getKey());
                out.writeInt(e.getValue());
            }
            out.flush();
            file.finishWrite(fos);
        } catch (IOException e) {
            Log.w(TAG, "Could not save badges", e);
            if (fos != null) file.failWrite(fos);
        }
    }
}
