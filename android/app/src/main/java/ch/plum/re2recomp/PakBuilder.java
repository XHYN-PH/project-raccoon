package ch.plum.re2recomp;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Packs loose mod files ({@code natives/...}) into an uncompressed RE Engine PAK (version 4.0), so the
 * game loads them as one more patch and none of its own files have to be edited.
 */
final class PakBuilder implements Closeable {
    private static final int HEADER = 16, ENTRY = 48;

    private final File data;
    private final OutputStream out;
    /* path hash -> {offset in data, size}; unsigned order, last file with the same path wins */
    private final TreeMap<Long, long[]> entries = new TreeMap<>(Long::compareUnsigned);
    private long size;

    PakBuilder(File scratch) throws IOException {
        data = scratch;
        out = new BufferedOutputStream(new FileOutputStream(scratch), 1 << 20);
    }

    boolean isEmpty() { return entries.isEmpty(); }

    void add(String path, InputStream in) throws IOException {
        byte[] buf = new byte[1 << 16];
        long start = size;
        for (int n; (n = in.read(buf)) > 0;) {
            out.write(buf, 0, n);
            size += n;
        }
        entries.put(hash(path), new long[] { start, size - start });
    }

    /** Writes header, entry table and file data to {@code pak}; returns its length. */
    long write(File pak) throws IOException {
        out.close();
        long base = HEADER + (long) entries.size() * ENTRY;
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(pak), 1 << 20);
             InputStream in = new FileInputStream(data)) {
            ByteBuffer b = ByteBuffer.allocate(ENTRY).order(ByteOrder.LITTLE_ENDIAN);
            b.put("KPKA".getBytes(StandardCharsets.US_ASCII)).putInt(4).putInt(entries.size()).putInt(0);
            os.write(b.array(), 0, HEADER);
            for (Map.Entry<Long, long[]> e : entries.entrySet()) {
                b.clear();
                long offset = base + e.getValue()[0], length = e.getValue()[1];
                b.putLong(e.getKey()).putLong(offset).putLong(length).putLong(length).putLong(0).putLong(0);
                os.write(b.array());
            }
            byte[] buf = new byte[1 << 20];
            for (int n; (n = in.read(buf)) > 0;) os.write(buf, 0, n);
        }
        return pak.length();
    }

    @Override public void close() throws IOException {
        out.close();
        data.delete();
    }

    static long hash(String path) {
        long lower = murmur3(path.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_16LE)) & 0xFFFFFFFFL;
        long upper = murmur3(path.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_16LE)) & 0xFFFFFFFFL;
        return upper << 32 | lower;
    }

    /** MurmurHash3 x86 32-bit with the seed RE Engine uses for path names. */
    static int murmur3(byte[] d) {
        int h = 0xFFFFFFFF, i = 0;
        for (; i + 4 <= d.length; i += 4) {
            int k = (d[i] & 255) | (d[i + 1] & 255) << 8 | (d[i + 2] & 255) << 16 | d[i + 3] << 24;
            h ^= Integer.rotateLeft(k * 0xcc9e2d51, 15) * 0x1b873593;
            h = Integer.rotateLeft(h, 13) * 5 + 0xe6546b64;
        }
        int k = 0;
        for (int j = d.length - 1; j >= i; j--) k = k << 8 | (d[j] & 255);
        if (i < d.length) h ^= Integer.rotateLeft(k * 0xcc9e2d51, 15) * 0x1b873593;
        h ^= d.length;
        h ^= h >>> 16;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        return h ^ h >>> 16;
    }
}
