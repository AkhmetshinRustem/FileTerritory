package org.fileterritory.android;

import android.media.MediaDataSource;
import java.io.IOException;
import java.security.GeneralSecurityException;

final class ContainerMediaSource extends MediaDataSource {
    private final ContainerHeader.Session session;
    private final VolumeFile media;
    private final long size;
    private volatile boolean closed;

    ContainerMediaSource(ContainerHeader.Session session, FatRoot.Entry entry) throws IOException {
        this.session = session;
        try {
            media = session.openRandomFile(entry);
        } catch (GeneralSecurityException failure) {
            throw new IOException("Cannot open media stream", failure);
        }
        size = media.size();
    }

    @Override public synchronized int readAt(long position, byte[] buffer, int offset, int count)
            throws IOException {
        if (closed) throw new IOException("Media source closed");
        try {
            return session.readMedia(media, position, buffer, offset, count);
        } catch (GeneralSecurityException failure) {
            throw new IOException("Media read failed", failure);
        }
    }

    @Override public long getSize() { return size; }

    @Override public void close() {
        closed = true;
        media.close();
    }
}

