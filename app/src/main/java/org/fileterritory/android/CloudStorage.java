package org.fileterritory.android;

import android.content.Context;
import android.net.Uri;
import android.net.http.HttpEngine;
import android.net.http.HttpException;
import android.net.http.UrlRequest;
import android.net.http.UrlResponseInfo;
import android.util.Xml;
import java.io.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import org.xmlpull.v1.XmlPullParser;

/** Read-only HTTPS collection. S3 endpoint includes the bucket, WebDAV endpoint the collection. */
final class CloudStorage implements RemoteStorage {
    private static final int XML_LIMIT = 8 * 1024 * 1024;
    private final URI base;
    private final String region, user, secret;
    private final HttpEngine engine;
    private final ExecutorService callbacks = Executors.newSingleThreadExecutor();

    CloudStorage(Context context, String address, String region, String user, String secret) throws IOException {
        base = URI.create(address.endsWith("/") ? address : address + "/");
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null || !base.normalize().equals(base)) {
            throw new IOException("Expected an HTTPS endpoint");
        }
        if (region != null && !region.matches("[a-z0-9-]{1,64}")) throw new IOException("Invalid region");
        if (user.contains("\r") || user.contains("\n") || user.isEmpty() != secret.isEmpty()) {
            throw new IOException("Invalid credentials");
        }
        this.region = region;
        this.user = user;
        this.secret = secret;
        engine = region == null ? new HttpEngine.Builder(context.getApplicationContext()).build() : null;
    }

    private static String encode(String text) {
        return Uri.encode(text).replace("!", "%21").replace("'", "%27").replace("(", "%28")
                .replace(")", "%29").replace("*", "%2A");
    }

    private String basic() {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] mac(byte[] key, String value) throws java.security.GeneralSecurityException {
        var hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(key, "HmacSHA256"));
        return hmac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    }

    private void sign(HttpsURLConnection request, URI uri) throws IOException {
        if (user.isEmpty()) return;
        if (region == null) {
            request.setRequestProperty("Authorization", basic());
            return;
        }
        try {
            String time = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC).format(Instant.now());
            String date = time.substring(0, 8);
            String scope = date + "/" + region + "/s3/aws4_request";
            String headers = "host;x-amz-content-sha256;x-amz-date";
            String payload = "UNSIGNED-PAYLOAD";
            String canonical = "GET\n" + uri.getRawPath() + "\n" + Objects.toString(uri.getRawQuery(), "")
                    + "\nhost:" + uri.getRawAuthority() + "\nx-amz-content-sha256:" + payload
                    + "\nx-amz-date:" + time + "\n\n" + headers + "\n" + payload;
            var hex = HexFormat.of();
            String digest = hex.formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
            byte[] key = mac(mac(mac(mac(("AWS4" + secret).getBytes(StandardCharsets.UTF_8), date), region), "s3"), "aws4_request");
            String signature = hex.formatHex(mac(key, "AWS4-HMAC-SHA256\n" + time + "\n" + scope + "\n" + digest));
            Arrays.fill(key, (byte) 0);
            request.setRequestProperty("x-amz-date", time);
            request.setRequestProperty("x-amz-content-sha256", payload);
            request.setRequestProperty("Authorization", "AWS4-HMAC-SHA256 Credential=" + user + "/" + scope
                    + ", SignedHeaders=" + headers + ", Signature=" + signature);
        } catch (java.security.GeneralSecurityException failure) { throw new IOException(failure); }
    }

    private InputStream get(URI uri) throws IOException {
        var connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        connection.setRequestProperty("Accept-Encoding", "identity");
        try {
            sign(connection, uri);
            if (connection.getResponseCode() != 200) throw new IOException("Remote GET failed");
            return new FilterInputStream(connection.getInputStream()) {
                @Override public void close() throws IOException {
                    try { super.close(); } finally { connection.disconnect(); }
                }
            };
        } catch (IOException failure) { connection.disconnect(); throw failure; }
    }

    @Override public InputStream open(String path) throws IOException {
        RemoteStorage.checkMember(path);
        return get(URI.create(base.toASCIIString() + encode(path).replace("%2F", "/")));
    }

    private byte[] properties(String prefix) throws IOException {
        var result = new CompletableFuture<byte[]>();
        var builder = engine.newUrlRequestBuilder(base.toASCIIString() + encode(prefix).replace("%2F", "/"),
                callbacks, new UrlRequest.Callback() {
            final ByteArrayOutputStream data = new ByteArrayOutputStream();
            public void onRedirectReceived(UrlRequest r, UrlResponseInfo info, String url) { r.cancel(); }
            public void onResponseStarted(UrlRequest r, UrlResponseInfo info) {
                if (info.getHttpStatusCode() != 207) r.cancel();
                else r.read(ByteBuffer.allocateDirect(32768));
            }
            public void onReadCompleted(UrlRequest r, UrlResponseInfo info, ByteBuffer buffer) {
                buffer.flip();
                if (buffer.remaining() > XML_LIMIT - data.size()) { r.cancel(); return; }
                byte[] block = new byte[buffer.remaining()];
                buffer.get(block);
                data.write(block, 0, block.length);
                buffer.clear();
                r.read(buffer);
            }
            public void onSucceeded(UrlRequest r, UrlResponseInfo info) { result.complete(data.toByteArray()); }
            public void onFailed(UrlRequest r, UrlResponseInfo info, HttpException error) { result.completeExceptionally(error); }
            public void onCanceled(UrlRequest r, UrlResponseInfo info) { result.cancel(false); }
        }).setHttpMethod("PROPFIND").setCacheDisabled(true).addHeader("Depth", "1");
        if (!user.isEmpty()) builder.addHeader("Authorization", basic());
        var request = builder.build();
        request.start();
        try { return result.get(30, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        catch (ExecutionException | TimeoutException | CancellationException e) { throw new IOException(e); }
        finally { if (!request.isDone()) request.cancel(); }
    }

    @Override public List<Entry> list(String path) throws IOException {
        RemoteStorage.checkPath(path);
        String prefix = path.isEmpty() ? "" : path + "/";
        var entries = new LinkedHashMap<String, Entry>();
        String token = null;
        for (int page = 0; page < 32; page++) {
            byte[] xml;
            if (region == null) xml = properties(prefix);
            else {
                String query = (token == null ? "" : "continuation-token=" + encode(token) + "&")
                        + "delimiter=%2F&list-type=2&prefix=" + encode(prefix);
                try (var input = get(URI.create(base.toASCIIString() + "?" + query))) {
                    xml = input.readNBytes(XML_LIMIT + 1);
                    if (xml.length > XML_LIMIT) throw new IOException("Listing too large");
                }
            }
            token = parse(xml, prefix, entries);
            if (token == null) return List.copyOf(entries.values());
        }
        throw new IOException("Listing page limit");
    }

    private String parse(byte[] xml, String prefix, Map<String, Entry> entries) throws IOException {
        try {
            var parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
            parser.setInput(new ByteArrayInputStream(xml), "UTF-8");
            String token = null, key = null;
            boolean directory = false, truncated = false, valid = false;
            long size = -1;
            String root = region == null ? base.getPath() + prefix : prefix;
            for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                String tag = parser.getName();
                if (event == XmlPullParser.START_TAG) {
                    if (parser.getDepth() == 1) valid = tag.equals(region == null ? "multistatus" : "ListBucketResult");
                    switch (tag) {
                        case "response", "Contents", "CommonPrefixes" -> {
                            key = null;
                            directory = tag.equals("CommonPrefixes");
                            size = -1;
                        }
                        case "collection" -> directory = true;
                        case "href" -> key = base.resolve(parser.nextText()).getPath();
                        case "Key", "Prefix" -> { if (parser.getDepth() == 3) key = parser.nextText(); }
                        case "Size", "getcontentlength" -> {
                            String number = parser.nextText().trim();
                            if (!number.isEmpty()) size = Long.parseLong(number);
                        }
                        case "NextContinuationToken" -> token = parser.nextText();
                        case "IsTruncated" -> truncated = Boolean.parseBoolean(parser.nextText());
                    }
                } else if (event == XmlPullParser.END_TAG && parser.getDepth() == 2 &&
                        ("response".equals(tag) || "Contents".equals(tag) || "CommonPrefixes".equals(tag))) {
                    if (key == null || !key.startsWith(root)) continue;
                    String name = key.substring(root.length());
                    if (name.endsWith("/")) { directory = true; name = name.substring(0, name.length() - 1); }
                    if (RemoteStorage.validName(name) && !name.contains("/")) {
                        entries.put(name, new Entry(name, directory, directory ? -1 : size, 0));
                    }
                    if (entries.size() > LIST_LIMIT) throw new IOException("Listing limit");
                }
            }
            if (!valid || (truncated && token == null)) throw new IOException("Incomplete response");
            return token;
        } catch (org.xmlpull.v1.XmlPullParserException | IllegalArgumentException e) { throw new IOException(e); }
    }

    @Override public void mkdir(String path) throws IOException { throw new IOException("Read only"); }
    @Override public void rename(String from, String to) throws IOException { throw new IOException("Read only"); }
    @Override public void delete(String path, boolean folder) throws IOException { throw new IOException("Read only"); }
    @Override public OutputStream create(String path) throws IOException { throw new IOException("Read only"); }
    @Override public void close() {
        callbacks.shutdown();
        if (engine != null) engine.shutdown();
    }
}
