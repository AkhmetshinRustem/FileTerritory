package org.fileterritory.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.IOException;
import java.io.InputStream;
import android.graphics.ImageDecoder;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Generates thumbnails for the current screen, with an in-memory cache only. */
final class ThumbnailLoader implements AutoCloseable {
    int memoryBytes() { return images.size(); }
    private static final int EDGE = 256;
    private static final int STREAM_LIMIT = 12 * 1024 * 1024;
    private record Key(Uri uri, String mime, long modified, long size) {}

    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(24), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final LruCache<Object, Bitmap> images = new LruCache<>(6 * 1024 * 1024) {
        @Override protected int sizeOf(Object key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private final LruCache<Object, Boolean> failed = new LruCache<>(64);
    private final WeakHashMap<ImageView, Boolean> boundViews = new WeakHashMap<>();
    private int generation;

    ThumbnailLoader(Context context) {
        this.context = context.getApplicationContext();
    }

    void bind(ImageView view, Uri uri, String mime, long modified, long size) {
        view.setImageDrawable(null);
        view.setTag(null);
        if (mime == null || (!mime.startsWith("image/") && !mime.startsWith("video/"))) return;
        Key key = new Key(uri, mime, modified, size);
        if (RemoteDocumentsProvider.isRemote(uri)) {
            bindStream(view, key, mime, size, limit -> RemoteDocumentsProvider.thumbnailBytes(uri, limit));
            return;
        }
        bindRequest(view, key, () -> decode(key));
    }

    void bindContainer(ImageView view, ContainerHeader.Session session, FatRoot.Entry entry, String mime) {
        view.setImageDrawable(null);
        view.setTag(null);
        if (mime == null || (!mime.startsWith("image/") && !mime.startsWith("video/"))) return;
        bindRequest(view, entry, () -> decodeContainer(session, entry, mime));
    }

    interface Contents { byte[] read(int limit) throws IOException; }

    void bindStream(ImageView view, Object key, String mime, long size, Contents contents) {
        view.setImageDrawable(null);
        view.setTag(null);
        if (size < 1 || size > STREAM_LIMIT || mime == null || !(mime.startsWith("image/") || mime.startsWith("video/"))) return;
        bindRequest(view, key, () -> {
            byte[] data = null;
            try {
                data = contents.read((int) size);
                if (data == null || data.length != size) return null;
                if (!mime.startsWith("video/")) return ContainerPreview.decodeImage(data, EDGE);
                byte[] buffer = data;
                try (var video = new MediaMetadataRetriever(); var source = new android.media.MediaDataSource() {
                    @Override public int readAt(long position, byte[] target, int offset, int length) {
                        if (position >= buffer.length) return -1;
                        int count = (int) Math.min(buffer.length - position, length);
                        System.arraycopy(buffer, (int) position, target, offset, count);
                        return count;
                    }
                    @Override public long getSize() { return buffer.length; }
                    @Override public void close() {}
                }) {
                    video.setDataSource(source);
                    return video.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE);
                }
            } catch (Exception failure) { return null; }
            finally { if (data != null) java.util.Arrays.fill(data, (byte) 0); }
        });
    }

    private void bindRequest(ImageView view, Object key, java.util.function.Supplier<Bitmap> decoder) {
        boundViews.put(view, Boolean.TRUE);
        Object binding = new Object();
        view.setTag(binding);
        Bitmap available = images.get(key);
        if (available != null) {
            view.setImageBitmap(available);
            return;
        }
        if (failed.get(key) != null) return;
        int token = generation;
        WeakReference<ImageView> reference = new WeakReference<>(view);
        workers.execute(() -> {
            Bitmap bitmap = decoder.get();
            ui.post(() -> {
                if (token != generation) return;
                if (bitmap == null) failed.put(key, true);
                else images.put(key, bitmap);
                ImageView target = reference.get();
                if (target != null && target.getTag() == binding && bitmap != null) target.setImageBitmap(bitmap);
            });
        });
    }

    private Bitmap decode(Key key) {
        try {
            if (key.mime().startsWith("video/")) {
                try (var descriptor = context.getContentResolver().openAssetFileDescriptor(key.uri(), "r");
                        MediaMetadataRetriever video = new MediaMetadataRetriever()) {
                    if (descriptor == null) return null;
                    long length = descriptor.getDeclaredLength();
                    if (length >= 0) {
                        video.setDataSource(descriptor.getFileDescriptor(), descriptor.getStartOffset(), length);
                    } else {
                        video.setDataSource(descriptor.getFileDescriptor());
                    }
                    return video.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE);
                }
            }
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), key.uri()),
                    (decoder, info, source) -> {
                        int width = info.getSize().getWidth();
                        int height = info.getSize().getHeight();
                        double ratio = Math.min(1.0, (double) EDGE / Math.max(width, height));
                        decoder.setTargetSize(Math.max(1, (int) (width * ratio)), Math.max(1, (int) (height * ratio)));
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
        } catch (Exception failure) {
            return null;
        }
    }

    private Bitmap decodeContainer(ContainerHeader.Session session, FatRoot.Entry entry, String mime) {
        try {
            if (mime.startsWith("video/")) {
                try (ContainerMediaSource source = new ContainerMediaSource(session, entry);
                        MediaMetadataRetriever video = new MediaMetadataRetriever()) {
                    video.setDataSource(source);
                    return video.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE);
                }
            }
            if (entry.size() > ContainerPreview.Kind.IMAGE.limit) return decodeLargeImage(session, entry, EDGE);
            byte[] bytes = session.readFile(entry, ContainerPreview.Kind.IMAGE.limit);
            try {
                return ContainerPreview.decodeImage(bytes, EDGE);
            } finally {
                java.util.Arrays.fill(bytes, (byte) 0);
            }
        } catch (Exception failure) {
            return null;
        }
    }

    static Bitmap decodeLargeImage(ContainerHeader.Session session, FatRoot.Entry entry, int edge) throws IOException {
        return decodeLargeImage(session, entry, edge, null);
    }

    static Bitmap decodeLargeImage(ContainerHeader.Session session, FatRoot.Entry entry, int edge,
            int[] dimensions) throws IOException {
        try (ContainerMediaSource source = new ContainerMediaSource(session, entry)) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(new ImageStream(source), null, options);
            int longest = Math.max(options.outWidth, options.outHeight);
            if (options.outWidth <= 0 || options.outHeight <= 0 || longest > 32768) return null;
            if (dimensions != null) {
                dimensions[0] = options.outWidth;
                dimensions[1] = options.outHeight;
            }
            options.inSampleSize = 1;
            while (longest / options.inSampleSize > edge) options.inSampleSize <<= 1;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeStream(new ImageStream(source), null, options);
        }
    }

    private static final class ImageStream extends InputStream {
        private final ContainerMediaSource source;
        private final byte[] one = new byte[1];
        private long position;

        ImageStream(ContainerMediaSource source) { this.source = source; }

        @Override public int read() throws IOException {
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, count, bytes.length);
            if (count == 0) return 0;
            if (Thread.currentThread().isInterrupted()) throw new IOException("Image decoding interrupted");
            int read = source.readAt(position, bytes, offset, count);
            if (read > 0) position += read;
            return read;
        }

        @Override public long skip(long count) {
            long skipped = Math.min(Math.max(0, count), Math.max(0, source.getSize() - position));
            position += skipped;
            return skipped;
        }
    }

    void clear() {
        generation++;
        workers.getQueue().clear();
        for (ImageView view : boundViews.keySet()) {
            if (view != null) {
                view.setImageDrawable(null);
                view.setTag(null);
            }
        }
        boundViews.clear();
        images.evictAll();
        failed.evictAll();
    }

    @Override public void close() {
        clear();
        workers.shutdownNow();
    }
}

