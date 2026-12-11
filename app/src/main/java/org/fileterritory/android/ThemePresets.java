package org.fileterritory.android;

import static org.fileterritory.android.Appearance.Finish.*;

final class ThemePresets {
    record Preset(int name, boolean light, int background, int tint, int accent, Appearance.Finish finish) {}

    // Append new entries to keep the saved indices of previous themes stable.
    private static final Preset[] PRESETS = {
            new Preset(R.string.theme_aurora_glass, false, 0xff0b151d, 0xff507bc7, 0xff78efca, GLOW),
            new Preset(R.string.theme_abyssal_blue, false, 0xff080f22, 0xff204cb7, 0xff95bdff, DEEP),
            new Preset(R.string.theme_blue_hour, false, 0xff14162b, 0xff514685, 0xffaab9ff, VELVET),
            new Preset(R.string.theme_lagoon_signal, false, 0xff081d22, 0xff167781, 0xff7be5ed, GLASS),
            new Preset(R.string.theme_glacier_night, false, 0xff111c25, 0xff325780, 0xffb2e5ff, GLASS),
            new Preset(R.string.theme_petrol_silk, false, 0xff0a1b1b, 0xff315c49, 0xff89dfc5, VELVET),
            new Preset(R.string.theme_kelp_forest, false, 0xff0e1a17, 0xff145d4e, 0xffa3e396, DEEP),
            new Preset(R.string.theme_jade_eclipse, false, 0xff071611, 0xff317151, 0xff86ffc5, GLOW),
            new Preset(R.string.theme_pine_nebula, false, 0xff111a17, 0xff234e43, 0xff9fdeda, GLASS),
            new Preset(R.string.theme_fern_flint, false, 0xff191a15, 0xff58683b, 0xffd3eb9e, VELVET),
            new Preset(R.string.theme_gilded_onyx, false, 0xff100f10, 0xff625025, 0xffffe096, DEEP),
            new Preset(R.string.theme_amber_circuit, false, 0xff18150c, 0xff77572d, 0xffffc772, GLOW),
            new Preset(R.string.theme_copper_dusk, false, 0xff201511, 0xff7b4d40, 0xffffc1a1, VELVET),
            new Preset(R.string.theme_terracotta_night, false, 0xff241714, 0xff793d41, 0xffffab98, GLASS),
            new Preset(R.string.theme_saffron_smoke, false, 0xff1b1712, 0xff736039, 0xfff3d49d, GLASS),
            new Preset(R.string.theme_solar_flare, false, 0xff211611, 0xffa44132, 0xffffb68b, GLOW),
            new Preset(R.string.theme_ember_forge, false, 0xff180f13, 0xff692735, 0xffffacaf, DEEP),
            new Preset(R.string.theme_garnet_glass, false, 0xff240f19, 0xff762e54, 0xffffacc8, GLASS),
            new Preset(R.string.theme_black_cherry, false, 0xff180d19, 0xff4d254f, 0xfff2a2d0, VELVET),
            new Preset(R.string.theme_rose_quartz_noir, false, 0xff211722, 0xff64436c, 0xffffc0da, GLASS),
            new Preset(R.string.theme_magenta_pulse, false, 0xff1d1024, 0xff772d82, 0xffffaef2, GLOW),
            new Preset(R.string.theme_mulberry_ink, false, 0xff1c1023, 0xff563b74, 0xffdeb1ff, DEEP),
            new Preset(R.string.theme_amethyst_vault, false, 0xff140f27, 0xff452a88, 0xffc9acff, DEEP),
            new Preset(R.string.theme_iris_velvet, false, 0xff18172b, 0xff4a418f, 0xffd2c7ff, VELVET),
            new Preset(R.string.theme_lilac_haze, false, 0xff20192b, 0xff594f83, 0xffead1ff, GLASS),
            new Preset(R.string.theme_violet_current, false, 0xff17132c, 0xff533ba9, 0xffd5b4ff, GLOW),
            new Preset(R.string.theme_ultraviolet, false, 0xff0e0d2a, 0xff2c39ae, 0xffc3baff, GLOW),
            new Preset(R.string.theme_indigo_pearl, false, 0xff141a31, 0xff435481, 0xffcad3ff, VELVET),
            new Preset(R.string.theme_cobalt_studio, false, 0xff111b2b, 0xff2a60a3, 0xff8bd5ff, GLASS),
            new Preset(R.string.theme_carbon_ice, false, 0xff101419, 0xff424a5b, 0xffc9ddff, DEEP),
            new Preset(R.string.theme_titanium, false, 0xff191d21, 0xff4b5c6a, 0xffd2dfe6, VELVET),
            new Preset(R.string.theme_moonstone, false, 0xff161a20, 0xff46566e, 0xffbdcee9, GLASS),
            new Preset(R.string.theme_obsidian_mint, false, 0xff090e11, 0xff1a5e52, 0xffa2f4d8, GLOW),
            new Preset(R.string.theme_night_orchid, false, 0xff140c1b, 0xff66295c, 0xfff4acfa, GLOW),
            new Preset(R.string.theme_plasma_reef, false, 0xff121126, 0xff30477c, 0xff7ff3e6, GLOW),
            new Preset(R.string.theme_desert_afterglow, false, 0xff221a19, 0xff72404e, 0xffffd3a4, VELVET),
            new Preset(R.string.theme_cocoa_brass, false, 0xff1c1512, 0xff655338, 0xffeed3a7, DEEP),
            new Preset(R.string.theme_olive_foundry, false, 0xff1a1b12, 0xff596036, 0xffdce8a9, DEEP),
            new Preset(R.string.theme_wine_velvet, false, 0xff261620, 0xff652f50, 0xfff9b7d2, VELVET),
            new Preset(R.string.theme_rainy_harbor, false, 0xff101d26, 0xff375565, 0xff9fe2dc, GLASS),
            new Preset(R.string.theme_porcelain, true, 0xfff5f5f2, 0xffa6b9d0, 0xff234c68, GLASS),
            new Preset(R.string.theme_alpine_fog, true, 0xffeff4f8, 0xffb3c5db, 0xff284e7a, VELVET),
            new Preset(R.string.theme_sea_salt, true, 0xffeef7f6, 0xffa1d8cf, 0xff005e54, GLOW),
            new Preset(R.string.theme_sage_linen, true, 0xfff3f5e9, 0xffb4ca9c, 0xff32552d, VELVET),
            new Preset(R.string.theme_apricot_silk, true, 0xfffff1e7, 0xfff6bda3, 0xff843c24, GLASS),
            new Preset(R.string.theme_honey_paper, true, 0xfffbf3dc, 0xffe7cd8b, 0xff6c4800, VELVET),
            new Preset(R.string.theme_petal_milk, true, 0xfffff0f5, 0xffecbad2, 0xff852b56, GLOW),
            new Preset(R.string.theme_lavender_porcelain, true, 0xfff5effc, 0xffccb7e8, 0xff603e89, GLASS),
            new Preset(R.string.theme_cloud_violet, true, 0xfff0f1fc, 0xffb9c2ec, 0xff4b4b8a, GLOW),
            new Preset(R.string.theme_silver_birch, true, 0xfff1f3f4, 0xffbfc9cc, 0xff3c5260, VELVET),
    };

    static Preset get(int index) {
        return PRESETS[index];
    }

    static int count() {
        return PRESETS.length;
    }

    private ThemePresets() {}
}
