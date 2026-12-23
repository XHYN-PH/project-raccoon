package ch.plum.re2recomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages .pak mods. Enabled mods are renamed to re_chunk_000.pak.patch_NNN.pak, numbered right
 * after the game's own patches; disabled mods are parked in &lt;gameDir&gt;/.mods/.
 * Pure Java (no Android APIs) so it can be tested on a desktop JVM.
 */
final class ModManager {
    static final class Mod {
        final String id, name;
        final long size;
        boolean enabled;
        int slot; /* 0 = parked in the store */
        Mod(String id, String name, long size, boolean enabled, int slot) {
            this.id = id; this.name = name; this.size = size; this.enabled = enabled; this.slot = slot;
        }
    }

    private static final Pattern PATCH = Pattern.compile("(?i)re_chunk_000\\.pak\\.patch_(\\d{3})\\.pak");

    private final File game, store, manifest;
    private final List<Mod> mods = new ArrayList<>();

    ModManager(File gameDir) throws IOException {
        game = gameDir;
        store = new File(gameDir, ".mods");
        manifest = new File(store, "mods.tsv");
        if (!store.isDirectory() && !store.mkdirs()) throw new IOException("cannot write: " + store);
        load();
    }

    List<Mod> list() { return Collections.unmodifiableList(mods); }

    private File parked(Mod m) { return new File(store, m.id + ".pak"); }

    private File slotFile(int n) {
        return new File(game, String.format(Locale.ROOT, "re_chunk_000.pak.patch_%03d.pak", n));
    }

    private void load() throws IOException {
        if (!manifest.isFile()) return;
        for (String line : Files.readAllLines(manifest.toPath(), StandardCharsets.UTF_8)) {
            String[] f = line.split("\t");
            if (f.length != 5) continue;
            try {
                Mod m = new Mod(f[0], f[1], Long.parseLong(f[2]), "1".equals(f[3]), Integer.parseInt(f[4]));
                /* Interrupted rename, or the slot was overwritten by a game re-import. */
                if (parked(m).isFile()) m.slot = 0;
                else if (m.slot == 0 || slotFile(m.slot).length() != m.size) continue;
                mods.add(m);
            } catch (NumberFormatException ignored) { }
        }
    }

    private void save() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Mod m : mods) {
            sb.append(m.id).append('\t').append(m.name).append('\t').append(m.size).append('\t')
              .append(m.enabled ? '1' : '0').append('\t').append(m.slot).append('\n');
        }
        File tmp = new File(store, "mods.tmp");
        Files.write(tmp.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), manifest.toPath(), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    private static void move(File from, File to) throws IOException {
        if (to.exists()) throw new IOException("file already exists: " + to.getName());
        if (!from.renameTo(to)) throw new IOException("cannot move: " + from.getName());
    }

    /** Highest patch number that belongs to the game (or was copied in by hand). */
    private int gamePatchTop() {
        Set<Integer> ours = new HashSet<>();
        for (Mod m : mods) if (m.slot > 0) ours.add(m.slot);
        int top = 0;
        String[] names = game.list();
        if (names != null) {
            for (String n : names) {
                Matcher x = PATCH.matcher(n);
                if (!x.matches()) continue;
                int i = Integer.parseInt(x.group(1));
                if (!ours.contains(i)) top = Math.max(top, i);
            }
        }
        return top;
    }

    /** Renumbers enabled mods so the patch sequence has no gaps. Later in the list wins. */
    private void apply() throws IOException {
        for (Mod m : mods) {
            if (m.slot == 0) continue;
            move(slotFile(m.slot), parked(m));
            m.slot = 0;
            save();
        }
        int next = gamePatchTop() + 1;
        for (Mod m : mods) {
            if (!m.enabled) continue;
            if (next > 999) throw new IOException("too many patch files");
            m.slot = next++;
            save(); /* record the intent first so load() can recover */
            move(parked(m), slotFile(m.slot));
        }
        save();
    }

    void setEnabled(String id, boolean on) throws IOException {
        for (Mod m : mods) if (m.id.equals(id)) m.enabled = on;
        apply();
    }

    interface Task<T> { T run() throws IOException; }

    /** Runs a change to the game's own files with all managed mods parked, then re-applies them. */
    <T> T withModsParked(Task<T> task) throws IOException {
        List<Mod> on = new ArrayList<>();
        for (Mod m : mods) if (m.enabled) { on.add(m); m.enabled = false; }
        apply();
        try {
            return task.run();
        } finally {
            for (Mod m : on) m.enabled = true;
            apply();
        }
    }

    void remove(String id) throws IOException {
        setEnabled(id, false);
        for (Iterator<Mod> it = mods.iterator(); it.hasNext();) {
            Mod m = it.next();
            if (!m.id.equals(id)) continue;
            if (parked(m).exists() && !parked(m).delete()) throw new IOException("cannot delete: " + m.name);
            it.remove();
        }
        save();
    }

    /** Adds a .pak, or every .pak inside a .zip. Returns how many mods were added. */
    int add(InputStream in, String fileName) throws IOException {
        String lower = fileName.toLowerCase(Locale.ROOT);
        int added = 0;
        if (lower.endsWith(".zip")) {
            ZipInputStream zip = new ZipInputStream(in);
            for (ZipEntry e; (e = zip.getNextEntry()) != null;) {
                String n = e.getName().substring(e.getName().lastIndexOf('/') + 1);
                if (e.isDirectory() || !n.toLowerCase(Locale.ROOT).endsWith(".pak")) continue;
                addPak(zip, n);
                added++;
            }
        } else if (lower.endsWith(".pak")) {
            addPak(in, fileName);
            added = 1;
        }
        return added;
    }

    private void addPak(InputStream in, String name) throws IOException {
        String id = UUID.randomUUID().toString();
        File part = new File(store, id + ".part"), pak = new File(store, id + ".pak");
        boolean ok = false;
        try {
            byte[] buf = new byte[1 << 20];
            long size = 0;
            byte[] head = new byte[4];
            try (OutputStream os = new FileOutputStream(part)) {
                for (int n; (n = in.read(buf)) > 0;) {
                    for (int i = 0; i < n && size + i < 4; i++) head[(int) size + i] = buf[i];
                    os.write(buf, 0, n);
                    size += n;
                }
            }
            if (size < 4 || !"KPKA".equals(new String(head, StandardCharsets.US_ASCII)))
                throw new IOException("not a RE Engine PAK: " + name);
            move(part, pak);
            Mod m = new Mod(id, name.replaceAll("[\\t\\r\\n]", " "), size, true, 0);
            mods.add(m);
            ok = true;
            apply();
        } finally {
            if (!ok) part.delete();
        }
    }
}
