package net.iderror.leanlauncher;

import android.content.Context;

import java.io.File;

/** Process-wide singletons, so a recreated activity keeps its caches. */
final class Lean {
    private static Lean instance;

    final File dir;
    final AppIndex appIndex;
    final IconPack pack;
    final IconCache icons;
    final BadgeStore badges;
    final int iconPx;

    private Lean(Context context) {
        Context app = context.getApplicationContext();
        dir = app.getNoBackupFilesDir();
        iconPx = Math.round(48 * app.getResources().getDisplayMetrics().density);
        appIndex = new AppIndex(dir);
        pack = new IconPack(dir);
        icons = new IconCache(app, pack, iconPx);
        badges = new BadgeStore(dir, icons.worker());
    }

    static synchronized Lean get(Context context) {
        if (instance == null) instance = new Lean(context);
        return instance;
    }
}
