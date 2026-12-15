// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/**
 * User-selected appearance. The framework activities are not AppCompat, so an explicit
 * light/dark choice is applied by overriding the activity configuration in
 * {@link #wrap(Context)}; resource qualifiers and {@code getColor()} then agree.
 */
final class ThemePrefs {
    static final int SYSTEM = 0;
    static final int LIGHT = 1;
    static final int DARK = 2;

    private static final String PREFS = "panel";
    private static final String KEY = "ui_mode";

    private ThemePrefs() {
    }

    static int mode(Context context) {
        return prefs(context).getInt(KEY, SYSTEM);
    }

    static void setMode(Context context, int mode) {
        prefs(context).edit().putInt(KEY, mode).apply();
    }

    static boolean isDark(Context context) {
        int night = wrap(context).getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    static Context wrap(Context base) {
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        int night;
        switch (mode(base)) {
            case LIGHT:
                night = Configuration.UI_MODE_NIGHT_NO;
                break;
            case DARK:
                night = Configuration.UI_MODE_NIGHT_YES;
                break;
            default:
                night = configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK;
                break;
        }
        configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night;
        return base.createConfigurationContext(configuration);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
