package ch.plum.re2recomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Copies files a desktop mod manager changed (natives/... and re_chunk_000.pak*) over the game,
 * keeping the originals in &lt;gameDir&gt;/.mods/original/ so they can be restored.
 * Pure Java so it can be tested on a desktop JVM.
 */
final class FluffyImport {
    interface Source {
        String path();
        long size();
        InputStream open() throws IOException;
    }

    private static final Pattern PAK = Pattern.compile("(?i)re_chunk_000\\.pak(\\.patch_\\d{3}\\.pak)?");

    private final File game, backup, list;

    FluffyImport(File gameDir) throws IOException {
        game = gameDir;
        backup = new File(gameDir, ".mods/original");
        list = new File(gameDir, ".mods/fluffy.tsv");
        if (!backup.isDirectory() && !backup.mkdirs()) throw new IOException("cannot write: " + backup);
    }

    /** Game-relative target for a picked file, or null if it is not a mod file. */
    static String target(String path) {
        String[] parts = path.replace('\\', '/').split("/");
        for (String p : parts) if (p.equals("..") || p.startsWith(".")) return null;
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].equalsIgnoreCase("natives"))
                return String.join("/", Arrays.copyOfRange(parts, i, parts.length));
        }
        String name = parts[parts.length - 1];
        return PAK.matcher(name).matches() ? name.toLowerCase(Locale.ROOT) : null;
    }

    /** Reuses the spelling of files and folders that already exist. */
    private String existingCase(String rel) {
        File dir = game;
        StringBuilder out = new StringBuilder();
        for (String part : rel.split("/")) {
            String use = part;
            String[] names = dir.list();
            if (names != null && !Arrays.asList(names).contains(part)) {
                for (String n : names) if (n.equalsIgnoreCase(part)) { use = n; break; }
            }
            if (out.length() > 0) out.append('/');
            out.append(use);
            dir = new File(dir, use);
        }
        return out.toString();
    }

    /** Path to 'R' (replaced an original) or 'N' (new file). */
    private Map<String, String> entries() throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        if (list.isFile()) {
            for (String line : Files.readAllLines(list.toPath(), StandardCharsets.UTF_8)) {
                if (line.length() > 2) m.put(line.substring(2), line.substring(0, 1));
            }
        }
        return m;
    }

    int installedCount() throws IOException { return entries().size(); }

    int install(List<Source> sources) throws IOException {
        List<Source> use = new ArrayList<>();
        long bytes = 0;
        for (Source s : sources) {
            if (target(s.path()) == null) continue;
            use.add(s);
            bytes += Math.max(0, s.size());
        }
        if (bytes > game.getUsableSpace())
            throw new IOException(String.format(Locale.ROOT, "not enough space: %.1f GB needed", bytes / 1e9));
        Map<String, String> known = entries();
        byte[] buf = new byte[1 << 20];
        for (Source s : use) {
            String rel = existingCase(target(s.path()));
            File dest = new File(game, rel);
            File parent = dest.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot write: " + parent);
            File part = new File(parent, dest.getName() + ".part");
            try {
                try (InputStream in = s.open(); OutputStream out = new FileOutputStream(part)) {
                    for (int n; (n = in.read(buf)) > 0;) out.write(buf, 0, n);
                }
                checkPak(rel, part);
                if (!known.containsKey(rel)) {
                    String kind = dest.exists() ? "R" : "N";
                    Files.write(list.toPath(), (kind + "\t" + rel + "\n").getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    known.put(rel, kind);
                }
                File keep = new File(backup, rel);
                if ("R".equals(known.get(rel)) && !keep.exists() && dest.exists()) {
                    keep.getParentFile().mkdirs();
                    if (!dest.renameTo(keep)) throw new IOException("cannot back up: " + rel);
                }
                if (dest.exists() && !dest.delete()) throw new IOException("cannot replace: " + rel);
                if (!part.renameTo(dest)) throw new IOException("cannot write: " + rel);
            } finally {
                part.delete();
            }
        }
        return use.size();
    }

    private static void checkPak(String rel, File f) throws IOException {
        if (rel.contains("/") || f.length() == 0) return; /* Fluffy also writes empty patch files */
        byte[] head = new byte[4];
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            in.readFully(head);
        }
        if (!"KPKA".equals(new String(head, StandardCharsets.US_ASCII)))
            throw new IOException("not a RE Engine PAK: " + rel);
    }

    void restore() throws IOException {
        for (Map.Entry<String, String> e : entries().entrySet()) {
            File dest = new File(game, e.getKey()), keep = new File(backup, e.getKey());
            if ("N".equals(e.getValue())) {
                if (dest.exists() && !dest.delete()) throw new IOException("cannot delete: " + e.getKey());
            } else if (keep.exists()) {
                if (dest.exists() && !dest.delete()) throw new IOException("cannot replace: " + e.getKey());
                if (!keep.renameTo(dest)) throw new IOException("cannot restore: " + e.getKey());
            }
        }
        if (list.exists() && !list.delete()) throw new IOException("cannot delete: " + list.getName());
    }
}
