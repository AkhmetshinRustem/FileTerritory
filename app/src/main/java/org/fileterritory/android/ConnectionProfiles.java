package org.fileterritory.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

final class ConnectionProfiles {
    private static final String ALIAS = "remote-profiles-v1";
    static final String FILE_NAME = "connections.v1";
    private static final int MAX_BYTES = 1024 * 1024;
    record Profile(String id, String kind, String name, String host, int port, String user,
                   String endpoint, String domain, int mode, String password, String identity) {}

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.getKey(ALIAS, null) instanceof SecretKey existing) return existing;
        if (!create) throw new IOException("Profile key unavailable");
        var generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), FILE_NAME));
    }

    private static ArrayList<Profile> read(Context context) throws Exception {
        var result = new ArrayList<Profile>();
        byte[] saved;
        try (var input = file(context).openRead()) { saved = input.readNBytes(MAX_BYTES + 1); }
        catch (java.io.FileNotFoundException missing) { return result; }
        if (saved.length < 29 || saved.length > MAX_BYTES || saved[0] != 1) throw new IOException("Invalid profile file");
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, saved, 1, 12));
        byte[] plain = cipher.doFinal(saved, 13, saved.length - 13);
        try {
            var array = new JSONArray(new String(plain, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                var row = array.getJSONObject(i);
                result.add(new Profile(row.getString("id"), row.getString("kind"), row.getString("name"),
                        row.getString("host"), row.getInt("port"), row.getString("user"), row.getString("endpoint"),
                        row.getString("domain"), row.getInt("mode"), row.getString("password"), row.optString("identity")));
            }
            return result;
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    static synchronized List<Profile> list(Context context, String kind) throws Exception {
        return read(context).stream().filter(profile -> kind == null || profile.kind().equals(kind)).toList();
    }

    static synchronized void update(Context context, String id, Profile profile) throws Exception {
        var all = read(context);
        all.removeIf(item -> item.id().equals(id));
        if (profile != null) all.add(profile);
        var array = new JSONArray();
        for (Profile entry : all) {
            array.put(new JSONObject().put("id", entry.id()).put("kind", entry.kind()).put("name", entry.name())
                    .put("host", entry.host()).put("port", entry.port()).put("user", entry.user())
                    .put("endpoint", entry.endpoint()).put("domain", entry.domain()).put("mode", entry.mode())
                    .put("password", entry.password()).put("identity", entry.identity()));
        }
        byte[] plain = array.toString().getBytes(StandardCharsets.UTF_8);
        try {
            if (plain.length > MAX_BYTES - 29) throw new IOException("Profile storage limit");
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            byte[] iv = cipher.getIV();
            if (iv.length != 12) throw new IOException("Unexpected profile nonce");
            byte[] encrypted = cipher.doFinal(plain);
            var target = file(context);
            var output = target.startWrite();
            try {
                output.write(1);
                output.write(iv);
                output.write(encrypted);
                target.finishWrite(output);
            } catch (IOException failure) {
                target.failWrite(output);
                throw failure;
            }
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    private ConnectionProfiles() {}
}
