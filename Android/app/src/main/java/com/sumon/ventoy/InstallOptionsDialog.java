package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.CheckBox;
import android.widget.TextView;
import android.view.View;
import android.widget.ScrollView;

/** Configuration preview only; deliberately exposes no disk-writing callback. */
public final class InstallOptionsDialog {
    private InstallOptionsDialog() {}

    public static void show(Activity activity) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView warning = new TextView(activity);
        warning.setText("Preview only. Installing Ventoy will erase data on the selected USB drive. Installation is not available in this build.");
        content.addView(warning);
        TextView heading = new TextView(activity);
        heading.setText("Partition style");
        content.addView(heading);
        RadioGroup styles = new RadioGroup(activity);
        styles.setOrientation(RadioGroup.VERTICAL);
        RadioButton mbr = new RadioButton(activity);
        mbr.setId(View.generateViewId());
        mbr.setText("MBR");
        styles.addView(mbr);
        RadioButton gpt = new RadioButton(activity);
        gpt.setId(View.generateViewId());
        gpt.setText("GPT");
        styles.addView(gpt);
        styles.check(mbr.getId());
        content.addView(styles);
        CheckBox secureBoot = new CheckBox(activity);
        secureBoot.setText("Secure Boot support");
        secureBoot.setChecked(true);
        content.addView(secureBoot);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Installation options (preview)")
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Install unavailable", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }
}
