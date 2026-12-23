package net.iderror.leanlauncher;

import android.app.Notification;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Map;

/**
 * Counts the notifications each app has showing and hands the counts to
 * BadgeStore. Runs only after the user allows notification access.
 * Ongoing notifications (music, downloads) and group summaries are not counted.
 */
public class BadgeListener extends NotificationListenerService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable recount = this::recount;

    @Override
    public void onListenerConnected() {
        schedule();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        schedule();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        schedule();
    }

    @Override
    public void onListenerDisconnected() {
        main.removeCallbacks(recount);
        Lean.get(this).badges.setAll(new HashMap<>());
    }

    /** Bursts of notifications become one recount. */
    private void schedule() {
        main.removeCallbacks(recount);
        main.postDelayed(recount, 300);
    }

    private void recount() {
        StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (SecurityException | IllegalStateException e) {
            return; // not connected (any more)
        }
        Map<String, Integer> counts = new HashMap<>();
        if (active != null) {
            for (StatusBarNotification sbn : active) {
                int flags = sbn.getNotification().flags;
                if ((flags & Notification.FLAG_ONGOING_EVENT) != 0) continue;
                if ((flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                if (getPackageName().equals(sbn.getPackageName())) continue;
                counts.merge(sbn.getPackageName(), 1, Integer::sum);
            }
        }
        Lean.get(this).badges.setAll(counts);
    }
}
