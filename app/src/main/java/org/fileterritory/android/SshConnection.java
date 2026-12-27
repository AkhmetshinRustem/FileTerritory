package org.fileterritory.android;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;
import com.jcraft.jsch.UIKeyboardInteractive;
import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

final class SshConnection {
    private static final String KEX = "curve25519-sha256,ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group14-sha256";

    static String discoverFingerprint(String host, int port, String user) throws IOException {
        var capture = new PinnedKey(null);
        Session session = null;
        try {
            JSch jsch = new JSch();
            jsch.setHostKeyRepository(capture);
            session = jsch.getSession(user, host, port);
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", "");
            session.setConfig("kex", KEX);
            session.connect(RemoteStorage.TIMEOUT_MILLIS);
        } catch (JSchException | RuntimeException failure) {
            if (capture.observed == null) throw new IOException("Cannot obtain SSH fingerprint", failure);
        } finally {
            if (session != null) session.disconnect();
        }
        if (capture.observed == null) throw new IOException("SSH fingerprint unavailable");
        return "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(capture.observed);
    }

    static Session connect(String host, int port, String user, char[] password, byte[] fingerprint,
            byte[] privateKey) throws IOException {
        Session session = null;
        var pin = new PinnedKey(fingerprint);
        var utf8 = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] encoded = new byte[utf8.remaining()];
        JSch jsch = new JSch();
        try {
            utf8.get(encoded);
            jsch.setHostKeyRepository(pin);
            if (privateKey != null) jsch.addIdentity("session-key", privateKey, null, encoded);
            session = jsch.getSession(user, host, port);
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", privateKey == null ? "password,keyboard-interactive" : "publickey");
            session.setConfig("compression.s2c", "none");
            session.setConfig("compression.c2s", "none");
            session.setConfig("kex", KEX);
            if (privateKey == null) {
                session.setPassword(encoded);
                session.setUserInfo(new PasswordPrompt(password));
            }
            session.connect(RemoteStorage.TIMEOUT_MILLIS);
            session.setServerAliveInterval(RemoteStorage.TIMEOUT_MILLIS);
            session.setServerAliveCountMax(3);
            return session;
        } catch (JSchException | RuntimeException failure) {
            if (session != null) session.disconnect();
            if (pin.rejected) throw new SftpStorage.KeyMismatch();
            throw new IOException("SSH connection failed", failure);
        } finally {
            if (session != null) session.setUserInfo(null);
            try { jsch.removeAllIdentity(); } catch (JSchException ignored) {}
            Arrays.fill(encoded, (byte) 0);
            utf8.clear();
            while (utf8.hasRemaining()) utf8.put((byte) 0);
        }
    }

    private record PasswordPrompt(char[] password) implements UserInfo, UIKeyboardInteractive {
        @Override public String[] promptKeyboardInteractive(String destination, String name, String instruction,
                String[] prompts, boolean[] echo) {
            return prompts.length == 1 && echo.length == 1 && !echo[0] ? new String[]{new String(password)} : null;
        }
        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return null; }
        @Override public boolean promptPassword(String message) { return false; }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return false; }
        @Override public void showMessage(String message) {}
    }

    private static final class PinnedKey implements HostKeyRepository {
        private final byte[] digest;
        private byte[] observed;
        private boolean rejected;
        PinnedKey(byte[] digest) { this.digest = digest == null ? null : digest.clone(); }

        @Override public int check(String host, byte[] key) {
            try {
                observed = MessageDigest.getInstance("SHA-256").digest(key);
                if (digest == null) return NOT_INCLUDED;
                rejected = !MessageDigest.isEqual(digest, observed);
                return rejected ? CHANGED : OK;
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }

        @Override public void add(HostKey key, UserInfo info) {}
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
        @Override public String getKnownHostsRepositoryID() { return "pinned-sha256"; }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return getHostKey(); }
    }

    private SshConnection() {}
}
