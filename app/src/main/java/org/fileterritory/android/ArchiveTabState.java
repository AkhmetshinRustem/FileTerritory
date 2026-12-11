package org.fileterritory.android;

import android.net.Uri;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** In-memory navigation state for an archive opened from the main tab strip. */
final class ArchiveTabState {
    private static final Map<String, WeakReference<ArchiveTabState>> open = new HashMap<>();
    static final String TAB = "workspace_tab";
    static final String IDS = "workspace_ids";
    static final String TITLES = "workspace_titles";
    static final String TARGET = "workspace_target";

    final Uri source;
    final String format;
    final FolderScroll<String, String> scroll = new FolderScroll<>();
    String folder = "";
    List<String> folders = List.of("");
    int selectedFolder, sort, filter;
    Integer displayMode;
    Set<String> selected = Set.of();
    List<Uri> volumes = List.of();

    ArchiveTabState(String id, Uri source, String format) {
        this.source = source;
        this.format = format;
        open.put(id, new WeakReference<>(this));
    }

    static ArchiveTabState find(String id) {
        var reference = open.get(id);
        return reference == null ? null : reference.get();
    }

    static void remove(String id) { open.remove(id); }
}
