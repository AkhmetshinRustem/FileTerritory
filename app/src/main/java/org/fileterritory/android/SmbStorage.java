package org.fileterritory.android;

import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileBasicInformation;
import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2Dialect;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.auth.NtlmAuthenticator;
import com.hierynomus.smbj.share.DiskShare;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class SmbStorage implements RemoteStorage {
    private static final java.util.Set<SMB2ShareAccess> SHARED = EnumSet.allOf(SMB2ShareAccess.class);
    private static final java.util.Set<SMB2CreateOptions> NO_FOLLOW = EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT);
    private final SMBClient client;
    private final DiskShare share;

    private SmbStorage(SMBClient client, DiskShare share) {
        this.client = client;
        this.share = share;
    }

    static SmbConfig configuration() {
        return SmbConfig.builder().withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0)
                .withSigningRequired(true).withEncryptData(true).withDfsEnabled(false).withMultiProtocolNegotiate(false)
                .withAuthenticators(new NtlmAuthenticator.Factory())
                .withTimeout(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .withSoTimeout(2L * TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).build();
    }

    static SmbStorage connect(String host, int port, String shareName, String domain, String user, char[] password)
            throws IOException {
        if (!RemoteStorage.validName(shareName)) throw new IOException("Invalid SMB share name");
        SmbConfig config = configuration();
        SMBClient client = new SMBClient(config);
        var auth = new AuthenticationContext(user, password, domain);
        try {
            var connection = client.connect(host, port);
            if (!config.getSupportedDialects().contains(connection.getNegotiatedProtocol().getDialect())) {
                throw new IOException("Unexpected SMB version");
            }
            var session = connection.authenticate(auth);
            if (!session.shouldEncryptData()) throw new IOException("SMB session encryption is unavailable");
            if (!(session.connectShare(shareName) instanceof DiskShare files)) throw new IOException("Not an SMB file share");
            return new SmbStorage(client, files);
        } catch (IOException | RuntimeException unavailable) {
            closeClient(client);
            throw new IOException("SMB connection failed", unavailable);
        } finally {
            Arrays.fill(auth.getPassword(), '\0');
        }
    }

    @Override public List<Entry> list(String relative) throws IOException {
        String name = smbPath(relative);
        checkParents(relative);
        var entries = new ArrayList<Entry>();
        try (var directory = share.openDirectory(name, EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES), null,
                EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
                SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT))) {
            checkReparse(directory);
            int scanned = 0;
            for (var item : directory) {
                if (++scanned > LIST_LIMIT || Thread.currentThread().isInterrupted()) throw new IOException("SMB listing limit");
                long attributes = item.getFileAttributes();
                if (!RemoteStorage.validName(item.getFileName())
                        || (attributes & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0) continue;
                boolean folder = (attributes & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;
                entries.add(new Entry(item.getFileName(), folder, folder ? -1 : item.getEndOfFile(),
                        item.getLastWriteTime().toEpochMillis()));
            }
            return entries;
        } catch (RuntimeException failure) {
            throw new IOException("Cannot list the SMB directory", failure);
        }
    }

    @Override public InputStream open(String relative) throws IOException {
        RemoteStorage.checkMember(relative);
        String name = smbPath(relative);
        checkParents(relative);
        try {
            var file = share.openFile(name, EnumSet.of(AccessMask.GENERIC_READ), null,
                    EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ), SMB2CreateDisposition.FILE_OPEN,
                    EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT));
            try {
                checkReparse(file);
                return new FilterInputStream(file.getInputStream()) {
                    @Override public void close() throws IOException {
                        try { super.close(); } finally { file.close(); }
                    }
                };
            } catch (IOException | RuntimeException failure) {
                file.close();
                throw failure;
            }
        } catch (RuntimeException failure) {
            throw new IOException("Cannot open the SMB file", failure);
        }
    }

    private static String smbPath(String relative) throws IOException {
        RemoteStorage.checkPath(relative);
        return relative.replace('/', '\\');
    }

    @Override public void mkdir(String relative) throws IOException {
        RemoteStorage.checkMember(relative);
        checkParents(relative);
        try (var directory = share.openDirectory(smbPath(relative), EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES),
                null, SHARED, SMB2CreateDisposition.FILE_CREATE, NO_FOLLOW)) {
            checkReparse(directory);
        } catch (RuntimeException failure) {
            throw new IOException("Cannot create SMB directory", failure);
        }
    }

    @Override public void rename(String source, String destination) throws IOException {
        RemoteStorage.checkMember(source);
        RemoteStorage.checkMember(destination);
        checkParents(source);
        checkParents(destination);
        try (var entry = share.open(smbPath(source), EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                null, SHARED, SMB2CreateDisposition.FILE_OPEN, NO_FOLLOW)) {
            checkReparse(entry);
            entry.rename(smbPath(destination), false);
        } catch (RuntimeException failure) {
            throw new IOException("Cannot rename SMB member", failure);
        }
    }

    @Override public void delete(String relative, boolean directory) throws IOException {
        RemoteStorage.checkMember(relative);
        checkParents(relative);
        var options = EnumSet.copyOf(NO_FOLLOW);
        options.add(directory ? SMB2CreateOptions.FILE_DIRECTORY_FILE : SMB2CreateOptions.FILE_NON_DIRECTORY_FILE);
        try (var entry = share.open(smbPath(relative), EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                null, SHARED, SMB2CreateDisposition.FILE_OPEN, options)) {
            checkReparse(entry);
            entry.deleteOnClose();
        } catch (RuntimeException failure) {
            throw new IOException("Cannot remove SMB member", failure);
        }
    }

    @Override public OutputStream create(String relative) throws IOException {
        RemoteStorage.checkMember(relative);
        checkParents(relative);
        try {
            var file = share.openFile(smbPath(relative), EnumSet.of(AccessMask.GENERIC_WRITE), null,
                    EnumSet.noneOf(SMB2ShareAccess.class), SMB2CreateDisposition.FILE_CREATE, NO_FOLLOW);
            try {
                return new java.io.FilterOutputStream(file.getOutputStream()) {
                    @Override public void write(byte[] data, int offset, int length) throws IOException {
                        out.write(data, offset, length);
                    }
                    @Override public void close() throws IOException {
                        try { out.close(); file.flush(); } finally { file.close(); }
                    }
                };
            } catch (RuntimeException failure) {
                file.close();
                throw failure;
            }
        } catch (RuntimeException failure) {
            throw new IOException("Cannot create SMB file", failure);
        }
    }

    private static void checkReparse(com.hierynomus.smbj.share.DiskEntry entry) throws IOException {
        long attributes = entry.getFileInformation(FileBasicInformation.class).getFileAttributes();
        if ((attributes & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0) {
            throw new IOException("SMB reparse points are unavailable");
        }
    }

    private void checkParents(String relative) throws IOException {
        for (int slash = relative.indexOf('/'); slash >= 0; slash = relative.indexOf('/', slash + 1)) {
            try (var parent = share.openDirectory(smbPath(relative.substring(0, slash)),
                    EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES), null, SHARED, SMB2CreateDisposition.FILE_OPEN, NO_FOLLOW)) {
                checkReparse(parent);
            } catch (RuntimeException failure) {
                throw new IOException("Cannot validate SMB parent directory", failure);
            }
        }
    }

    private static void closeClient(SMBClient client) {
        try { client.close(); } catch (Exception ignored) {}
    }

    @Override public void close() { closeClient(client); }
}
