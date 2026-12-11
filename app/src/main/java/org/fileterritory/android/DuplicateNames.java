package org.fileterritory.android;

import java.util.Set;

final class DuplicateNames {
    static String choose(String name, boolean directory, Set<String> occupied) {
        return choose(name, directory, Integer.MAX_VALUE, occupied::contains);
    }

    static String choose(String name, boolean directory, int maxLength,
            java.util.function.Predicate<String> occupied) {
        int dot = directory ? -1 : name.lastIndexOf('.');
        if (!directory && name.length() > 7 && name.regionMatches(true, name.length() - 7, ".tar.gz", 0, 7)) {
            dot = name.length() - 7;
        }
        boolean extension = dot > 0 && dot < name.length() - 1 && name.length() - dot <= maxLength - 12;
        String base = extension ? name.substring(0, dot) : name;
        String suffix = extension ? name.substring(dot) : "";
        int number = 2;
        String candidate;
        do {
            String marker = " (" + number++ + ")";
            int end = Math.min(base.length(), maxLength - marker.length() - suffix.length());
            if (end < base.length() && end > 0 && Character.isHighSurrogate(base.charAt(end - 1))) end--;
            candidate = base.substring(0, end) + marker + suffix;
        } while (occupied.test(candidate));
        return candidate;
    }

    private DuplicateNames() {}
}
