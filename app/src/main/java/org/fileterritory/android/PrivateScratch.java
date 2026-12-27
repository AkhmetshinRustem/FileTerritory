package org.fileterritory.android;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.BitSet;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Anonymous, authenticated scratch pages. Each file gets a fresh RAM-only key. */
final class PrivateScratch implements AutoCloseable {
    private static final int PAGE = 65536;
    private static final int RECORD = PAGE + 12 + 16;
    private final RandomAccessFile disk;
    private final BitSet allocated = new BitSet();
    private final byte[] key = new byte[32];
    private final SecureRandom random = new SecureRandom();
    private long length;
    private boolean failed;

    PrivateScratch(Context context) throws IOException {
        random.nextBytes(key);
        var path = Files.createTempFile(context.getCacheDir().toPath(), "scratch-", ".bin");
        disk = new RandomAccessFile(path.toFile(), "rw");
        try { Files.delete(path); }
        catch (IOException failure) { disk.close(); throw failure; }
    }

    private byte[] page(int index, byte[] replacement) throws IOException {
        boolean write = replacement != null;
        if (!write && !allocated.get(index)) return new byte[PAGE];
        try {
            disk.seek((long) index * RECORD);
            byte[] nonce = new byte[12];
            if (write) random.nextBytes(nonce);
            else disk.readFully(nonce);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(write ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(ByteBuffer.allocate(4).putInt(index).array());
            if (write) {
                byte[] ciphertext = cipher.doFinal(replacement);
                disk.write(nonce);
                disk.write(ciphertext);
                allocated.set(index);
                return null;
            }
            byte[] ciphertext = new byte[PAGE + 16];
            disk.readFully(ciphertext);
            return cipher.doFinal(ciphertext);
        } catch (GeneralSecurityException e) { throw new IOException(e); }
    }

    synchronized long size() throws IOException {
        if (failed) throw new IOException("Scratch I/O failed");
        return length;
    }

    synchronized int transfer(long offset, byte[] bytes, int start, int count, boolean write) throws IOException {
        if (failed || offset < 0 || offset > (2L << 30) - count) throw new IOException("Scratch limit");
        if (!write) count = (int) Math.min(count, Math.max(0, length - offset));
        int done = 0;
        try {
            while (done < count) {
                int index = (int) (offset / PAGE);
                int within = (int) (offset % PAGE);
                int chunk = Math.min(count - done, PAGE - within);
                byte[] clear = write && chunk == PAGE ? new byte[PAGE] : page(index, null);
                try {
                    if (write) {
                        System.arraycopy(bytes, start + done, clear, within, chunk);
                        page(index, clear);
                    } else System.arraycopy(clear, within, bytes, start + done, chunk);
                } finally { Arrays.fill(clear, (byte) 0); }
                offset += chunk;
                done += chunk;
            }
            if (write && count > 0) length = Math.max(length, offset);
            return done;
        } catch (IOException e) { failed = true; throw e; }
    }

    OutputStream output() {
        return new BufferedOutputStream(new OutputStream() {
            long offset;
            public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
            public void write(byte[] data, int start, int count) throws IOException {
                offset += transfer(offset, data, start, count, true);
            }
        }, PAGE);
    }

    InputStream input() {
        return new BufferedInputStream(new InputStream() {
            long offset;
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
            }
            public int read(byte[] data, int start, int count) throws IOException {
                int read = transfer(offset, data, start, count, false);
                offset += read;
                return read == 0 && count > 0 ? -1 : read;
            }
        }, PAGE);
    }

    private static final class Worker {
        static final Handler HANDLER;
        static {
            HandlerThread worker = new HandlerThread("private-scratch");
            worker.start();
            HANDLER = new Handler(worker.getLooper());
        }
    }

    ParcelFileDescriptor descriptor(Context context, boolean writable) throws IOException {
        return context.getSystemService(StorageManager.class).openProxyFileDescriptor(
                writable ? ParcelFileDescriptor.MODE_READ_WRITE : ParcelFileDescriptor.MODE_READ_ONLY,
                new ProxyFileDescriptorCallback() {
                    public long onGetSize() throws ErrnoException {
                        try { return size(); } catch (IOException e) { throw new ErrnoException("size", OsConstants.EIO); }
                    }
                    public int onRead(long offset, int count, byte[] bytes) throws ErrnoException {
                        try { return transfer(offset, bytes, 0, count, false); }
                        catch (IOException e) { throw new ErrnoException("read", OsConstants.EIO); }
                    }
                    public int onWrite(long offset, int count, byte[] bytes) throws ErrnoException {
                        try { return transfer(offset, bytes, 0, count, true); }
                        catch (IOException e) { throw new ErrnoException("write", OsConstants.EIO); }
                    }
                    public void onFsync() {}
                    public void onRelease() {}
                }, Worker.HANDLER);
    }

    @Override public synchronized void close() throws IOException {
        failed = true;
        Arrays.fill(key, (byte) 0);
        disk.close();
    }
}
