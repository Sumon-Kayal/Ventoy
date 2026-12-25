package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/** Stores and applies the user's theme preference through MainActivity. */
public final class SettingsDialog {
    private static final String PREFS = "ventoy_settings";
    private static final String THEME = "theme";
    private static final String[] VALUES = {"system", "light", "dark"};

    private SettingsDialog() {}

    public static String getThemePreference(Context context) {
        String value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(THEME, "system");
        return "light".equals(value) || "dark".equals(value) ? value : "system";
    }

    public static Context themedContext(Context context) {
        String theme = getThemePreference(context);
        if (!"light".equals(theme) && !"dark".equals(theme)) return context;
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | ("dark".equals(theme) ? Configuration.UI_MODE_NIGHT_YES
                : Configuration.UI_MODE_NIGHT_NO);
        return context.createConfigurationContext(configuration);
    }

    public static void show(Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String current = getThemePreference(activity);
        int selected = "light".equals(current) ? 1 : "dark".equals(current) ? 2 : 0;
        int[] pending = {selected};
        new AlertDialog.Builder(activity)
                .setTitle(R.string.appearance)
                .setSingleChoiceItems(new String[]{activity.getString(R.string.theme_system),
                        activity.getString(R.string.theme_light),
                        activity.getString(R.string.theme_dark)},
                        selected, (dialog, which) -> pending[0] = which)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String value = VALUES[pending[0]];
                    if (!value.equals(current) && !activity.isFinishing()
                            && !activity.isDestroyed()) {
                        prefs.edit().putString(THEME, value).apply();
                        activity.recreate();
                    }
                })
                .show();
    }
}
