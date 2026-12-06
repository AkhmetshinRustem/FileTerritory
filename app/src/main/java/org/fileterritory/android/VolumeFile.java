package org.fileterritory.android;

import java.io.IOException;
import java.security.GeneralSecurityException;

interface VolumeFile extends AutoCloseable {
    int readAt(long position, byte[] output, int offset, int count, FatRoot.Sectors sectors)
            throws IOException, GeneralSecurityException;
    long size();
    @Override default void close() {}
}
