package org.fileterritory.android;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.bouncycastle.crypto.Digest;
import org.bouncycastle.crypto.PBEParametersGenerator;
import org.bouncycastle.crypto.digests.Blake2sDigest;
import org.bouncycastle.crypto.digests.GOST3411_2012_512Digest;
import org.bouncycastle.crypto.digests.RIPEMD160Digest;
import org.bouncycastle.crypto.digests.WhirlpoolDigest;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.bouncycastle.crypto.params.KeyParameter;

enum ContainerKdf {
    VERA_SHA512("VeraCrypt · SHA-512", false, 500000, "PBKDF2WithHmacSHA512"),
    VERA_SHA256("VeraCrypt · SHA-256", false, 500000, "PBKDF2WithHmacSHA256"),
    TRUE_SHA512("TrueCrypt · SHA-512", true, 1000, "PBKDF2WithHmacSHA512"),
    TRUE_RIPEMD("TrueCrypt · RIPEMD-160", true, 2000, null),
    TRUE_WHIRLPOOL("TrueCrypt · Whirlpool", true, 1000, null),
    VERA_WHIRLPOOL("VeraCrypt · Whirlpool", false, 500000, null),
    VERA_RIPEMD("VeraCrypt · RIPEMD-160", false, 655331, null),
    VERA_STREEBOG("VeraCrypt · Streebog", false, 500000, null),
    VERA_BLAKE2S("VeraCrypt · BLAKE2s-256", false, 500000, null),
    VERA_ARGON2ID("VeraCrypt · Argon2id", false, 6, null);

    static final int MAX_PIM = 10_000;
    final String label;
    final boolean trueCrypt;
    private final int defaults;
    private final String jca;

    ContainerKdf(String label, boolean trueCrypt, int defaults, String jca) {
        this.label = label;
        this.trueCrypt = trueCrypt;
        this.defaults = defaults;
        this.jca = jca;
    }

    int iterations(int pim) {
        if (pim < 0 || pim > MAX_PIM || (trueCrypt && pim != 0)) {
            throw new IllegalArgumentException("Unsupported PIM");
        }
        if (this == VERA_ARGON2ID) {
            int actual = pim == 0 ? 12 : pim;
            if (actual > 64) throw new IllegalArgumentException("Argon2id PIM exceeds supported range");
            return actual <= 31 ? 3 + (actual - 1) / 3 : 13 + actual - 31;
        }
        return pim == 0 ? defaults : 15000 + pim * 1000;
    }

    byte[] derive(char[] password, byte[] salt, int pim, int keyBytes) throws GeneralSecurityException {
        int iterations = iterations(pim);
        if (jca != null) {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBytes * 8);
            try {
                return SecretKeyFactory.getInstance(jca).generateSecret(spec).getEncoded();
            } finally {
                spec.clearPassword();
            }
        }
        byte[] encoded = PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password);
        try {
            return deriveBytes(encoded, salt, pim, keyBytes);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    byte[] deriveBytes(byte[] password, byte[] salt, int pim, int keyBytes) throws GeneralSecurityException {
        if (this == VERA_ARGON2ID) return deriveArgon2(password, salt, pim);
        Digest digest = switch (this) {
            case TRUE_RIPEMD, VERA_RIPEMD -> new RIPEMD160Digest();
            case TRUE_WHIRLPOOL, VERA_WHIRLPOOL -> new WhirlpoolDigest();
            case VERA_STREEBOG -> new GOST3411_2012_512Digest();
            case VERA_BLAKE2S -> new Blake2sDigest(256);
            case VERA_SHA256 -> new SHA256Digest();
            case VERA_SHA512, TRUE_SHA512 -> new SHA512Digest();
            case VERA_ARGON2ID -> throw new IllegalStateException();
        };
        PKCS5S2ParametersGenerator generator = new PKCS5S2ParametersGenerator(digest);
        generator.init(password, salt, iterations(pim));
        return ((KeyParameter) generator.generateDerivedParameters(keyBytes * 8)).getKey();
    }

    static final class MemoryLimit extends GeneralSecurityException {
        MemoryLimit() { super("Not enough heap for the requested Argon2id parameters"); }
    }

    private byte[] deriveArgon2(byte[] password, byte[] salt, int pim) throws GeneralSecurityException {
        int iterations = iterations(pim);
        int actual = pim == 0 ? 12 : pim;
        int memoryMiB = Math.min(1024, 64 + (actual - 1) * 32);
        long bytes = (long) memoryMiB << 20;
        // Bouncy Castle stores each 1 KiB block in a Java object and array.
        long estimated = bytes + bytes / 8 + (32L << 20);
        Runtime runtime = Runtime.getRuntime();
        long available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
        if (estimated > available) throw new MemoryLimit();
        byte[] output = new byte[192];
        boolean complete = false;
        Argon2Parameters parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withParallelism(1).withMemoryAsKB(memoryMiB * 1024)
                .withIterations(iterations).withSalt(salt).build();
        try {
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(parameters);
            generator.generateBytes(password, output);
            complete = true;
            return output;
        } catch (OutOfMemoryError shortage) {
            throw new MemoryLimit();
        } finally {
            parameters.clear();
            if (!complete) Arrays.fill(output, (byte) 0);
        }
    }
}

