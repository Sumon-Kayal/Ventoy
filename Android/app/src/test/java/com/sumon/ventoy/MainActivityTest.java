package com.sumon.ventoy;

import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MainActivityTest {
    private Button findButton(View root, String label) {
        if (root instanceof Button && label.contentEquals(((Button) root).getText()))
            return (Button) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButton(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void assertEnabled(MainActivity activity, int resource, boolean enabled) {
        Button button = findButton(activity.getWindow().getDecorView(), activity.getString(resource));
        assertNotNull(activity.getString(resource), button);
        assertEquals(activity.getString(resource), enabled, button.isEnabled());
    }

    @Test public void emptyUsbListKeepsInspectionAndPreviewsDisabled() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            assertEnabled(activity, R.string.refresh_devices, true);
            assertEnabled(activity, R.string.inspect_device, false);
            assertEnabled(activity, R.string.install_options_title, false);
            assertEnabled(activity, R.string.confirm_install_title, false);
            findButton(activity.getWindow().getDecorView(),
                    activity.getString(R.string.refresh_devices)).performClick();
            assertEnabled(activity, R.string.inspect_device, false);
            assertEnabled(activity, R.string.install_options_title, false);
            assertEnabled(activity, R.string.confirm_install_title, false);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void publicDiskWritingControlsRemainDisabled() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            assertEnabled(activity, R.string.install_unavailable, false);
            assertEnabled(activity, R.string.update_unavailable, false);
        } finally {
            controller.pause().stop().destroy();
        }
    }
}
