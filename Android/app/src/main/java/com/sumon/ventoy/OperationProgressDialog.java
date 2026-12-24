package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Standalone UI preview; does not start or simulate disk operations. */
public final class OperationProgressDialog {
    private OperationProgressDialog() {}

    public static void show(Activity activity, boolean update) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);

        TextView status = new TextView(activity);
        status.setText("Waiting for operation engine");
        content.addView(status);

        ProgressBar progress = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(false);
        progress.setMax(100);
        progress.setProgress(0);
        content.addView(progress, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView percentage = new TextView(activity);
        percentage.setText("0%");
        content.addView(percentage);

        TextView notice = new TextView(activity);
        notice.setText("Preview only. No operation has started. No data is being written.");
        content.addView(notice);

        new AlertDialog.Builder(activity)
                .setTitle(update ? "Update progress" : "Installation progress")
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }
}
