package ir.motioncam;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared Obsidian/Light native UI design system for MainActivity and PanelActivity. */
final class UiKit {
    static final int ROLE_SECONDARY = 0;
    static final int ROLE_PRIMARY = 1;
    static final int ROLE_DANGER = 2;
    static final int ROLE_GHOST = 3;

    final Context context;
    final boolean dark;
    final int bg;
    final int surface;
    final int surfaceAlt;
    final int border;
    final int borderStrong;
    final int ink;
    final int muted;
    final int accent;
    final int accentInk;
    final int accentSoft;
    final int success;
    final int warning;
    final int danger;
    final int dangerSoft;

    UiKit(Context context, boolean dark) {
        this.context = context;
        this.dark = dark;
        this.bg = Color.parseColor(dark ? "#090E16" : "#F4F7FA");
        this.surface = Color.parseColor(dark ? "#101824" : "#FFFFFF");
        this.surfaceAlt = Color.parseColor(dark ? "#152030" : "#EEF3F8");
        this.border = Color.parseColor(dark ? "#1E2E42" : "#D7E1EC");
        this.borderStrong = Color.parseColor(dark ? "#2B4059" : "#BECCE0");
        this.ink = Color.parseColor(dark ? "#EEF4FA" : "#0F172A");
        this.muted = Color.parseColor(dark ? "#8FA3B8" : "#4B5D73");
        this.accent = Color.parseColor(dark ? "#2DD4BF" : "#0F766E");
        this.accentInk = Color.parseColor(dark ? "#05221E" : "#FFFFFF");
        this.accentSoft = dark ? 0x1F2DD4BF : 0x1A0F766E;
        this.success = Color.parseColor(dark ? "#22C55E" : "#16A34A");
        this.warning = Color.parseColor(dark ? "#F59E0B" : "#D97706");
        this.danger = Color.parseColor(dark ? "#EF4444" : "#DC2626");
        this.dangerSoft = dark ? 0x24EF4444 : 0x18DC2626;
    }

