package org.fileterritory.android;

import java.util.Set;

final class DuplicateNames {
    static String choose(String name, boolean directory, Set<String> occupied) {
        int dot = directory ? -1 : name.lastIndexOf('.');
        if (!directory && name.length() > 7 && name.regionMatches(true, name.length() - 7, ".tar.gz", 0, 7)) {
            dot = name.length() - 7;
        }
        boolean extension = dot > 0 && dot < name.length() - 1;
        String base = extension ? name.substring(0, dot) : name;
        String suffix = extension ? name.substring(dot) : "";
        int number = 2;
        String candidate;
        do {
            candidate = base + " (" + number++ + ")" + suffix;
        } while (occupied.contains(candidate));
        return candidate;
    }

    private DuplicateNames() {}
}
