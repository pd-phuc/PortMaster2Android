// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.app.Activity;
import android.app.AlertDialog;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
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
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(activity, 20);
        list.setPadding(padding, dp(activity, 8), padding, dp(activity, 8));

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
        addSlider(list, "Opacity", 10, 100, Math.round(settings.opacity() * 100), v -> {
            settings.put("opacity", v / 100f);
            pad.reload();
        });
        addSlider(list, "Size", 60, 160, Math.round(settings.scale() * 100), v -> {
            settings.put("scale", v / 100f);
            pad.reload();
        });
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER);
        addButton(row, "Edit layout", () -> {
            pad.setEditing(true);
            dialog[0].dismiss();
        });
        addButton(row, "Reset layout", pad::resetLayout);
        addButton(row, "Quit game", () -> {
            dialog[0].dismiss();
            host.onQuit();
        });
        list.addView(row);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        dialog[0] = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Touch controls")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .setOnDismissListener(d -> host.onMenuClosed())
                .create();
        dialog[0].show();
    }

    private interface BoolSetter {
        void set(boolean value);
    }

    private interface IntSetter {
        void set(int value);
    }

    private static void addSwitch(LinearLayout list, String label, boolean value, BoolSetter setter) {
        Switch s = new Switch(list.getContext());
        s.setText(label);
        s.setChecked(value);
        s.setPadding(0, dp(list.getContext(), 6), 0, dp(list.getContext(), 6));
        s.setOnCheckedChangeListener((CompoundButton b, boolean on) -> setter.set(on));
        list.addView(s);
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
