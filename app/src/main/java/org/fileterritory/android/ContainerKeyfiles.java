package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import org.bouncycastle.crypto.PBEParametersGenerator;

/** VeraCrypt and TrueCrypt keyfiles contribute bytes to an in-memory password pool. */
final class ContainerKeyfiles {
    static final int MAX_FILES = 32;
    private static final int BYTES_PER_FILE = 1024 * 1024;

    interface Source { InputStream open() throws IOException; }

    static byte[] mix(char[] password, boolean trueCrypt, List<Source> sources) throws IOException {
        if (sources.isEmpty() || sources.size() > MAX_FILES) throw new IOException("Invalid keyfile count");
        byte[] encoded = PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password);
        int limit = trueCrypt ? 64 : 128;
        byte[] pool;
        try {
            if (encoded.length > limit) throw new IOException("Password is too long");
            pool = Arrays.copyOf(encoded, encoded.length > 64 ? 128 : 64);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
        boolean complete = false;
        try {
            for (Source source : sources) {
                try (InputStream input = source.open()) {
                    if (input == null) throw new IOException("Cannot open keyfile");
                    add(pool, input);
                }
            }
            complete = true;
            return pool;
        } finally {
            if (!complete) Arrays.fill(pool, (byte) 0);
        }
    }

    private static void add(byte[] pool, InputStream input) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[8192];
        int position = 0;
        int total = 0;
        try {
            while (total < BYTES_PER_FILE) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                int count = input.read(buffer, 0, Math.min(buffer.length, BYTES_PER_FILE - total));
                if (count == -1) break;
                if (count == 0) throw new IOException("Invalid keyfile stream");
                for (int i = 0; i < count; i++) {
                    crc.update(buffer[i]);
                    int state = ~(int) crc.getValue();
                    for (int shift = 24; shift >= 0; shift -= 8) {
                        pool[position] += (byte) (state >>> shift);
                        position = (position + 1) % pool.length;
                    }
                }
                total += count;
            }
            if (total == 0) throw new IOException("Empty keyfile");
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private ContainerKeyfiles() {}
}