    int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    void styleWindow(Activity activity, View root) {
        activity.setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        root.setBackgroundColor(bg);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        activity.getWindow().setStatusBarColor(bg);
        activity.getWindow().setNavigationBarColor(surface);
        if (Build.VERSION.SDK_INT >= 26) {
            activity.getWindow().getDecorView().setSystemUiVisibility(
                    dark ? 0 : (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        } else if (!dark) {
            activity.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    GradientDrawable roundedBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = column();
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        c.setBackground(roundedBg(surface, border, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(c, lp);
        if (title != null && !title.isEmpty()) {
            TextView heading = text(c, title, 16, true, ink);
            LinearLayout.LayoutParams hlp = (LinearLayout.LayoutParams) heading.getLayoutParams();
            hlp.bottomMargin = dp(8);
            heading.setLayoutParams(hlp);
        }
        return c;
    }

    View divider(LinearLayout parent) {
        View line = new View(context);
        line.setBackgroundColor(border);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        parent.addView(line, lp);
        return line;
    }

    TextView text(LinearLayout parent, String content, int sizeSp, boolean bold, int color) {
        TextView tv = new TextView(context);
        tv.setText(content);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        tv.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(4);
        parent.addView(tv, lp);
        return tv;
    }

    TextView kicker(LinearLayout parent, String content) {
        return text(parent, content, 12, true, accent);
    }

    LinearLayout statusBanner(LinearLayout parent, String labelText, int tintColor, int fillColor) {
        LinearLayout box = row();
        box.setPadding(dp(14), dp(11), dp(14), dp(11));
        box.setBackground(roundedBg(fillColor, tintColor, 12));
        View dot = new View(context);
        dot.setBackground(roundedBg(tintColor, 0, 5));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dlp.setMarginEnd(dp(10));
        box.addView(dot, dlp);

        TextView tv = new TextView(context);
        tv.setText(labelText);
        tv.setTextSize(14);
        tv.setTextColor(ink);
        tv.setTypeface(null, Typeface.BOLD);
        box.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.bottomMargin = dp(10);
        parent.addView(box, blp);
        return box;
    }

    LinearLayout metricStrip(LinearLayout parent, String[] titles, String[] values) {
        LinearLayout strip = row();
        strip.setBackground(roundedBg(surfaceAlt, border, 12));
        strip.setPadding(dp(6), dp(10), dp(6), dp(10));
        for (int i = 0; i < titles.length; i++) {
            if (i > 0) {
                View sep = new View(context);
                sep.setBackgroundColor(border);
                strip.addView(sep, new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(32)));
            }
            LinearLayout cell = column();
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(6), 0, dp(6), 0);
            TextView lbl = new TextView(context);
            lbl.setText(titles[i]);
            lbl.setTextSize(11);
            lbl.setTextColor(muted);
            lbl.setGravity(Gravity.CENTER);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            TextView val = new TextView(context);
            val.setText(values[i]);
            val.setTextSize(15);
            val.setTextColor(ink);
            val.setTypeface(null, Typeface.BOLD);
            val.setGravity(Gravity.CENTER);
            val.setSingleLine(true);
            val.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(lbl);
            cell.addView(val);
            strip.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(strip, lp);
        return strip;
    }

    EditText input(LinearLayout parent, String hint, String initial, boolean password) {
        EditText edit = new EditText(context);
        edit.setTextColor(ink);
        edit.setHintTextColor(muted);
        edit.setHint(hint);
        edit.setText(initial);
        edit.setTextSize(14);
        edit.setTextDirection(View.TEXT_DIRECTION_LTR);
        edit.setPadding(dp(14), dp(11), dp(14), dp(11));
        edit.setMinHeight(dp(46));
        if (password) {
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        edit.setBackground(roundedBg(surfaceAlt, border, 11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        parent.addView(edit, lp);
        return edit;
    }

    Button button(LinearLayout parent, String title, int role, Runnable onClick) {
        Button b = new Button(context);
        b.setText(title);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(null, Typeface.BOLD);
        b.setStateListAnimator(null);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinHeight(dp(46));
        b.setMinimumHeight(dp(46));
        styleButton(b, role);
        b.setPadding(dp(16), dp(10), dp(16), dp(10));
        b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        parent.addView(b, lp);
        return b;
    }

    Button rowButton(LinearLayout rowParent, String title, int role, Runnable onClick) {
        Button b = button(rowParent, title, role, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        b.setLayoutParams(lp);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    Button compactButton(LinearLayout parent, String title, int role, Runnable onClick) {
        Button b = new Button(context);
        b.setText(title);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTypeface(null, Typeface.BOLD);
        b.setStateListAnimator(null);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        styleButton(b, role);
        b.setOnClickListener(v -> onClick.run());
        parent.addView(b);
        return b;
    }

    void styleButton(Button b, int role) {
        int bgColor;
        int textColor;
        int strokeColor;
        if (role == ROLE_PRIMARY) {
            bgColor = accent;
            textColor = accentInk;
            strokeColor = accent;
        } else if (role == ROLE_DANGER) {
            bgColor = dangerSoft;
            textColor = danger;
            strokeColor = danger;
        } else if (role == ROLE_GHOST) {
            bgColor = Color.TRANSPARENT;
            textColor = muted;
            strokeColor = border;
        } else {
            bgColor = surfaceAlt;
            textColor = ink;
            strokeColor = borderStrong;
        }
        GradientDrawable shape = roundedBg(bgColor, strokeColor, 11);
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(dark ? 0x26FFFFFF : 0x1A000000), shape, null);
        b.setBackground(ripple);
        b.setTextColor(textColor);
    }

    LinearLayout segmentedTabs(LinearLayout parent, String[] labels, int activeIndex, IntConsumer onSelect) {
        LinearLayout bar = row();
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(roundedBg(surface, border, 12));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button tab = new Button(context);
            tab.setText(labels[i]);
            tab.setAllCaps(false);
            tab.setTextSize(12);
            tab.setSingleLine(true);
            tab.setEllipsize(TextUtils.TruncateAt.END);
            tab.setStateListAnimator(null);
            tab.setMinWidth(0);
            tab.setMinimumWidth(0);
            tab.setPadding(dp(6), 0, dp(6), 0);
            boolean active = (i == activeIndex);
            tab.setBackground(roundedBg(active ? accentSoft : Color.TRANSPARENT, 0, 9));
            tab.setTextColor(active ? accent : muted);
            tab.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            tab.setOnClickListener(v -> onSelect.accept(idx));
            bar.addView(tab, new LinearLayout.LayoutParams(0, dp(40), 1f));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(14);
        parent.addView(bar, lp);
        return bar;
    }

    interface IntConsumer {
        void accept(int value);
    }
}
