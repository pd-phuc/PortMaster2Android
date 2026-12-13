// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.app.Activity;
import android.app.AlertDialog;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** The menu behind the on-screen menu button: touch-control settings, layout editing and quitting the game. */
final class PadMenu {
    private PadMenu() {}

    interface Host {
        void onMenuClosed();

        void onQuit();
    }

    static void show(Activity activity, VirtualPad pad, Host host) {
        VirtualPad.Settings settings = pad.settings();
        // Two columns, to fit a landscape screen without scrolling: switches on the left, sliders and actions on the
        // right.
        LinearLayout columns = new LinearLayout(activity);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        int padding = dp(activity, 20);
        columns.setPadding(padding, dp(activity, 4), padding, dp(activity, 4));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout right = new LinearLayout(activity);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(activity, 24), 0, 0, 0);
        columns.addView(list, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        columns.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        AlertDialog[] dialog = new AlertDialog[1];
        addSwitch(list, "Show touch controls", settings.enabled(), on -> {
            settings.put("enabled", on);
            pad.reload();
            if (on) pad.setPadShown(true);
        });
        addSwitch(list, "Hide when a controller is used", settings.autoHide(), on -> settings.put("auto_hide", on));
        addSwitch(list, "Vibrate on press", settings.vibrate(), on -> settings.put("vibrate", on));
        addSwitch(list, "Analog stick instead of d-pad", settings.stick(), on -> {
            settings.put("left_stick", on);
            pad.reload();
        });
        addSlider(right, "Opacity", 10, 100, Math.round(settings.opacity() * 100), v -> {
            settings.put("opacity", v / 100f);
            pad.reload();
        });
        addSlider(right, "Size", 60, 160, Math.round(settings.scale() * 100), v -> {
            settings.put("scale", v / 100f);
            pad.reload();
        });
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(activity, 12), 0, 0);
        addButton(row, "Edit layout", () -> {
            pad.setEditing(true);
            dialog[0].dismiss();
        });
        addButton(row, "Reset layout", pad::resetLayout);
        right.addView(row);
        // Quitting gets a row of its own, away from the layout buttons.
        row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addButton(row, "Quit game", () -> {
            dialog[0].dismiss();
            host.onQuit();
        });
        right.addView(row);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(columns);
        dialog[0] = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Touch controls")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .setOnDismissListener(d -> host.onMenuClosed())
                .create();
        dialog[0].show();
        // Wide enough for the two columns.
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        dialog[0].getWindow().setLayout(Math.round(width * 0.62f), android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private interface BoolSetter {
        void set(boolean value);
    }

    private interface IntSetter {
        void set(int value);
    }

    /** A row with a label and an ON/OFF pill; tapping the row flips it. Plain views, so it looks the same on every
     * Android version and skin. */
    private static void addSwitch(LinearLayout list, String label, boolean value, BoolSetter setter) {
        android.content.Context ctx = list.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 10), 0, dp(ctx, 10));
        TextView text = new TextView(ctx);
        text.setText(label);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setTextColor(0xFFFFFFFF);
        row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView pill = new TextView(ctx);
        pill.setGravity(Gravity.CENTER);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pill.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pill.setPadding(dp(ctx, 14), dp(ctx, 4), dp(ctx, 14), dp(ctx, 4));
        pill.setMinWidth(dp(ctx, 56));
        boolean[] on = {value};
        Runnable paint = () -> {
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(ctx, 14));
            bg.setColor(on[0] ? 0xFFFFC107 : 0x00000000);
            bg.setStroke(dp(ctx, 2), on[0] ? 0xFFFFC107 : 0xFF8A8A8A);
            pill.setBackground(bg);
            pill.setText(on[0] ? "ON" : "OFF");
            pill.setTextColor(on[0] ? 0xFF000000 : 0xFFBDBDBD);
        };
        paint.run();
        row.addView(pill);
        row.setOnClickListener(v -> {
            on[0] = !on[0];
            paint.run();
            setter.set(on[0]);
        });
        list.addView(row);
    }

    private static void addSlider(LinearLayout list, String label, int min, int max, int value, IntSetter setter) {
        TextView title = new TextView(list.getContext());
        title.setText(label);
        title.setPadding(0, dp(list.getContext(), 8), 0, 0);
        list.addView(title);
        SeekBar bar = new SeekBar(list.getContext());
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                if (fromUser) setter.set(progress + min);
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {}

            @Override
            public void onStopTrackingTouch(SeekBar b) {}
        });
        list.addView(bar);
    }

    private static void addButton(LinearLayout row, String label, Runnable action) {
        Button b = new Button(row.getContext());
        b.setText(label);
        b.setOnClickListener((View v) -> action.run());
        row.addView(b);
    }

    private static int dp(android.content.Context context, int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }
}
