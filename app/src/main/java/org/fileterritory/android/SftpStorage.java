package org.fileterritory.android;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

final class SftpStorage implements RemoteStorage {
    static final class KeyMismatch extends IOException {}
    private final Session session;
    private final ChannelSftp channel;
    private final boolean ownsSession;
    private String home = "";

    String home() { return home; }

    private SftpStorage(Session session, ChannelSftp channel, boolean ownsSession) {
        this.session = session;
        this.channel = channel;
        this.ownsSession = ownsSession;
    }

    static byte[] fingerprint(String text) {
        if (!text.startsWith("SHA256:")) throw new IllegalArgumentException("Expected SSH SHA-256 fingerprint");
        byte[] digest = Base64.getDecoder().decode(text.substring("SHA256:".length()));
        if (digest.length != 32) throw new IllegalArgumentException("Invalid fingerprint length");
        return digest;
    }

    static SftpStorage connect(String host, int port, String user, char[] password, byte[] fingerprint) throws IOException {
        return connect(host, port, user, password, fingerprint, null);
    }

    static SftpStorage connect(String host, int port, String user, char[] password, byte[] fingerprint,
            byte[] privateKey) throws IOException {
        Session session = SshConnection.connect(host, port, user, password, fingerprint, privateKey);
        try { return open(session, true); }
        catch (IOException | RuntimeException failure) { session.disconnect(); throw failure; }
    }

    static SftpStorage attach(Session session) throws IOException { return open(session, false); }

    private static SftpStorage open(Session session, boolean ownsSession) throws IOException {
        ChannelSftp channel = null;
        try {
            channel = (ChannelSftp) session.openChannel("sftp");
            channel.connect(TIMEOUT_MILLIS);
            var storage = new SftpStorage(session, channel, ownsSession);
            String path = channel.pwd();
            if (path.startsWith("/") && path.length() > 1) {
                storage.home = path.substring(1);
                channel.cd("/");
            }
            return storage;
        } catch (JSchException | SftpException | RuntimeException failure) {
            if (channel != null) channel.disconnect();
            throw new IOException("Cannot open SFTP channel", failure);
        }
    }

    @Override public List<Entry> list(String relative) throws IOException {
        RemoteStorage.checkPath(relative);
        var items = new ArrayList<Entry>();
        int[] scanned = {0};
        try {
            String target = relative.isEmpty() ? "." : memberPath(relative);
            if (!relative.isEmpty() && !channel.lstat(target).isDir()) throw new IOException("SFTP folder changed type");
            channel.ls(target, entry -> {
                if (++scanned[0] > LIST_LIMIT || Thread.currentThread().isInterrupted()) return ChannelSftp.LsEntrySelector.BREAK;
                String name = entry.getFilename();
                var attrs = entry.getAttrs();
                if (RemoteStorage.validName(name) && !attrs.isLink() && (attrs.isDir() || attrs.isReg())) {
                    items.add(new Entry(name, attrs.isDir(), attrs.isDir() ? -1 : attrs.getSize(),
                            Integer.toUnsignedLong(attrs.getMTime()) * 1000));
                }
                return ChannelSftp.LsEntrySelector.CONTINUE;
            });
            if (scanned[0] > LIST_LIMIT || Thread.currentThread().isInterrupted()) throw new IOException("SFTP listing limit");
            return items;
        } catch (SftpException | RuntimeException failure) {
            throw new IOException("Cannot list the SFTP directory", failure);
        }
    }

    @Override public InputStream open(String relative) throws IOException {
        // JSch maintains request and response buffers on the channel, including during stream reads.
        // A preview or copy can keep reading after the caller has released the listing lock.
        SftpStorage transfer = attach(session);
        try {
            String path = transfer.memberPath(relative);
            if (!transfer.channel.lstat(path).isReg()) throw new IOException("SFTP source is not a regular file");
            return new java.io.FilterInputStream(transfer.channel.get(path)) {
                @Override public void close() throws IOException {
                    try { super.close(); }
                    finally { transfer.close(); }
                }
            };
        } catch (IOException | SftpException | RuntimeException failure) {
            transfer.close();
            throw new IOException("Cannot open the SFTP file", failure);
        }
    }

    @Override public void mkdir(String relative) throws IOException {
        try { channel.mkdir(memberPath(relative)); }
        catch (SftpException failure) { throw new IOException("Cannot create SFTP directory", failure); }
    }

    @Override public void rename(String source, String destination) throws IOException {
        try {
            String from = memberPath(source);
            memberPath(destination);
            var attrs = channel.lstat(from);
            if (!attrs.isReg() && !attrs.isDir()) throw new IOException("Unsupported SFTP member");
            String base = channel.pwd();
            String prefix = base.endsWith("/") ? base : base + "/";
            SftpRename.move(session, prefix + source, prefix + destination);
        } catch (SftpException failure) { throw new IOException("Cannot move SFTP member", failure); }
    }

    @Override public void delete(String relative, boolean directory) throws IOException {
        try {
            String path = memberPath(relative);
            var attrs = channel.lstat(path);
            if (directory && attrs.isDir()) channel.rmdir(path);
            else if (!directory && attrs.isReg()) channel.rm(path);
            else throw new IOException("SFTP member changed type");
        } catch (SftpException failure) { throw new IOException("Cannot delete SFTP member", failure); }
    }

    @Override public OutputStream create(String relative) throws IOException {
        try {
            String path = memberPath(relative);
            try {
                channel.lstat(path);
                throw new IOException("SFTP output already exists");
            } catch (SftpException missing) {
                if (missing.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw missing;
            }
            return channel.put(path);
        } catch (SftpException failure) { throw new IOException("Cannot write SFTP file", failure); }
    }

    private String memberPath(String relative) throws IOException, SftpException {
        RemoteStorage.checkMember(relative);
        for (int slash = relative.indexOf('/'); slash >= 0; slash = relative.indexOf('/', slash + 1)) {
            if (!channel.lstat("./" + relative.substring(0, slash)).isDir()) {
                throw new IOException("SFTP parent changed type");
            }
        }
        return "./" + relative;
    }

    @Override public void close() {
        try { channel.disconnect(); } finally { if (ownsSession) session.disconnect(); }
    }

}
