package org.fileterritory.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;

final class Appearance {
    record Palette(boolean light, int background, int foreground, int muted, int accent, int panel, int tile) {}

    static final int[] FAMILIES = {
            R.string.palette_graphite, R.string.palette_ink, R.string.palette_slate,
            R.string.palette_forest, R.string.palette_plum, R.string.palette_ember,
            R.string.palette_ocean, R.string.palette_moss, R.string.palette_midnight, R.string.palette_paper
    };
    static final int[] ACCENTS = {
            R.string.accent_blue, R.string.accent_teal, R.string.accent_green,
            R.string.accent_amber, R.string.accent_orange, R.string.accent_rose,
            R.string.accent_lilac, R.string.accent_cyan, R.string.accent_lime, R.string.accent_gray
    };
    private record Surface(int background, int panel, int tile, int foreground, int muted, int accent) {}
    private static final Surface[] SURFACES = {
            new Surface(0xff111419, 0xff1b2028, 0xff252e3a, 0xfff0f3f9, 0xffb1bece, 0),
            new Surface(0xff050608, 0xff121315, 0xff202226, 0xfff0f1f3, 0xffb3b7c0, 9),
            new Surface(0xff131c25, 0xff202e3b, 0xff2c4051, 0xffeef6fc, 0xffb5cadd, 7),
            new Surface(0xff0d1b16, 0xff172a21, 0xff223e31, 0xffe9f6ef, 0xffacd0bf, 2),
            new Surface(0xff201426, 0xff2f2038, 0xff432b50, 0xfffaf0fb, 0xffd6badb, 6),
            new Surface(0xff211611, 0xff31221b, 0xff482f24, 0xfffff2e8, 0xffd9beac, 4),
            new Surface(0xff081a22, 0xff102c36, 0xff16404b, 0xffe8f8fa, 0xffa6ccd4, 1),
            new Surface(0xff1a1d11, 0xff292e20, 0xff39412b, 0xfff3f6e9, 0xffc5cdb0, 8),
            new Surface(0xff111028, 0xff221d40, 0xff302954, 0xfff4efff, 0xffc5bbdf, 5),
            new Surface(0xfff8f5ed, 0xfffffdf7, 0xffeee7d6, 0xff23221f, 0xff5b5549, 3)
    };
    private static final int[] DARK_ACCENTS = {
            0xff92baff, 0xff70dfca, 0xff9be2aa, 0xfff6d38a, 0xffffac83,
            0xfff9a6c5, 0xffceb5ff, 0xff86d9f5, 0xffc4e481, 0xffc3cbd8
    };
    private static final int[] LIGHT_ACCENTS = {
            0xff18498c, 0xff005b4c, 0xff20552f, 0xff624300, 0xff873910,
            0xff812343, 0xff56328a, 0xff005469, 0xff415500, 0xff424d5c
    };

    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("settings", 0);
    }

    static int family(SharedPreferences settings) {
        return Math.max(0, Math.min(SURFACES.length - 1,
                settings.getInt("palette_family", settings.contains("light") ? (settings.getBoolean("light", false) ? 9 : 0) : 6)));
    }

    static int accentChoice(SharedPreferences settings) {
        return Math.max(-1, Math.min(ACCENTS.length - 1, settings.getInt("accent", !settings.contains("palette_family") && !settings.contains("light") ? 8 : -1)));
    }

    static Palette palette(Context context) {
        SharedPreferences settings = settings(context);
        return palette(family(settings), accentChoice(settings));
    }

    static boolean effects(Context context) {
        return settings(context).getBoolean("theme_effects", true);
    }

    static Palette palette(int family, int accent) {
        family = Math.max(0, Math.min(family, SURFACES.length - 1));
        Surface base = SURFACES[family];
        accent = accent < 0 ? base.accent() : Math.min(accent, ACCENTS.length - 1);
        boolean light = family == SURFACES.length - 1;
        int highlight = (light ? LIGHT_ACCENTS : DARK_ACCENTS)[accent];
        return new Palette(light, base.background(), base.foreground(), base.muted(), highlight, base.panel(), base.tile());
    }

    static GradientDrawable card(Context context, Palette palette, boolean effects) {
        GradientDrawable card = effects
                ? new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{blend(palette.panel(), palette.accent(), palette.light() ? 5 : 6), palette.panel()})
                : new GradientDrawable();
        if (!effects) card.setColor(palette.panel());
        card.setCornerRadius(UiControls.dp(context, 8));
        card.setStroke(UiControls.dp(context, 1), blend(palette.panel(), palette.accent(), palette.light() ? 14 : 21));
        return card;
    }

    static void backdrop(android.view.View view, Palette palette, boolean effects) {
        if (!effects) {
            view.setBackgroundColor(palette.background());
            return;
        }
        int tinted = blend(palette.background(), palette.accent(), palette.light() ? 6 : 9);
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TR_BL,
                new int[]{tinted, palette.background(), palette.background()});
        GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{(palette.accent() & 0xffffff) | (palette.light() ? 0x10000000 : 0x22000000), 0});
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientCenter(.88f, .08f);
        glow.setGradientRadius(UiControls.dp(view.getContext(), 315));
        view.setBackground(new LayerDrawable(new android.graphics.drawable.Drawable[]{base, glow}));
    }

    static int blend(int base, int tint, int percent) {
        int color = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = (base >> shift) & 255;
            int b = (tint >> shift) & 255;
            color |= ((a * (100 - percent) + b * percent + 50) / 100) << shift;
        }
        return color;
    }

    private Appearance() {}
}
