package org.fileterritory.android;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

final class ArchiveParts {
    static final int LIMIT = 128;
    private static final Pattern SEVEN_Z = Pattern.compile("(.+\\.7z\\.)([0-9]{3,6})");
    private static final Pattern RAR = Pattern.compile("(.+\\.part)([0-9]{1,6})\\.rar");
    private static final Pattern ZIP = Pattern.compile("(.+)\\.z([0-9]{2,4})");

    private record Part(String base, int number) {}

    static boolean firstSevenZ(String name) {
        Part part = parse(name, SEVEN_Z);
        return part != null && part.number() == 1;
    }

    static boolean firstRar(String name) {
        Part part = parse(name, RAR);
        return part != null && part.number() == 1;
    }

    static <T> List<T> order(String firstName, T first, Map<T, String> candidates, boolean rar) throws IOException {
        if (candidates.size() > LIMIT) throw new IOException("Archive volume limit");
        Pattern pattern = rar ? RAR : SEVEN_Z;
        Part initial = parse(firstName, pattern);
        if (initial == null || initial.number() != 1) throw new IOException("Start with the first archive volume");
        var ordered = new TreeMap<Integer, T>();
        ordered.put(1, first);
        for (var candidate : candidates.entrySet()) {
            if (candidate.getKey().equals(first)) continue;
            Part part = parse(candidate.getValue(), pattern);
            if (part == null || !part.base().equals(initial.base()) || part.number() < 2 || part.number() > LIMIT
                    || ordered.putIfAbsent(part.number(), candidate.getKey()) != null) {
                throw new IOException("Wrong or duplicate archive volume");
            }
        }
        if (ordered.size() < 2 || ordered.lastKey() != ordered.size()) throw new IOException("Missing archive volumes");
        return List.copyOf(ordered.values());
    }

    static <T> List<T> orderZip(String lastName, T last, Map<T, String> candidates) throws IOException {
        if (candidates.size() >= LIMIT || lastName == null || !lastName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new IOException("Last ZIP volume must end in .zip");
        }
        String base = lastName.substring(0, lastName.length() - 4).toLowerCase(Locale.ROOT);
        var ordered = new TreeMap<Integer, T>();
        for (var candidate : candidates.entrySet()) {
            if (candidate.getKey().equals(last)) continue;
            Part part = parse(candidate.getValue(), ZIP);
            if (part == null || !part.base().equals(base) || part.number() < 1 || part.number() >= LIMIT
                    || ordered.putIfAbsent(part.number(), candidate.getKey()) != null) {
                throw new IOException("Wrong or duplicate ZIP volume");
            }
        }
        if (ordered.isEmpty() || ordered.lastKey() != ordered.size()) throw new IOException("Missing ZIP volumes");
        var result = new java.util.ArrayList<>(ordered.values());
        result.add(last);
        return List.copyOf(result);
    }

    private static Part parse(String name, Pattern pattern) {
        if (name == null) return null;
        var match = pattern.matcher(name.toLowerCase(Locale.ROOT));
        return match.matches() ? new Part(match.group(1), Integer.parseInt(match.group(2))) : null;
    }

    private ArchiveParts() {}
}
