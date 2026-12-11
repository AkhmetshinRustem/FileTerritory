package org.fileterritory.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;

final class Appearance {
    record Palette(boolean light, int background, int foreground, int muted, int accent, int panel, int tile,
                   int atmosphere, Finish finish) {}

    enum Finish {
        CLASSIC(GradientDrawable.Orientation.TR_BL, .88f, .08f, 315, 8, 3),
        GLASS(GradientDrawable.Orientation.TL_BR, .16f, .05f, 340, 14, 3),
        DEEP(GradientDrawable.Orientation.TOP_BOTTOM, .52f, .02f, 290, 10, 5),
        VELVET(GradientDrawable.Orientation.BL_TR, .14f, .68f, 405, 16, 4),
        GLOW(GradientDrawable.Orientation.TR_BL, .88f, .12f, 365, 14, 4);

        final GradientDrawable.Orientation direction;
        final float glowX;
        final float glowY;
        final int glowRadius;
        final int cornerRadius;
        final int elevation;

        Finish(GradientDrawable.Orientation direction, float glowX, float glowY, int glowRadius,
               int cornerRadius, int elevation) {
            this.direction = direction;
            this.glowX = glowX;
            this.glowY = glowY;
            this.glowRadius = glowRadius;
            this.cornerRadius = cornerRadius;
            this.elevation = elevation;
        }
    }

    private static final int[] FAMILIES = {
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
        return Math.max(0, Math.min(themeCount() - 1,
                settings.getInt("palette_family", settings.contains("light") ? (settings.getBoolean("light", false) ? 9 : 0) : 6)));
    }

    static int themeCount() {
        return FAMILIES.length + ThemePresets.count();
    }

    static int themeName(int index) {
        return hasPreset(index) ? ThemePresets.get(index - FAMILIES.length).name() : FAMILIES[index];
    }

    static boolean hasPreset(int index) {
        return index >= FAMILIES.length;
    }

    static int accentChoice(SharedPreferences settings) {
        return accentChoice(settings, family(settings));
    }

    static int accentChoice(SharedPreferences settings, int family) {
        int fallback = !hasPreset(family) && !settings.contains("palette_family") && !settings.contains("light") ? 8 : -1;
        return Math.max(-1, Math.min(ACCENTS.length - 1, settings.getInt(accentKey(family), fallback)));
    }

    static String accentKey(int family) {
        return hasPreset(family) ? "preset_accent_" + family : "accent";
    }

    static Palette palette(Context context) {
        SharedPreferences settings = settings(context);
        return palette(family(settings), accentChoice(settings));
    }

    static boolean effects(Context context) {
        return settings(context).getBoolean("theme_effects", true);
    }

    static Palette palette(int family, int accent) {
        family = Math.max(0, Math.min(family, themeCount() - 1));
        if (hasPreset(family)) {
            var preset = ThemePresets.get(family - FAMILIES.length);
            boolean light = preset.light();
            int foreground = light ? 0xff1b2330 : 0xfff3f5fc;
            int muted = light ? 0xff465063 : 0xffbfc9da;
            int panel = blend(preset.background(), light ? 0xffffffff : 0xffc5cce8, light ? 74 : 6);
            int tile = blend(panel, preset.tint(), light ? 16 : 18);
            int highlight = accent < 0 ? preset.accent()
                    : (light ? LIGHT_ACCENTS : DARK_ACCENTS)[Math.min(accent, ACCENTS.length - 1)];
            return new Palette(light, preset.background(), foreground, muted, highlight, panel, tile,
                    preset.tint(), preset.finish());
        }
        Surface base = SURFACES[family];
        accent = accent < 0 ? base.accent() : Math.min(accent, ACCENTS.length - 1);
        boolean light = family == SURFACES.length - 1;
        int highlight = (light ? LIGHT_ACCENTS : DARK_ACCENTS)[accent];
        return new Palette(light, base.background(), base.foreground(), base.muted(), highlight,
                base.panel(), base.tile(), highlight, Finish.CLASSIC);
    }

    static GradientDrawable card(Context context, Palette palette, boolean effects) {
        Finish finish = palette.finish();
        int tint = blend(palette.panel(), palette.atmosphere(),
                finish == Finish.CLASSIC ? (palette.light() ? 5 : 6) : (palette.light() ? 16 : 14));
        GradientDrawable card = effects
                ? new GradientDrawable(finish == Finish.CLASSIC ? GradientDrawable.Orientation.TL_BR : finish.direction,
                        new int[]{tint, palette.panel()})
                : new GradientDrawable();
        if (!effects) card.setColor(palette.panel());
        card.setCornerRadius(UiControls.dp(context, finish.cornerRadius));
        card.setStroke(UiControls.dp(context, 1), blend(palette.panel(), palette.accent(), palette.light() ? 14 : 21));
        return card;
    }

    static void cardShadow(View view, Palette palette, boolean effects) {
        view.setElevation(effects ? UiControls.dp(view.getContext(), palette.finish().elevation) : 0);
        view.setOutlineAmbientShadowColor(0xff000000);
        view.setOutlineSpotShadowColor(palette.finish() == Finish.GLOW
                ? palette.atmosphere() : (palette.light() ? 0xff342b1d : 0xff000000));
    }

    static void backdrop(View view, Palette palette, boolean effects) {
        if (!effects) {
            view.setBackgroundColor(palette.background());
            return;
        }
        Finish finish = palette.finish();
        boolean classic = finish == Finish.CLASSIC;
        int tinted = blend(palette.background(), palette.atmosphere(),
                classic ? (palette.light() ? 6 : 9) : (palette.light() ? 24 : 22));
        GradientDrawable base = new GradientDrawable(finish.direction,
                new int[]{tinted, palette.background(), palette.background()});
        int opacity = classic ? (palette.light() ? 16 : 34)
                : (finish == Finish.GLOW ? (palette.light() ? 36 : 45) : 22);
        int glowColor = classic || finish == Finish.GLOW ? palette.accent() : palette.atmosphere();
        GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{(glowColor & 0xffffff) | (opacity << 24), classic ? 0 : glowColor & 0xffffff});
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientCenter(finish.glowX, finish.glowY);
        glow.setGradientRadius(UiControls.dp(view.getContext(), finish.glowRadius));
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
