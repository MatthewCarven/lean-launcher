package net.iderror.leanlauncher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Icons in three tiers, cheapest first:
 *   1. memory  (an LRU of bitmaps; dropped whole when memory is short)
 *   2. disk    (IconPack, one contiguous file)
 *   3. system  (LauncherApps; only when the pack has no up-to-date copy)
 * Anything fetched from the system is written to the pack straight away, so a
 * dropped icon comes back from disk, never from the system.
 */
final class IconCache {
    private static final String TAG = "LeanIconCache";

    interface Listener {
        void onIconLoaded(String key, Bitmap icon);
    }

    private static final class Held {
        final Bitmap bitmap;
        final long version;

        Held(Bitmap bitmap, long version) {
            this.bitmap = bitmap;
            this.version = version;
        }
    }

    final AtomicInteger fromMemory = new AtomicInteger();
    final AtomicInteger fromDisk = new AtomicInteger();
    final AtomicInteger fromSystem = new AtomicInteger();

    private final Context app;
    private final IconPack pack;
    private final int iconPx;
    private final LruCache<String, Held> memory;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lean-icons");
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> pending = new HashSet<>(); // main thread only
    private Listener listener;

    IconCache(Context context, IconPack pack, int iconPx) {
        this.app = context.getApplicationContext();
        this.pack = pack;
        this.iconPx = iconPx;
        android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        // An eighth of this app's heap, capped at 16 MB: about 180 icons at 144 px.
        int bytes = Math.min(am.getMemoryClass() * 1024 * 1024 / 8, 16 * 1024 * 1024);
        memory = new LruCache<String, Held>(bytes) {
            @Override
            protected int sizeOf(String key, Held h) {
                return h.bitmap.getAllocationByteCount();
            }
        };
        worker.execute(pack::open);
    }

    void setListener(Listener l) {
        listener = l;
    }

    ExecutorService worker() {
        return worker;
    }

    /** Main thread. The icon if it is in memory and current, else null (and a load is queued). */
    Bitmap getOrRequest(AppEntry e) {
        Held h = memory.get(e.key);
        if (h != null && h.version == e.version) {
            fromMemory.incrementAndGet();
            return h.bitmap;
        }
        if (pending.add(e.key)) {
            worker.execute(() -> load(e));
        }
        return null;
    }

    private void load(AppEntry e) {
        Bitmap bmp = null;
        byte[] png = pack.get(e.key, e.version);
        if (png != null) {
            bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp != null) fromDisk.incrementAndGet();
        }
        if (bmp == null) {
            bmp = loadFromSystem(e);
            if (bmp != null) {
                fromSystem.incrementAndGet();
                ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                pack.put(e.key, e.version, out.toByteArray());
            }
        }
        final Bitmap result = bmp;
        main.post(() -> {
            pending.remove(e.key);
            if (result == null) return;
            memory.put(e.key, new Held(result, e.version));
            if (listener != null) listener.onIconLoaded(e.key, result);
        });
    }

    private Bitmap loadFromSystem(AppEntry e) {
        try {
            LauncherApps la = app.getSystemService(LauncherApps.class);
            Intent intent = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(e.component());
            LauncherActivityInfo info = la.resolveActivity(intent, Process.myUserHandle());
            if (info == null) return null;
            Drawable d = info.getIcon(app.getResources().getDisplayMetrics().densityDpi);
            if (d == null) return null;
            Bitmap b = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            d.setBounds(0, 0, iconPx, iconPx);
            d.draw(c);
            return b;
        } catch (RuntimeException ex) {
            Log.w(TAG, "No icon from the system for " + e.key, ex);
            return null;
        }
    }

    /** Forget a package's icons in memory (it was updated or removed). */
    void forgetPackage(String pkg) {
        String prefix = pkg + "/";
        for (String key : memory.snapshot().keySet()) {
            if (key.startsWith(prefix)) memory.remove(key);
        }
    }

    /** Low memory: let go of every bitmap. The pack on disk is untouched. */
    void dropMemory() {
        memory.evictAll();
    }

    void trimMemoryToHalf() {
        memory.trimToSize(memory.maxSize() / 2);
    }

    int inMemory() {
        return memory.size() == 0 ? 0 : memory.snapshot().size();
    }

    int memoryBytes() {
        return memory.size();
    }
}
