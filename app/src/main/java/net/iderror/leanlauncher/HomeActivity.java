package net.iderror.leanlauncher;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.PopupMenu;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The home screen: one scrolling grid of apps over the wallpaper.
 *
 * Start-up order, "less than realtime" on purpose:
 *   1. Read our own app index file and draw names with placeholders (first frame).
 *   2. Ask the icon cache for the visible icons: memory, then the pack file,
 *      and only then the system.
 *   3. In the background, ask the system for the current app list, and update
 *      the grid and the index only if something changed.
 */
public class HomeActivity extends Activity
        implements IconCache.Listener, BadgeStore.Listener {

    private static final int MENU_INFO = 1;
    private static final int MENU_UNINSTALL = 2;
    private static final int MENU_DROP = 3;
    private static final int MENU_REFRESH = 4;
    private static final int MENU_BADGES = 5;
    private static final int MENU_STATS = 6;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService listWorker = Executors.newSingleThreadExecutor();
    private final Runnable refresh = this::refreshFromSystem;

    private Lean lean;
    private LauncherApps launcherApps;
    private GridView grid;
    private Adapter adapter;
    private List<AppEntry> apps = new ArrayList<>();
    private boolean dropped;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        lean = Lean.get(this);
        launcherApps = getSystemService(LauncherApps.class);

        drawBehindSystemBars();
        grid = new GridView(this);
        float d = getResources().getDisplayMetrics().density;
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Math.round(76 * d));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(Math.round(4 * d));
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(false);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        grid.setOnApplyWindowInsetsListener(this::applyInsets);
        adapter = new Adapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, pos, id) -> launch(adapter.getItem(pos), view));
        grid.setOnItemLongClickListener((parent, view, pos, id) -> {
            showMenu(adapter.getItem(pos), view);
            return true;
        });
        setContentView(grid);

        // 1. Our own index first: names and placeholders on the very first frame.
        apps = lean.appIndex.read();
        adapter.notifyDataSetChanged();

        lean.icons.setListener(this);
        lean.badges.setListener(this);
        launcherApps.registerCallback(packageCallback, main);
        ignoreBack();

        // 3. Then check with the system, off the main thread.
        scheduleRefresh(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (dropped) {
            dropped = false;
            adapter.notifyDataSetChanged(); // visible cells reload from the pack file
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home pressed while already home: back to the top.
        if (hasWindowFocus()) grid.smoothScrollToPosition(0);
    }

    @Override
    protected void onDestroy() {
        launcherApps.unregisterCallback(packageCallback);
        lean.icons.setListener(null);
        lean.badges.setListener(null);
        main.removeCallbacks(refresh);
        listWorker.shutdown();
        super.onDestroy();
    }

    // ---- Memory ---------------------------------------------------------------------------

    @Override
    @SuppressWarnings("deprecation")
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND
                || level == TRIM_MEMORY_RUNNING_LOW
                || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            dropAll();
        } else if (level >= TRIM_MEMORY_UI_HIDDEN) {
            lean.icons.trimMemoryToHalf();
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        dropAll();
    }

    /** Let go of every icon bitmap and the badge map. Both come back from disk. */
    private void dropAll() {
        lean.icons.dropMemory();
        lean.badges.dropMemory();
        for (int i = 0; i < grid.getChildCount(); i++) {
            View v = grid.getChildAt(i);
            if (v instanceof AppCellView) ((AppCellView) v).setIcon(null);
        }
        dropped = true;
    }

    // ---- App list -------------------------------------------------------------------------

    private void scheduleRefresh(long delayMs) {
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, delayMs);
    }

    private void refreshFromSystem() {
        if (listWorker.isShutdown()) return;
        listWorker.execute(() -> {
            UserHandle me = Process.myUserHandle();
            PackageManager pm = getPackageManager();
            Map<String, Long> versions = new HashMap<>();
            List<AppEntry> fresh = new ArrayList<>();
            for (LauncherActivityInfo info : launcherApps.getActivityList(null, me)) {
                ComponentName cn = info.getComponentName();
                if (cn.getPackageName().equals(getPackageName())) continue;
                Long ver = versions.get(cn.getPackageName());
                if (ver == null) {
                    try {
                        ver = pm.getPackageInfo(cn.getPackageName(), 0).lastUpdateTime;
                    } catch (PackageManager.NameNotFoundException e) {
                        ver = 0L;
                    }
                    versions.put(cn.getPackageName(), ver);
                }
                CharSequence label = info.getLabel();
                fresh.add(new AppEntry(cn.getPackageName(), cn.getClassName(),
                        label == null ? cn.getPackageName() : label.toString(), ver));
            }
            Collator col = Collator.getInstance();
            col.setStrength(Collator.PRIMARY);
            fresh.sort((a, b) -> col.compare(a.label, b.label));

            main.post(() -> {
                if (!sameList(apps, fresh)) {
                    apps = fresh;
                    adapter.notifyDataSetChanged();
                    listWorker.execute(() -> lean.appIndex.write(fresh));
                }
                Set<String> keep = new HashSet<>();
                for (AppEntry a : fresh) keep.add(a.key);
                lean.icons.worker().execute(() -> lean.pack.retain(keep));
            });
        });
    }

    private static boolean sameList(List<AppEntry> a, List<AppEntry> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).sameAs(b.get(i))) return false;
        }
        return true;
    }

    private final LauncherApps.Callback packageCallback = new LauncherApps.Callback() {
        @Override
        public void onPackageRemoved(String pkg, UserHandle user) {
            lean.icons.forgetPackage(pkg);
            scheduleRefresh(500);
        }

        @Override
        public void onPackageAdded(String pkg, UserHandle user) {
            scheduleRefresh(500);
        }

        @Override
        public void onPackageChanged(String pkg, UserHandle user) {
            lean.icons.forgetPackage(pkg);
            scheduleRefresh(500);
        }

        @Override
        public void onPackagesAvailable(String[] pkgs, UserHandle user, boolean replacing) {
            scheduleRefresh(500);
        }

        @Override
        public void onPackagesUnavailable(String[] pkgs, UserHandle user, boolean replacing) {
            scheduleRefresh(500);
        }
    };

    // ---- Icons and badges arriving --------------------------------------------------------

    @Override
    public void onIconLoaded(String key, Bitmap icon) {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View v = grid.getChildAt(i);
            if (v instanceof AppCellView) {
                AppCellView cell = (AppCellView) v;
                if (cell.entry != null && cell.entry.key.equals(key)) cell.setIcon(icon);
            }
        }
    }

    @Override
    public void onBadgesChanged() {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View v = grid.getChildAt(i);
            if (v instanceof AppCellView) {
                AppCellView cell = (AppCellView) v;
                if (cell.entry != null) cell.setBadge(lean.badges.get(cell.entry.pkg));
            }
        }
    }

    // ---- Actions --------------------------------------------------------------------------

    private void launch(AppEntry e, View from) {
        Rect bounds = new Rect();
        from.getGlobalVisibleRect(bounds);
        Bundle opts = ActivityOptions.makeClipRevealAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle();
        try {
            launcherApps.startMainActivity(e.component(), Process.myUserHandle(), bounds, opts);
        } catch (ActivityNotFoundException | SecurityException ex) {
            Toast.makeText(this, e.label + " can't be opened", Toast.LENGTH_SHORT).show();
            scheduleRefresh(0);
        }
    }

    private void showMenu(AppEntry e, View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, MENU_INFO, 0, "App info");
        pm.getMenu().add(0, MENU_UNINSTALL, 1, "Uninstall");
        pm.getMenu().add(0, MENU_DROP, 2, "Drop icons from memory (test)");
        pm.getMenu().add(0, MENU_STATS, 3, "Icon cache stats");
        pm.getMenu().add(0, MENU_REFRESH, 4, "Refresh all icons");
        if (badgesBuiltIn()) pm.getMenu().add(0, MENU_BADGES, 5, "Badge access");
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case MENU_INFO:
                    launcherApps.startAppDetailsActivity(e.component(), Process.myUserHandle(), null, null);
                    return true;
                case MENU_UNINSTALL:
                    startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + e.pkg)));
                    return true;
                case MENU_DROP:
                    dropAll();
                    main.postDelayed(() -> {
                        dropped = false;
                        adapter.notifyDataSetChanged();
                    }, 600); // long enough to see the placeholders
                    return true;
                case MENU_STATS:
                    showStats();
                    return true;
                case MENU_REFRESH:
                    lean.icons.dropMemory();
                    lean.icons.worker().execute(lean.pack::clear);
                    dropAll();
                    dropped = false;
                    main.postDelayed(adapter::notifyDataSetChanged, 100);
                    return true;
                case MENU_BADGES:
                    openBadgeAccess();
                    return true;
            }
            return false;
        });
        pm.show();
    }

    private void showStats() {
        IconCache c = lean.icons;
        lean.icons.worker().execute(() -> {
            String msg = "Cache file\n"
                    + "  " + lean.pack.count() + " icons, " + (lean.pack.fileBytes() / 1024) + " KB"
                    + " (" + (lean.pack.deadBytes() / 1024) + " KB unused)\n\n"
                    + "In memory\n"
                    + "  " + c.inMemory() + " icons, " + (c.memoryBytes() / 1024) + " KB\n\n"
                    + "Icons served since the launcher started\n"
                    + "  " + c.fromMemory.get() + " from memory\n"
                    + "  " + c.fromDisk.get() + " from the cache file\n"
                    + "  " + c.fromSystem.get() + " from the system";
            // A dialog, not a toast: a toast cuts this to two lines.
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Icon cache stats")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .show();
            });
        });
    }

    /** False when the manifest leaves BadgeListener out (build 2 does, for the install test). */
    private boolean badgesBuiltIn() {
        try {
            getPackageManager().getServiceInfo(new ComponentName(this, BadgeListener.class), 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void openBadgeAccess() {
        Intent i;
        if (Build.VERSION.SDK_INT >= 30) {
            i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                            new ComponentName(this, BadgeListener.class).flattenToString());
        } else {
            i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
        }
        try {
            startActivity(i);
        } catch (ActivityNotFoundException ex) {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    // ---- Window ---------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void drawBehindSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @SuppressWarnings("deprecation")
    private WindowInsets applyInsets(View v, WindowInsets insets) {
        int top, bottom, left, right;
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top = b.top; bottom = b.bottom; left = b.left; right = b.right;
        } else {
            top = insets.getSystemWindowInsetTop();
            bottom = insets.getSystemWindowInsetBottom();
            left = insets.getSystemWindowInsetLeft();
            right = insets.getSystemWindowInsetRight();
        }
        int pad = Math.round(8 * getResources().getDisplayMetrics().density);
        v.setPadding(left + pad, top + pad, right + pad, bottom + pad);
        return insets;
    }

    /** Back does nothing on a home screen. */
    private void ignoreBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> { });
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Older Android: also nothing.
    }

    // ---- Grid adapter ---------------------------------------------------------------------

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public AppEntry getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return apps.get(position).key.hashCode();
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            AppCellView cell = convert instanceof AppCellView
                    ? (AppCellView) convert : new AppCellView(HomeActivity.this, lean.iconPx);
            if (cell.getLayoutParams() == null) {
                cell.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            AppEntry e = apps.get(position);
            // 2. Memory or a queued load; never blocks.
            cell.bind(e, lean.icons.getOrRequest(e), lean.badges.get(e.pkg));
            return cell;
        }
    }
}
