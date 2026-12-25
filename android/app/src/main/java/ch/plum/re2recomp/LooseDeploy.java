package ch.plum.re2recomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Installs loose {@code natives/...} mods into the game folder and takes them out again. Every change
 * is journalled before it is made, so an interrupted install is still undone by {@link #undo()}.
 */
final class LooseDeploy {
    private final File game, journal, backup;

    LooseDeploy(File gameDir, File store) {
        game = gameDir;
        journal = new File(store, "loose.tsv");
        backup = new File(store, "loosebak");
    }

    /** Restores original files and entry hashes. */
    void undo() throws IOException {
        if (!journal.isFile()) return;
        List<String> lines = Files.readAllLines(journal.toPath(), StandardCharsets.UTF_8);
        for (int i = lines.size() - 1; i >= 0; i--) {
            String[] f = lines.get(i).split("\t");
            if (f.length == 2 && "F".equals(f[0])) {
                File target = new File(game, f[1]), saved = new File(backup, f[1]);
                if (saved.isFile()) {
                    Files.move(saved.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.deleteIfExists(target.toPath());
                    for (File d = target.getParentFile(); d != null && !d.equals(game) && d.delete();) d = d.getParentFile();
                }
            } else if (f.length == 4 && "H".equals(f[0])) {
                File pak = new File(game, f[1]);
                long offset = Long.parseLong(f[2]), original = Long.parseUnsignedLong(f[3], 16);
                /* Leave a PAK alone if the game was re-imported over it since. */
                if (pak.length() >= offset + 8 && PakTool.read(pak, offset) == PakTool.hidden(original))
                    PakTool.write(pak, offset, original);
            }
        }
        Files.delete(journal.toPath());
    }

    /** Copies each folder's files over the game, later folders winning, and hides the PAK originals. */
    void install(List<File> roots) throws IOException {
        Map<String, File> files = new LinkedHashMap<>(); /* lower-case path -> source */
        Map<String, String> paths = new HashMap<>();
        for (File root : roots) collect(new File(root, "natives"), "natives", files, paths);
        if (files.isEmpty()) return;

        Set<Long> wanted = new HashSet<>();
        for (String key : files.keySet()) wanted.add(PakTool.hash(paths.get(key)));
        List<File> paks = new ArrayList<>();
        paks(game, paks);
        try (Writer log = new OutputStreamWriter(new FileOutputStream(journal, true), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, File> e : files.entrySet()) {
                String path = paths.get(e.getKey());
                File target = new File(game, path), saved = new File(backup, path);
                if (!target.getParentFile().isDirectory() && !target.getParentFile().mkdirs())
                    throw new IOException("cannot write: " + path);
                if (target.isFile()) {
                    saved.getParentFile().mkdirs();
                    Files.move(target.toPath(), saved.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                log.write("F\t" + path + "\n");
                log.flush();
                Files.copy(e.getValue().toPath(), target.toPath());
            }
            for (File pak : paks) {
                List<long[]> hits = new ArrayList<>();
                PakTool.find(pak, wanted, (offset, hash) -> hits.add(new long[] { offset, hash }));
                String name = game.toPath().relativize(pak.toPath()).toString();
                for (long[] h : hits) {
                    log.write("H\t" + name + "\t" + h[0] + "\t" + Long.toHexString(h[1]) + "\n");
                    log.flush();
                    PakTool.write(pak, h[0], PakTool.hidden(h[1]));
                }
            }
        }
    }

    private static void collect(File dir, String path, Map<String, File> files, Map<String, String> paths) {
        File[] list = dir.listFiles();
        if (list == null) return;
        Arrays.sort(list);
        for (File f : list) {
            String p = path + "/" + f.getName(), key = p.toLowerCase(Locale.ROOT);
            if (f.isDirectory()) collect(f, p, files, paths);
            else {
                if (!paths.containsKey(key)) paths.put(key, p);
                files.put(key, f);
            }
        }
    }

    private static void paks(File dir, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) {
                if (!f.getName().equals(".mods") && !f.getName().equalsIgnoreCase("natives")) paks(f, out);
            } else if (f.getName().toLowerCase(Locale.ROOT).endsWith(".pak")) {
                out.add(f);
            }
        }
    }
}
