package org.fileterritory.android;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.IOException;

final class LocalWritableContainer implements ContainerHeader.WritableSource {
    private final ParcelFileDescriptor descriptor;
    private final ParcelFileDescriptor.AutoCloseOutputStream owner;
    private final long size;

    LocalWritableContainer(ParcelFileDescriptor descriptor) throws IOException {
        this.descriptor = descriptor;
        owner = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
        try {
            var stat = Os.fstat(descriptor.getFileDescriptor());
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size < 512
                    || owner.getChannel().tryLock() == null) throw new IOException("File cannot be locked for writing");
            size = stat.st_size;
        } catch (ErrnoException | IOException | RuntimeException failure) {
            owner.close();
            throw new IOException("Cannot open local writable container", failure);
        }
    }

    @Override public long size() { return size; }
    @Override public void readFully(long offset, byte[] bytes) throws IOException { transfer(offset, bytes, false); }
    @Override public void writeFully(long offset, byte[] bytes) throws IOException { transfer(offset, bytes, true); }

    private void transfer(long offset, byte[] bytes, boolean write) throws IOException {
        if (offset < 0 || offset > size - bytes.length) throw new IOException("Container access outside file");
        try {
            int position = 0;
            while (position < bytes.length) {
                int count = write
                        ? Os.pwrite(descriptor.getFileDescriptor(), bytes, position, bytes.length - position, offset + position)
                        : Os.pread(descriptor.getFileDescriptor(), bytes, position, bytes.length - position, offset + position);
                if (count <= 0) throw new IOException("Short container access");
                position += count;
            }
        } catch (ErrnoException failure) { throw new IOException(failure); }
    }

    @Override public void sync() throws IOException {
        try { Os.fsync(descriptor.getFileDescriptor()); }
        catch (ErrnoException failure) { throw new IOException(failure); }
    }

    @Override public void close() throws IOException { owner.close(); }
}
