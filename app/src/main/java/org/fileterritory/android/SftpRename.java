package org.fileterritory.android;

import com.jcraft.jsch.ChannelSubsystem;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Uses SFTP v3 RENAME, whose destination must not exist. POSIX rename would replace it. */
final class SftpRename {
    static void move(Session session, String source, String target) throws IOException {
        ChannelSubsystem channel = null;
        try {
            channel = (ChannelSubsystem) session.openChannel("subsystem");
            channel.setSubsystem("sftp");
            channel.setWantReply(true);
            try (var input = new DataInputStream(channel.getInputStream());
                    var output = new DataOutputStream(channel.getOutputStream())) {
                channel.connect(RemoteStorage.TIMEOUT_MILLIS);
                output.writeInt(5);
                output.writeByte(1); // SSH_FXP_INIT
                output.writeInt(3);
                output.flush();
                try (var version = reply(channel, input)) {
                    if (version.readUnsignedByte() != 2 || version.readInt() != 3) {
                        throw new IOException("Expected SFTP version 3");
                    }
                }
                byte[] from = source.getBytes(StandardCharsets.UTF_8);
                byte[] to = target.getBytes(StandardCharsets.UTF_8);
                output.writeInt(13 + from.length + to.length);
                output.writeByte(18); // SSH_FXP_RENAME
                output.writeInt(1);
                output.writeInt(from.length);
                output.write(from);
                output.writeInt(to.length);
                output.write(to);
                output.flush();
                try (var status = reply(channel, input)) {
                    if (status.readUnsignedByte() != 101 || status.readInt() != 1 || status.readInt() != 0) {
                        throw new IOException("SFTP move rejected");
                    }
                }
            }
        } catch (JSchException failure) {
            throw new IOException("Cannot start SFTP move", failure);
        } finally {
            if (channel != null) channel.disconnect();
        }
    }

    private static DataInputStream reply(ChannelSubsystem channel, DataInputStream input) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RemoteStorage.TIMEOUT_MILLIS);
        await(channel, input, 4, deadline);
        int size = input.readInt();
        if (size < 5 || size > 64 * 1024) throw new IOException("Invalid SFTP response length");
        byte[] packet = new byte[size];
        for (int offset = 0; offset < size;) {
            await(channel, input, 1, deadline);
            int count = input.read(packet, offset, Math.min(input.available(), size - offset));
            if (count < 1) throw new IOException("Incomplete SFTP response");
            offset += count;
        }
        return new DataInputStream(new ByteArrayInputStream(packet));
    }

    private static void await(ChannelSubsystem channel, DataInputStream input, int count, long deadline) throws IOException {
        while (input.available() < count) {
            if (channel.isEOF() || channel.isClosed() || System.nanoTime() - deadline >= 0) {
                throw new IOException("SFTP reply timed out or channel closed");
            }
            try { Thread.sleep(10); }
            catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new IOException("SFTP operation cancelled", cancelled);
            }
        }
    }

    private SftpRename() {}
}
