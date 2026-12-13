// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.input;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** The on-screen controller's dialogs: a dark AlertDialog, a column of parts for setView, a slider over named steps, a colour picker. */
class Sheet extends AlertDialog.Builder {
    Sheet(Context c) { super(c, android.R.style.Theme_DeviceDefault_Dialog_Alert); }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    /** A dialog's column: its parts top to bottom */
    static class Body extends LinearLayout {
        Body(Context c) {
            super(c);
            setOrientation(VERTICAL);
            int p = dp(c, 20);
            setPadding(p, dp(c, 8), p, 0);
        }

        <V extends View> V row(V v) { addView(v, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)); return v; }

        TextView note(CharSequence s) {
            TextView t = new TextView(getContext());
            t.setText(s);
            t.setTextSize(13);
            t.setAlpha(0.75f);
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(getContext(), 8);
            addView(t, lp);
            return t;
        }
    }

    /** A slider over named steps: its name and the step's name on one line, the track under them, the words for its two ends under the track */
    static LinearLayout slider(Context c, CharSequence label, String[] names, int index, String left, String right, IntConsumer onChange) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(c);
        TextView name = new TextView(c), value = new TextView(c);
        name.setText(label);
        name.setTextSize(15);
        value.setText(names[index]);
        value.setTextSize(15);
        value.setGravity(Gravity.END);
        top.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        top.addView(value, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(top);
        SeekBar bar = new SeekBar(c);
        bar.setMax(names.length - 1);
        bar.setProgress(index);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) { value.setText(names[v]); if (user) onChange.accept(v); }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        box.addView(bar);
        LinearLayout ends = new LinearLayout(c);
        TextView l = new TextView(c), r = new TextView(c);
        l.setText(left == null ? "" : left);
        r.setText(right == null ? "" : right);
        l.setTextSize(13); r.setTextSize(13);
        r.setGravity(Gravity.END);
        ends.addView(l, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        ends.addView(r, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        box.addView(ends);
        return box;
    }

    /** A question before something that cannot be undone: yes runs r, Cancel has the focus */
    static void confirmDanger(Activity a, String title, CharSequence message, String yes, Runnable r) {
        AlertDialog d = new Sheet(a).setTitle(title).setMessage(message)
                .setPositiveButton(yes, (x, w) -> r.run()).setNegativeButton("Cancel", null).create();
        d.setOnShowListener(x -> {
            Button b = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (b != null) b.setTextColor(0xFFFF6B5E);
            Button n = d.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (n != null) n.requestFocus();
        });
        d.show();
    }

    /** The swatches a control's own colour is picked from */
    static final String[] SWATCHES = {
            "#E5484D", "#F76B15", "#FFC53D", "#46A758", "#12A594", "#0090FF",
            "#3E63DD", "#8E4EC6", "#D6409F", "#8D8D8D", "#2B2B2B", "#F0F0F0",
    };

    /** A colour for one control: a swatch ("#RRGGBB"), or none (null: as the others) */
    static void pickColor(Context ctx, String title, String now, String none, Consumer<String> picked) {
        GridLayout grid = new GridLayout(ctx);
        grid.setColumnCount(6);
        int size = dp(ctx, 44), gap = dp(ctx, 6), pad = dp(ctx, 20);
        grid.setPadding(pad, dp(ctx, 12), pad, 0);
        AlertDialog[] d = new AlertDialog[1];
        for (String hex : SWATCHES) {
            View sw = new View(ctx);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(0xFF000000 | Integer.parseInt(hex.substring(1), 16));
            boolean cur = hex.equalsIgnoreCase(now);
            g.setStroke(dp(ctx, cur ? 3 : 1), cur ? 0xFFFFFFFF : 0x55FFFFFF);
            sw.setBackground(g);
            sw.setContentDescription(hex);
            sw.setOnClickListener(v -> { picked.accept(hex); if (d[0] != null) d[0].dismiss(); });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = size; lp.height = size;
            lp.setMargins(gap, gap, gap, gap);
            grid.addView(sw, lp);
        }
        d[0] = new Sheet(ctx).setTitle(title).setView(grid)
                .setNeutralButton(none, (x, w) -> picked.accept(null))
                .setNegativeButton("Cancel", null).show();
    }
}
