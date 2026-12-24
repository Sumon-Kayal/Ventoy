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
        warning.setText(R.string.install_preview_warning);
        content.addView(warning);
        TextView heading = new TextView(activity);
        heading.setText(R.string.partition_style);
        content.addView(heading);
        RadioGroup styles = new RadioGroup(activity);
        styles.setOrientation(RadioGroup.VERTICAL);
        RadioButton mbr = new RadioButton(activity);
        mbr.setId(View.generateViewId());
        mbr.setText(R.string.partition_mbr);
        styles.addView(mbr);
        RadioButton gpt = new RadioButton(activity);
        gpt.setId(View.generateViewId());
        gpt.setText(R.string.partition_gpt);
        styles.addView(gpt);
        styles.check(mbr.getId());
        content.addView(styles);
        CheckBox secureBoot = new CheckBox(activity);
        secureBoot.setText(R.string.secure_boot_support);
        secureBoot.setChecked(true);
        content.addView(secureBoot);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.install_options_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.install_action_unavailable, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }
}
