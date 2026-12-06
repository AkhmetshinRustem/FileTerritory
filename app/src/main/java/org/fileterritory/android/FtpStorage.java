package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

final class FtpStorage implements RemoteStorage {
    private final FtpsClient client;
    FtpStorage(FtpsClient client) { this.client = client; }

    @Override public List<Entry> list(String folder) throws IOException {
        return client.listRelative(folder).stream().filter(entry -> RemoteStorage.validName(entry.name())).map(entry ->
                new Entry(entry.name(), entry.directory(), entry.size(), entry.modified() == null ? 0 : entry.modified().toEpochMilli())).toList();
    }

    @Override public void downloadTo(String path, OutputStream output, long limit) throws IOException {
        client.downloadPath(path, output, limit);
    }

    @Override public InputStream open(String path) throws IOException { throw new IOException("Use streaming FTP download"); }
    @Override public OutputStream create(String path) throws IOException { throw new IOException("Use named FTP upload"); }
    @Override public void mkdir(String path) throws IOException { client.makeDirectoryPath(path); }
    @Override public void rename(String from, String to) throws IOException { client.renamePath(from, to); }
    @Override public void delete(String path, boolean directory) throws IOException { client.deletePath(path, directory); }

    @Override public void upload(String folder, String name, InputStream source, java.util.function.BooleanSupplier cancelled,
            java.util.function.LongConsumer progress) throws IOException {
        if (!RemoteStorage.validName(name) || source == null
                || list(folder).stream().anyMatch(entry -> entry.name().equalsIgnoreCase(name))) throw new IOException("FTP destination exists");
        String temporary = RemoteStorage.child(folder, ".fileterritory-" + java.util.UUID.randomUUID());
        try {
            client.uploadPath(temporary, new java.io.FilterInputStream(source) {
                long count;
                @Override public int read(byte[] data, int offset, int length) throws IOException {
                    checkCancelled(cancelled);
                    int read = in.read(data, offset, length);
                    if (read > 0) progress.accept(count += read);
                    return read;
                }
            });
            checkCancelled(cancelled);
            client.renamePath(temporary, RemoteStorage.child(folder, name));
        } catch (IOException | RuntimeException failure) {
            try { client.deletePath(temporary, false); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static void checkCancelled(java.util.function.BooleanSupplier cancelled) throws IOException {
        RemoteStorage.checkCancelled(cancelled);
    }

    @Override public void close() { client.close(); }
}
