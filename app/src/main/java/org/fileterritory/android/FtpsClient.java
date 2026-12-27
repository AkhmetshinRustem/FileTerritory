package org.fileterritory.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Passive FTP client with an explicit, never downgraded transport mode. */
final class FtpsClient implements AutoCloseable {
    private static final int TIMEOUT = 15_000;
    private static final int MAX_LINE = 8192;
    private static final int MAX_ENTRIES = 12_000;
    private static final Pattern EPSV = Pattern.compile("\\((.)(?:\\1){2}([0-9]{1,5})\\1\\)");
    private static final DateTimeFormatter UTC_DATE = DateTimeFormatter.ofPattern("uuuuMMddHHmmss", Locale.ROOT)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    record Entry(String name, boolean directory, long size, Instant modified) {}
    enum RenameResult { RENAMED, NAME_TAKEN, REJECTED }

    private final String host;
    private final int port;
    enum Mode { EXPLICIT_TLS, IMPLICIT_TLS, PLAIN }
    private final Mode mode;
    private volatile Socket control, data;
    private volatile boolean closed;
    private BufferedInputStream replies;
    private OutputStream commands;

    FtpsClient(String host, int port, Mode mode) {
        this.host = host;
        this.port = port;
        this.mode = java.util.Objects.requireNonNull(mode);
    }

