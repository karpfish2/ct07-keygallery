package io.github.keygallery;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки: цвет темы, тёмная тема, размер шрифта, интервал слайд-шоу, порядок сортировки. */
final class Store {
    static final float[] FONT = {0.88f, 1f, 1.12f, 1.25f};
    static final String[] FONT_NAMES = {"Мелкий", "Обычный", "Крупный", "Огромный"};
    static final int[] SLIDE = {2, 3, 5, 8, 15};

    private final SharedPreferences p;
    int seed, font, slide;
    boolean dark, oldFirst;

    Store(Context c) {
        p = c.getSharedPreferences("prefs", Context.MODE_PRIVATE);
        seed = clamp(p.getInt("seed", ThemeColors.defaultSeed(c, 0)), ThemeColors.SEEDS.length);
        font = clamp(p.getInt("font", 1), FONT.length);
        slide = clamp(p.getInt("slide", 2), SLIDE.length);
        dark = p.getBoolean("dark", true);
        oldFirst = p.getBoolean("oldFirst", false);
    }

    private static int clamp(int v, int n) {
        return v < 0 || v >= n ? 0 : v;
    }

    void save() {
        p.edit().putInt("seed", seed).putInt("font", font).putInt("slide", slide)
                .putBoolean("dark", dark).putBoolean("oldFirst", oldFirst).apply();
    }
}
