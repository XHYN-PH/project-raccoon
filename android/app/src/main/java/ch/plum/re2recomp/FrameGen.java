package ch.plum.re2recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.Os;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Frame generation settings, the user's Lossless.dll and the hand-over to the native side (gfx/framegen). */
final class FrameGen {
    static final String PREF_MULT = "fg_mult";   // 0 (off) | 2 | 3
    static final String PREF_PERF = "fg_perf";
    static final String PREF_FLOW = "fg_flow";   // motion detail in percent: 25 | 50 | 75 | 100

    static File dir(Context c) { return new File(c.getFilesDir(), "framegen"); }
    static File dll(Context c) { return new File(dir(c), "Lossless.dll"); }
    private static File statusFile(Context c) { return new File(dir(c), "status.txt"); }

    /** What the engine said in the last game run, or "" when it has not run. */
    static String lastStatus(Context c) {
        try {
            return new String(Files.readAllBytes(statusFile(c).toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** Copies the picked file into the app; false when it is not a Windows DLL. */
    static boolean importDll(Context c, InputStream in) throws IOException {
        File d = dir(c);
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("cannot write: " + d);
        File part = new File(d, "Lossless.part");
        byte[] buf = new byte[1 << 16];
        long total = 0;
        boolean mz = false;
        try (FileOutputStream out = new FileOutputStream(part)) {
            for (int n; (n = in.read(buf)) > 0; ) {
                if (total == 0) mz = n >= 2 && buf[0] == 'M' && buf[1] == 'Z';
                total += n;
                if (total > (256L << 20)) break;
                out.write(buf, 0, n);
            }
        }
        if (!mz || total > (256L << 20)) {
            part.delete();
            return false;
        }
        new File(d, "shaders.cache").delete();
        statusFile(c).delete();
        if (!part.renameTo(dll(c))) throw new IOException("cannot replace Lossless.dll");
        return true;
    }

    /** Must run before the game starts rendering; the graphics backend reads these once. */
    static void export(Context c, float displayHz) {
        SharedPreferences p = Ui.prefs(c);
        int mult = dll(c).isFile() ? p.getInt(PREF_MULT, 0) : 0;
        statusFile(c).delete();
        try {
            Os.setenv("HP_FG_MULT", Integer.toString(mult), true);
            Os.setenv("HP_FG_DLL", dll(c).getAbsolutePath(), true);
            Os.setenv("HP_FG_PERF", p.getBoolean(PREF_PERF, true) ? "1" : "0", true);
            Os.setenv("HP_FG_FLOW", Integer.toString(p.getInt(PREF_FLOW, 50)), true);
            Os.setenv("HP_FG_HZ", Float.toString(displayHz), true);
            Os.setenv("HP_FG_STATUS", statusFile(c).getAbsolutePath(), true);
        } catch (Exception e) {
            android.util.Log.w("re2recomp", "frame generation settings not passed on", e);
        }
    }
}
