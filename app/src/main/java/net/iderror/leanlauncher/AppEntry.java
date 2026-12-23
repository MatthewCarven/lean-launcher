package net.iderror.leanlauncher;

import android.content.ComponentName;

/** One launchable activity, as kept in the app index file. Small on purpose. */
final class AppEntry {
    final String pkg;
    final String cls;
    final String label;
    /** Package lastUpdateTime. A new value means the cached icon may be stale. */
    final long version;
    final String key;

    AppEntry(String pkg, String cls, String label, long version) {
        this.pkg = pkg;
        this.cls = cls;
        this.label = label;
        this.version = version;
        this.key = pkg + "/" + cls;
    }

    ComponentName component() {
        return new ComponentName(pkg, cls);
    }

    boolean sameAs(AppEntry o) {
        return key.equals(o.key) && label.equals(o.label) && version == o.version;
    }
}
