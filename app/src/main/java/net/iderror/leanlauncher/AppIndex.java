package net.iderror.leanlauncher;

import android.util.AtomicFile;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The app list as last seen, saved to disk so the home screen can draw names and
 * placeholders on the first frame without asking the system for anything.
 */
final class AppIndex {
    private static final String TAG = "LeanAppIndex";
    private static final int MAGIC = 0x4C414958; // "LAIX"
    private static final int FORMAT = 1;

    private final AtomicFile file;

    AppIndex(File dir) {
        file = new AtomicFile(new File(dir, "apps.idx"));
    }

    List<AppEntry> read() {
        List<AppEntry> out = new ArrayList<>();
        try (FileInputStream fis = file.openRead();
             DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(fis))) {
            if (in.readInt() != MAGIC || in.readInt() != FORMAT) return out;
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                String pkg = in.readUTF();
                String cls = in.readUTF();
                String label = in.readUTF();
                long ver = in.readLong();
                out.add(new AppEntry(pkg, cls, label, ver));
            }
        } catch (java.io.FileNotFoundException e) {
            // First run: nothing saved yet.
        } catch (IOException e) {
            Log.w(TAG, "App index unreadable, starting empty", e);
            out.clear();
        }
        return out;
    }

    void write(List<AppEntry> apps) {
        FileOutputStream fos = null;
        try {
            fos = file.startWrite();
            DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(fos));
            out.writeInt(MAGIC);
            out.writeInt(FORMAT);
            out.writeInt(apps.size());
            for (AppEntry a : apps) {
                out.writeUTF(a.pkg);
                out.writeUTF(a.cls);
                out.writeUTF(a.label);
                out.writeLong(a.version);
            }
            out.flush();
            file.finishWrite(fos);
        } catch (IOException e) {
            Log.w(TAG, "Could not save app index", e);
            if (fos != null) file.failWrite(fos);
        }
    }
}
