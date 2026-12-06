package org.fileterritory.android;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

final class MountInfo {
    record Type(String name, boolean accessLayer) {}
    private final Map<String, String> mounts;

    private MountInfo(Map<String, String> mounts) { this.mounts = mounts; }

    static MountInfo read(BufferedReader input) throws IOException {
        var mounts = new HashMap<String, String>();
        String line;
        while ((line = input.readLine()) != null) {
            int separator = line.indexOf(" - ");
            if (separator < 0) continue;
            String[] fields = line.substring(0, separator).split(" ", 6);
            if (fields.length < 5) continue;
            int typeEnd = line.indexOf(' ', separator + 3);
            if (typeEnd < 0) continue;
            String type = line.substring(separator + 3, typeEnd);
            if (!type.matches("[a-zA-Z0-9_.-]{1,64}")) continue;
            mounts.put(unescape(fields[4]), type);
        }
        return new MountInfo(mounts);
    }

    Type lookup(String directory, String removableUuid) {
        if (removableUuid != null && removableUuid.matches("[a-zA-Z0-9-]{1,64}")) {
            String backing = mounts.get("/mnt/media_rw/" + removableUuid);
            if (backing != null && !isAccessLayer(backing)) return new Type(backing, false);
        }
        String path = directory;
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        String type = mounts.get(path);
        if (type != null && !type.equals("tmpfs") && !type.equals("rootfs")) return new Type(type, isAccessLayer(type));
        // Emulated storage can be exposed below a shared FUSE mount.
        while (path.lastIndexOf('/') > 0) {
            path = path.substring(0, path.lastIndexOf('/'));
            type = mounts.get(path);
            if (type != null) return isAccessLayer(type) ? new Type(type, true) : null;
        }
        return null;
    }

    private static boolean isAccessLayer(String type) {
        return type.equals("fuse") || type.equals("fuseblk") || type.startsWith("fuse.") || type.equals("sdcardfs");
    }

    private static String unescape(String value) {
        var decoded = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '\\' && i + 3 < value.length()) {
                String escape = value.substring(i + 1, i + 4);
                char replacement = switch (escape) {
                    case "040" -> ' ';
                    case "011" -> '\t';
                    case "012" -> '\n';
                    case "134" -> '\\';
                    default -> '\0';
                };
                if (replacement != '\0') {
                    decoded.append(replacement);
                    i += 3;
                    continue;
                }
            }
            decoded.append(value.charAt(i));
        }
        return decoded.toString();
    }
}
