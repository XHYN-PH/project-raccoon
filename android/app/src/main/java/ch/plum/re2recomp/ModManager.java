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
 * Manages mods. Loose natives mods are installed by {@link LooseDeploy}. For .pak mods: Enabled mods are renamed to re_chunk_000.pak.patch_NNN.pak, numbered right
 * after the game's own patches; disabled mods are parked in &lt;gameDir&gt;/.mods/.
 * Pure Java (no Android APIs) so it can be tested on a desktop JVM.
 */
final class ModManager {
    static final class Mod {
        final String id, name;
        final long size;
        boolean enabled;
        int slot; /* 0 = parked in the store */
        boolean loose; /* natives folder under .mods/<id>/ instead of a .pak */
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

    private File folder(Mod m) { return new File(store, m.id); }

    private LooseDeploy loose() { return new LooseDeploy(game, store); }

    private File slotFile(int n) {
        return new File(game, String.format(Locale.ROOT, "re_chunk_000.pak.patch_%03d.pak", n));
    }

    private void load() throws IOException {
        if (!manifest.isFile()) return;
        for (String line : Files.readAllLines(manifest.toPath(), StandardCharsets.UTF_8)) {
            String[] f = line.split("\t");
            if (f.length != 5 && f.length != 6) continue;
            try {
                Mod m = new Mod(f[0], f[1], Long.parseLong(f[2]), "1".equals(f[3]), Integer.parseInt(f[4]));
                if (f.length == 6) {
                    m.loose = true;
                    if (folder(m).isDirectory()) mods.add(m);
                    continue;
                }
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
              .append(m.enabled ? '1' : '0').append('\t').append(m.slot).append(m.loose ? "\tL\n" : "\n");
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
        loose().undo(); /* before any PAK is renamed: the journal refers to them by name */
        for (Mod m : mods) {
            if (m.slot == 0) continue;
            move(slotFile(m.slot), parked(m));
            m.slot = 0;
            save();
        }
        int next = gamePatchTop() + 1;
        for (Mod m : mods) {
            if (!m.enabled || m.loose) continue;
            if (next > 999) throw new IOException("too many patch files");
            m.slot = next++;
            save(); /* record the intent first so load() can recover */
            move(parked(m), slotFile(m.slot));
        }
        save();
        List<File> roots = new ArrayList<>();
        for (Mod m : mods) if (m.loose && m.enabled) roots.add(folder(m));
        try {
            loose().install(roots);
        } catch (IOException e) {
            /* All or nothing: put the originals back and show the mods as off. */
            loose().undo();
            for (Mod m : mods) if (m.loose) m.enabled = false;
            save();
            throw e;
        }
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
            if (m.loose) delete(folder(m));
            else if (parked(m).exists() && !parked(m).delete()) throw new IOException("cannot delete: " + m.name);
            it.remove();
        }
        save();
    }

    /**
     * Adds a .pak, or a .zip holding .pak files and/or loose {@code natives/...} folders (the Fluffy
     * layout). Each folder that contains {@code natives} becomes one mod. Returns how many were added.
     */
    int add(InputStream in, String fileName) throws IOException {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pak")) {
            addPak(in, fileName);
            return 1;
        }
        if (!lower.endsWith(".zip")) return 0;
        Map<String, File> folders = new LinkedHashMap<>(); /* path inside the zip -> staging folder */
        Map<String, Long> sizes = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        int added = 0;
        try {
            ZipInputStream zip = new ZipInputStream(in);
            byte[] buf = new byte[1 << 16];
            for (ZipEntry e; (e = zip.getNextEntry()) != null;) {
                if (e.isDirectory()) continue;
                String path = e.getName().replace('\\', '/');
                String n = path.substring(path.lastIndexOf('/') + 1);
                String key = "/" + path.toLowerCase(Locale.ROOT);
                int at = key.indexOf("/natives/"); /* also the index of "natives" within path */
                if (at >= 0) {
                    String root = path.substring(0, at), rest = path.substring(at + "natives/".length());
                    if (("/" + rest + "/").contains("/../")) throw new IOException("unsafe path: " + path);
                    File dir = folders.get(root);
                    if (dir == null) {
                        dir = new File(store, UUID.randomUUID() + ".part");
                        folders.put(root, dir);
                        sizes.put(root, 0L);
                    }
                    File out = new File(dir, "natives/" + rest);
                    if (!out.getParentFile().isDirectory() && !out.getParentFile().mkdirs())
                        throw new IOException("cannot write: " + rest);
                    long size = sizes.get(root);
                    try (OutputStream os = new FileOutputStream(out)) {
                        for (int r; (r = zip.read(buf)) > 0; size += r) os.write(buf, 0, r);
                    }
                    sizes.put(root, size);
                } else if (n.equalsIgnoreCase("modinfo.ini")) {
                    String name = modName(zip);
                    if (name != null) names.put(path.substring(0, path.length() - n.length()), name);
                } else if (n.toLowerCase(Locale.ROOT).endsWith(".pak")) {
                    addPak(zip, n);
                    added++;
                }
            }
            /* Several folders are usually alternatives of one mod: add them off and let the user pick. */
            boolean on = folders.size() == 1;
            String zipName = fileName.substring(0, fileName.length() - 4);
            for (Map.Entry<String, File> r : folders.entrySet()) {
                String root = r.getKey(), name = names.get(root);
                if (name == null) {
                    String dir = root.isEmpty() ? "" : root.substring(root.lastIndexOf('/', root.length() - 2) + 1,
                            root.length() - 1);
                    name = dir.isEmpty() ? zipName : dir;
                }
                Mod m = new Mod(UUID.randomUUID().toString(), clean(name), sizes.get(root), on, 0);
                m.loose = true;
                move(r.getValue(), folder(m));
                mods.add(m);
                added++;
            }
            if (!folders.isEmpty()) {
                save();
                apply();
            }
        } finally {
            for (File dir : folders.values()) if (dir.exists()) delete(dir);
        }
        return added;
    }

    private static void delete(File f) throws IOException {
        File[] list = f.listFiles();
        if (list != null) for (File c : list) delete(c);
        if (!f.delete() && f.exists()) throw new IOException("cannot delete: " + f.getName());
    }

    private static String clean(String name) { return name.replaceAll("[\\t\\r\\n]", " ").trim(); }

    /** The name= line of a Fluffy modinfo.ini, or null. */
    private static String modName(InputStream in) throws IOException {
        /* Not closed: that would close the surrounding zip stream. */
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String found = null;
        for (String line; (line = r.readLine()) != null;) {
            line = line.replace("\uFEFF", "").trim();
            if (found == null && line.regionMatches(true, 0, "name=", 0, 5) && line.length() > 5)
                found = line.substring(5).trim();
        }
        return found;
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
            Mod m = new Mod(id, clean(name), size, true, 0);
            mods.add(m);
            ok = true;
            apply();
        } finally {
            if (!ok) part.delete();
        }
    }
}
