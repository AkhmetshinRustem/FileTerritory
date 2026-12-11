package org.fileterritory.android;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.BlockCipher;
import org.bouncycastle.crypto.engines.CamelliaEngine;
import org.bouncycastle.crypto.engines.GOST3412_2015Engine;
import org.bouncycastle.crypto.engines.SerpentEngine;
import org.bouncycastle.crypto.engines.TwofishEngine;
import org.bouncycastle.crypto.params.KeyParameter;

/** XTS cascade descriptions list the individual ciphers in encryption and key order. */
enum ContainerCipher {
    AES("AES", "A"),
    SERPENT("Serpent", "S"),
    TWOFISH("Twofish", "T"),
    AES_TWOFISH("AES–Twofish", "TA"),
    AES_TWOFISH_SERPENT("AES–Twofish–Serpent", "STA"),
    SERPENT_AES("Serpent–AES", "AS"),
    SERPENT_TWOFISH_AES("Serpent–Twofish–AES", "ATS"),
    TWOFISH_SERPENT("Twofish–Serpent", "ST"),
    CAMELLIA("Camellia", "C"),
    KUZNYECHIK("Kuznyechik", "K"),
    CAMELLIA_KUZNYECHIK("Camellia–Kuznyechik", "KC"),
    CAMELLIA_SERPENT("Camellia–Serpent", "SC"),
    KUZNYECHIK_AES("Kuznyechik–AES", "AK"),
    KUZNYECHIK_SERPENT_CAMELLIA("Kuznyechik–Serpent–Camellia", "CSK"),
    KUZNYECHIK_TWOFISH("Kuznyechik–Twofish", "TK");

    final String label;
    final String stages;

    ContainerCipher(String label, String stages) {
        this.label = label;
        this.stages = stages;
    }

    boolean supportsTrueCrypt() { return stages.indexOf('C') < 0 && stages.indexOf('K') < 0; }
    int keyBytes() { return stages.length() * 64; }

    Decryptor decryptor(byte[] keys, int offset) throws GeneralSecurityException {
        return new Decryptor(stages, keys, offset, false);
    }

    Decryptor encryptor(byte[] keys) throws GeneralSecurityException {
        return new Decryptor(stages, keys, 0, true);
    }

    static final class Decryptor {
        private final Block[] data, tweak;
        private final byte[] mask = new byte[512];
        private final byte[] whitened = new byte[512];
        private final byte[] tweakBlock = new byte[16];
        private final boolean encrypt;

        Decryptor(String stages, byte[] keys, int offset, boolean encrypt) throws GeneralSecurityException {
            this.encrypt = encrypt;
            data = new Block[stages.length()];
            tweak = new Block[stages.length()];
            for (int stage = 0; stage < data.length; stage++) {
                char cipher = stages.charAt(stage);
                data[stage] = init(cipher, encrypt, keys, offset + stage * 32);
                tweak[stage] = init(cipher, true, keys, offset + (data.length + stage) * 32);
            }
        }

        void decrypt(byte[] bytes, int offset, long unit) throws GeneralSecurityException {
            transform(bytes, offset, unit);
        }

        void encryptSector(byte[] bytes, long unit) throws GeneralSecurityException {
            transform(bytes, 0, unit);
        }

        private void transform(byte[] bytes, int offset, long unit) throws GeneralSecurityException {
            int length = bytes.length - offset;
            try {
                for (int step = 0; step < data.length; step++) {
                    int stage = encrypt ? step : data.length - 1 - step;
                    Arrays.fill(tweakBlock, (byte) 0);
                    ByteBuffer.wrap(tweakBlock).order(ByteOrder.LITTLE_ENDIAN).putLong(unit);
                    tweak[stage].process(tweakBlock, 16, mask, 0);
                    for (int pos = 16; pos < length; pos += 16) {
                        int carry = 0;
                        for (int i = 0; i < 16; i++) {
                            int value = Byte.toUnsignedInt(mask[pos - 16 + i]);
                            mask[pos + i] = (byte) ((value << 1) | carry);
                            carry = value >>> 7;
                        }
                        if (carry != 0) mask[pos] ^= (byte) 0x87;
                    }
                    for (int i = 0; i < length; i++) whitened[i] = (byte) (bytes[offset + i] ^ mask[i]);
                    data[stage].process(whitened, length, bytes, offset);
                    for (int i = 0; i < length; i++) bytes[offset + i] ^= mask[i];
                }
            } finally {
                Arrays.fill(mask, (byte) 0);
                Arrays.fill(whitened, (byte) 0);
                Arrays.fill(tweakBlock, (byte) 0);
            }
        }
    }

    private interface Block {
        void process(byte[] input, int length, byte[] output, int offset) throws GeneralSecurityException;
    }

    private static Block init(char kind, boolean encrypt, byte[] keys, int offset)
            throws GeneralSecurityException {
        if (kind == 'A') {
            Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(keys, offset, 32, "AES"));
            return (in, len, out, pos) -> cipher.doFinal(in, 0, len, out, pos);
        }
        BlockCipher cipher = switch (kind) {
            case 'C' -> new CamelliaEngine();
            case 'K' -> new GOST3412_2015Engine();
            case 'S' -> new SerpentEngine();
            case 'T' -> new TwofishEngine();
            default -> throw new GeneralSecurityException("Unsupported cipher");
        };
        cipher.init(encrypt, new KeyParameter(keys, offset, 32));
        return (in, len, out, pos) -> {
            for (int i = 0; i < len; i += 16) cipher.processBlock(in, i, out, pos + i);
        };
    }
}

