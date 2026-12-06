package org.fileterritory.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.GridView;

final class AdaptiveFileGrid extends GridView {
    static final String COLUMN_SETTING = "grid_columns";
    private final SharedPreferences settings;
    private int applied = Integer.MIN_VALUE;

    AdaptiveFileGrid(Context context, int automaticWidth) {
        super(context);
        settings = context.getSharedPreferences("settings", 0);
        setColumnWidth(UiControls.dp(context, automaticWidth));
        setStretchMode(STRETCH_COLUMN_WIDTH);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int preferred = settings.getInt(COLUMN_SETTING, 0);
        int available = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        int columns = preferred == 0 ? AUTO_FIT : columnsFor(available, getHorizontalSpacing(),
                UiControls.dp(getContext(), 108), preferred);
        if (applied != columns) {
            applied = columns;
            setNumColumns(columns);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    static int columnsFor(int width, int spacing, int minimumCell, int preferred) {
        int fits = Math.max(1, (Math.max(0, width) + spacing) / (minimumCell + spacing));
        return Math.max(1, Math.min(fits, preferred));
    }
}
