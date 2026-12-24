package ch.plum.re2recomp;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Hides entries of an RE Engine PAK (version 4) the way Fluffy Mod Manager does, so the game reads the
 * loose {@code natives/...} file instead. Only the 8-byte path hash changes and it can be put back.
 */
final class PakTool {
    private static final int HEADER = 16, ENTRY = 48;

    interface Hit { void found(long offset, long hash) throws IOException; }

    /** Hashes a path the way the PAK entry table stores it. */
    static long hash(String path) {
        long lower = murmur3(path.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_16LE)) & 0xFFFFFFFFL;
        long upper = murmur3(path.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_16LE)) & 0xFFFFFFFFL;
        return upper << 32 | lower;
    }

    /** What a hidden entry's hash is replaced with. */
    static long hidden(long hash) { return ~hash; }

    /** Reports every entry of {@code pak} whose hash is wanted. */
    static void find(File pak, Set<Long> wanted, Hit hit) throws IOException {
        if (pak.length() < HEADER) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(pak), 1 << 20))) {
            byte[] head = new byte[HEADER];
            in.readFully(head);
            ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
            if (h.getInt(0) != 0x414B504B) throw new IOException("not a PAK: " + pak.getName());
            int count = h.getInt(8);
            if (head[4] != 4 || h.getShort(6) != 0 || count < 0 || HEADER + (long) count * ENTRY > pak.length())
                throw new IOException("unsupported PAK format: " + pak.getName());
            byte[] entry = new byte[ENTRY];
            ByteBuffer e = ByteBuffer.wrap(entry).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < count; i++) {
                in.readFully(entry);
                long hash = e.getLong(0);
                if (wanted.contains(hash)) hit.found(HEADER + (long) i * ENTRY, hash);
            }
        }
    }

    static long read(File pak, long offset) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(pak, "r")) {
            f.seek(offset);
            return Long.reverseBytes(f.readLong());
        }
    }

    static void write(File pak, long offset, long hash) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(pak, "rw")) {
            f.seek(offset);
            f.writeLong(Long.reverseBytes(hash));
        }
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
