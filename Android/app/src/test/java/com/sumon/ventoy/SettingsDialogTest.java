package com.sumon.ventoy;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class SettingsDialogTest {
    private Context context;
    private SharedPreferences prefs;

    @Before public void resetPreferences() {
        context = RuntimeEnvironment.getApplication();
        prefs = context.getSharedPreferences("ventoy_settings", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
    }

    @Test public void defaultsToSystemTheme() {
        assertEquals("system", SettingsDialog.getThemePreference(context));
        assertSame(context, SettingsDialog.themedContext(context));
    }

    @Test public void invalidPreferenceFallsBackToSystem() {
        prefs.edit().putString("theme", "unknown").commit();
        assertEquals("system", SettingsDialog.getThemePreference(context));
        assertSame(context, SettingsDialog.themedContext(context));
    }

    @Test public void lightPreferenceOverridesNightMode() {
        prefs.edit().putString("theme", "light").commit();
        assertEquals("light", SettingsDialog.getThemePreference(context));
        assertEquals(Configuration.UI_MODE_NIGHT_NO,
                SettingsDialog.themedContext(context).getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK);
    }

    @Test public void darkPreferenceOverridesNightMode() {
        prefs.edit().putString("theme", "dark").commit();
        assertEquals("dark", SettingsDialog.getThemePreference(context));
        assertEquals(Configuration.UI_MODE_NIGHT_YES,
                SettingsDialog.themedContext(context).getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK);
    }
}
