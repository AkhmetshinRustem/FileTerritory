package org.fileterritory.android;

import android.widget.AbsListView;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.IntFunction;

final class FolderScroll<K, I> {
    private static final int LIMIT = 128;
    private record Anchor<I>(I item, int position, int offset) {}
    private final LinkedHashMap<K, Anchor<I>> anchors = new LinkedHashMap<>(16, .75f, true);

    void save(K folder, AbsListView list, IntFunction<I> itemAt) {
        if (list == null || list.getChildCount() == 0) return;
        int position = list.getFirstVisiblePosition();
        if (position < 0 || position >= list.getCount()) return;
        int offset = list.getChildAt(0).getTop() - list.getPaddingTop();
        anchors.put(folder, new Anchor<>(itemAt.apply(position), position, offset));
        if (anchors.size() > LIMIT) anchors.remove(anchors.keySet().iterator().next());
    }

    void restore(K folder, AbsListView list, IntFunction<I> itemAt) {
        Anchor<I> anchor = anchors.get(folder);
        int count = list.getCount();
        if (anchor == null || count == 0) {
            list.setSelection(0);
            return;
        }
        if (anchor.position() < count && Objects.equals(anchor.item(), itemAt.apply(anchor.position()))) {
            list.setSelectionFromTop(anchor.position(), anchor.offset());
            return;
        }
        for (int i = 0; i < count; i++) {
            if (Objects.equals(anchor.item(), itemAt.apply(i))) {
                list.setSelectionFromTop(i, anchor.offset());
                return;
            }
        }
        list.setSelectionFromTop(Math.min(anchor.position(), count - 1), anchor.offset());
    }

    void clear() { anchors.clear(); }
}