    void connect(String user, char[] password) throws IOException {
        Socket plain = new Socket();
        try {
            track(plain, false);
            plain.connect(new InetSocketAddress(host, port), TIMEOUT);
            plain.setSoTimeout(TIMEOUT);
            plain.setKeepAlive(true);
            plain.setTcpNoDelay(true);
            setControl(mode == Mode.IMPLICIT_TLS ? protect(plain, port, false) : plain);
            expect(reply().code(), 220);
            if (mode == Mode.EXPLICIT_TLS) {
                expect(command("AUTH TLS").code(), 234);
                setControl(protect(plain, port, false));
            }
            int userReply = commandWithArgument("USER", user).code();
            if (userReply == 331) {
                writePassword(password);
                expect(reply().code(), 230);
            } else expect(userReply, 230);
            if (mode != Mode.PLAIN) {
                expect(command("PBSZ 0").code(), 200);
                expect(command("PROT P").code(), 200);
            }
            expect(command("TYPE I").code(), 200);
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    ArrayList<Entry> list() throws IOException {
        return listRelative("");
    }

    ArrayList<Entry> listRelative(String directory) throws IOException {
        if (!directory.isEmpty()) {
            for (String part : directory.split("/", -1)) {
                if (!validName(part)) throw new IOException("Invalid remote directory path");
            }
        }
        ArrayList<Entry> items = new ArrayList<>();
        boolean listed = readListing(directory, line -> {
            Entry parsed = parseEntry(line);
            if (parsed != null) items.add(parsed);
        });
        if (!listed) throw new IOException("Cannot list remote directory");
        return items;
    }

    FolderSearch.Result<Entry> search(String query, Runnable checkCancelled) throws IOException {
        var root = new FolderSearch.Entry<Entry>("", "", true, null);
        var result = FolderSearch.find(root, query, (folder, remaining) -> {
            List<Entry> items = listRelative(folder.id());
            int count = Math.min(remaining, items.size());
            var children = new ArrayList<FolderSearch.Entry<Entry>>(count);
            for (int i = 0; i < count; i++) {
                Entry entry = items.get(i);
                String id = folder.id().isEmpty() ? entry.name() : folder.id() + "/" + entry.name();
                children.add(new FolderSearch.Entry<>(id, entry.name(), entry.directory(), entry));
            }
            return new FolderSearch.Batch<>(children, count, count < items.size());
        }, () -> {
            if (closed) throw new IllegalStateException("FTP session closed");
            checkCancelled.run();
        });
        if (closed) throw new IOException("FTP session closed");
        return result;
    }

    private boolean readListing(String directory, Consumer<String> readEntry) throws IOException {
        String request = directory.isEmpty() ? "MLSD" : "MLSD " + directory;
        validateCommand(request);
        return transfer(request, socket -> {
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
            for (int i = 0; ; i++) {
                String line = readLine(input);
                if (line == null) break;
                if (i >= MAX_ENTRIES) throw new IOException("Too many FTP entries");
                readEntry.accept(line);
            }
        }, !directory.isEmpty());
    }

    void enter(String name) throws IOException {
        if (!validName(name)) throw new IOException("Invalid remote directory");
        expect(commandWithArgument("CWD", name).code(), 250);
    }

    void up() throws IOException {
        expect(command("CDUP").code(), 200, 250);
    }

    void makeDirectory(String name) throws IOException {
        if (!validName(name)) throw new IOException("Invalid remote directory");
        expect(commandWithArgument("MKD", name).code(), 257, 250);
    }

    RenameResult rename(String name, String newName) throws IOException {
        if (!validName(name) || !validName(newName)) throw new IOException("Invalid remote name");
        if (name.equals(newName)) return RenameResult.RENAMED;
        boolean[] occupied = {false};
        readListing("", line -> {
            int separator = line.indexOf(' ');
            if (separator < 0) return;
            String listed = line.substring(separator + 1);
            if (!listed.equals(name) && listed.equalsIgnoreCase(newName)) occupied[0] = true;
        });
        if (occupied[0]) return RenameResult.NAME_TAKEN;
        if (!acceptedMutation(commandWithArgument("RNFR", name).code(), 350)) return RenameResult.REJECTED;
        return acceptedMutation(commandWithArgument("RNTO", newName).code(), 250)
                ? RenameResult.RENAMED : RenameResult.REJECTED;
    }

    boolean delete(Entry entry) throws IOException {
        if (!validName(entry.name())) throw new IOException("Invalid remote name");
        return acceptedMutation(commandWithArgument(entry.directory() ? "RMD" : "DELE", entry.name()).code(), 250);
    }

    private static boolean acceptedMutation(int code, int expected) throws IOException {
        if (code == expected) return true;
        if (code >= 400 && code < 600 && code != 421 && code != 530) return false;
        throw new IOException("Unexpected FTP response code " + code);
    }

    void download(String name, OutputStream destination, long limit) throws IOException {
        if (!validName(name)) throw new IOException("Invalid remote filename");
        transfer("RETR " + name, socket -> copy(socket.getInputStream(), destination, limit));
    }

    boolean tryDownload(String name, OutputStream destination, long limit) throws IOException {
        if (!validName(name)) throw new IOException("Invalid remote filename");
        return transfer("RETR " + name, socket -> copy(socket.getInputStream(), destination, limit), true);
    }

    void uploadUnique(InputStream source) throws IOException {
        transfer("STOU", socket -> {
            OutputStream sink = socket.getOutputStream();
            copy(source, sink, Long.MAX_VALUE);
            sink.flush();
        });
    }

    void downloadPath(String path, OutputStream destination, long limit) throws IOException {
        RemoteStorage.checkMember(path);
        transfer("RETR " + path, socket -> copy(socket.getInputStream(), destination, limit));
    }

    void uploadPath(String path, InputStream source) throws IOException {
        RemoteStorage.checkMember(path);
        transfer("STOR " + path, socket -> {
            var sink = socket.getOutputStream();
            copy(source, sink, Long.MAX_VALUE);
            sink.flush();
        });
    }

    void makeDirectoryPath(String path) throws IOException {
        RemoteStorage.checkMember(path);
        expect(command("MKD " + path).code(), 257, 250);
    }

    void deletePath(String path, boolean directory) throws IOException {
        RemoteStorage.checkMember(path);
        expect(command((directory ? "RMD " : "DELE ") + path).code(), 250);
    }

    void renamePath(String from, String to) throws IOException {
        RemoteStorage.checkMember(from);
        RemoteStorage.checkMember(to);
        int slash = to.lastIndexOf('/');
        String parent = slash < 0 ? "" : to.substring(0, slash);
        String name = to.substring(slash + 1);
        if (listRelative(parent).stream().anyMatch(entry -> entry.name().equalsIgnoreCase(name))) throw new IOException("Name already exists");
        expect(command("RNFR " + from).code(), 350);
        expect(command("RNTO " + to).code(), 250);
    }

    private static void copy(InputStream source, OutputStream target, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        try {
            long total = 0;
            int count;
            while ((count = source.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted() || count > limit - total) {
                    throw new IOException("Transfer interrupted or size limit exceeded");
                }
                target.write(buffer, 0, count);
                total += count;
            }
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private interface DataAction { void run(Socket data) throws IOException; }

    private void transfer(String request, DataAction operation) throws IOException {
        transfer(request, operation, false);
    }

    private boolean transfer(String request, DataAction operation, boolean allowRefusal) throws IOException {
        final int port = passivePort();
        Socket socket = new Socket();
        try {
            track(socket, true);
            socket.connect(new InetSocketAddress(control.getInetAddress(), port), TIMEOUT);
            socket.setSoTimeout(TIMEOUT);
            int response = command(request).code();
            if (allowRefusal && response >= 400 && response < 600 && response != 421 && response != 530) return false;
            expect(response, 125, 150);
            try (Socket channel = mode == Mode.PLAIN ? socket : protect(socket, port, true)) {
                operation.run(channel);
            }
            expect(reply().code(), 226, 250);
            return true;
        } catch (IOException | RuntimeException error) {
            // If a transfer fails, pending control replies would make reuse unsafe.
            close();
            throw error;
        } finally {
            closeQuietly(socket);
            data = null;
        }
    }

    private int passivePort() throws IOException {
        Reply extended = command("EPSV");
        if (extended.code() == 229) {
            Matcher match = EPSV.matcher(extended.line());
            if (!match.find()) throw new IOException("Invalid EPSV response");
            return checkedPort(Integer.parseInt(match.group(2)));
        }
        if (!(control.getInetAddress() instanceof Inet4Address)
                || (extended.code() != 500 && extended.code() != 501 && extended.code() != 502
                    && extended.code() != 504 && extended.code() != 522)) {
            throw new IOException("Extended passive mode unavailable");
        }
        Reply passive = command("PASV");
        expect(passive.code(), 227);
        int open = passive.line().indexOf('('), close = passive.line().indexOf(')', open + 1);
        if (open < 0 || close < 0) throw new IOException("Invalid PASV response");
        String[] fields = passive.line().substring(open + 1, close).split(",", -1);
        if (fields.length != 6) throw new IOException("Invalid PASV response");
        // Ignore the advertised host; use the authenticated control peer.
        return checkedPort(octet(fields[4]) * 256 + octet(fields[5]));
    }

    private static int octet(String value) throws IOException {
        if (!value.trim().matches("[0-9]{1,3}")) throw new IOException("Invalid passive port");
        int octet = Integer.parseInt(value.trim());
        if (octet > 255) throw new IOException("Invalid passive port");
        return octet;
    }

    private static int checkedPort(int value) throws IOException {
        if (value < 1 || value > 65535) throw new IOException("Invalid passive port");
        return value;
    }

    private SSLSocket protect(Socket transport, int port, boolean forData) throws IOException {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(transport, host, port, true);
        track(ssl, forData);
        ssl.setSoTimeout(TIMEOUT);
        SSLParameters parameters = ssl.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        parameters.setProtocols(Arrays.stream(ssl.getSupportedProtocols())
                .filter(protocol -> protocol.equals("TLSv1.2") || protocol.equals("TLSv1.3")).toArray(String[]::new));
        ssl.setSSLParameters(parameters);
        ssl.startHandshake();
        return ssl;
    }

    private synchronized void track(Socket socket, boolean forData) throws IOException {
        if (closed) {
            closeQuietly(socket);
            throw new IOException("Connection closed");
        }
        if (forData) data = socket;
        else control = socket;
    }

    private void setControl(Socket socket) throws IOException {
        replies = new BufferedInputStream(socket.getInputStream());
        commands = socket.getOutputStream();
    }

    private Reply command(String request) throws IOException {
        validateCommand(request);
        commands.write((request + "\r\n").getBytes(StandardCharsets.UTF_8));
        commands.flush();
        return reply();
    }

    private Reply commandWithArgument(String verb, String argument) throws IOException {
        validateCommand(argument);
        return command(verb + " " + argument);
    }

    private void writePassword(char[] password) throws IOException {
        for (char c : password) if (Character.isISOControl(c)) throw new IOException("Invalid password characters");
        java.nio.ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        try {
            commands.write(new byte[]{'P','A','S','S',' '});
            commands.write(encoded.array(), encoded.position(), encoded.remaining());
            commands.write(new byte[]{'\r','\n'});
            commands.flush();
        } finally {
            Arrays.fill(encoded.array(), (byte) 0);
        }
    }

    private static void validateCommand(String command) throws IOException {
        if (command.length() > 4096 || command.chars().anyMatch(Character::isISOControl)) {
            throw new IOException("Invalid FTP command");
        }
    }

    static boolean validName(String name) {
        return !name.isBlank() && !name.equals(".") && !name.equals("..") && name.length() <= 255
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0
                && name.chars().noneMatch(Character::isISOControl);
    }

    private record Reply(int code, String line) {}

    private Reply reply() throws IOException {
        String first = readLine(replies);
        if (first == null || first.length() < 4 || !first.substring(0, 3).matches("[1-5][0-9]{2}")) {
            throw new IOException("Invalid FTP response");
        }
        int code = Integer.parseInt(first.substring(0, 3));
        if (first.charAt(3) == ' ') return new Reply(code, first);
        if (first.charAt(3) != '-') throw new IOException("Invalid FTP response");
        String end = first.substring(0, 3) + " ";
        for (int i = 0; i < 60; i++) {
            String line = readLine(replies);
            if (line == null) break;
            if (line.startsWith(end)) return new Reply(code, line);
        }
        throw new IOException("Truncated or oversized FTP response");
    }

    private static void expect(int code, int... allowed) throws IOException {
        for (int value : allowed) if (code == value) return;
        throw new IOException("Unexpected FTP response code " + code);
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
        while (bytes.size() < MAX_LINE) {
            int value = input.read();
            if (value == -1 && bytes.size() == 0) return null;
            if (value == -1) throw new IOException("Incomplete FTP line");
            if (value == '\n') {
                String line = bytes.toString(StandardCharsets.UTF_8);
                return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            }
            bytes.write(value);
        }
        throw new IOException("Oversized FTP line");
    }

    static Entry parseEntry(String line) {
        int space = line.indexOf(' ');
        if (space < 0) return null;
        String name = line.substring(space + 1);
        if (!validName(name)) return null;
        String type = "";
        long size = -1;
        Instant modified = null;
        for (String field : line.substring(0, space).split(";")) {
            int equals = field.indexOf('=');
            if (equals < 1) continue;
            String value = field.substring(equals + 1);
            switch (field.substring(0, equals).toLowerCase(Locale.ROOT)) {
                case "type" -> type = value.toLowerCase(Locale.ROOT);
                case "size" -> {
                    try { size = Long.parseLong(value); } catch (NumberFormatException ignored) {}
                }
                case "modify" -> {
                    if (value.length() >= 14) {
                        try {
                            modified = LocalDateTime.parse(value.substring(0, 14), UTC_DATE).toInstant(ZoneOffset.UTC);
                        } catch (java.time.DateTimeException ignored) {}
                    }
                }
            }
        }
        if (!type.equals("dir") && !type.equals("file")) return null;
        return new Entry(name, type.equals("dir"), Math.max(-1, size), modified);
    }

    @Override public synchronized void close() {
        closed = true;
        closeQuietly(data);
        closeQuietly(control);
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) {}
    }
}


