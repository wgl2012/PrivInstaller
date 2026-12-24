package com.privinstaller.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Miuix (HyperOS) 风格配色与控件工厂：浅灰底、白色大圆角卡片、蓝色主色、胶囊按钮。 */
final class Ui {

    static final int BG = 0xFFF6F7F9;
    static final int CARD = 0xFFFFFFFF;
    static final int PRIMARY = 0xFF3482FF;
    static final int BLUE_SOFT = 0xFFE8F1FF;
    static final int TEXT = 0xFF17181C;
    static final int TEXT2 = 0xFF8A909E;
    static final int DIVIDER = 0xFFECEDF1;
    static final int GREEN = 0xFF20A854;
    static final int GREEN_SOFT = 0xFFE6F7EC;
    static final int RED = 0xFFE5484D;
    static final int RED_SOFT = 0xFFFFE9E7;
    static final int CHIP_BG = 0xFFEEF0F4;
    static final int RIPPLE = 0x1F3482FF;
    static final int RIPPLE_LIGHT = 0x33FFFFFF;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable solid(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static Drawable ripple(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    /** 没有底色、只有圆角水波纹的前景（列表项用）。 */
    static Drawable rippleMask(Context c, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), null, solid(0xFFFFFFFF, radiusDp, c));
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(solid(CARD, 16, c));
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        return l;
    }

    static TextView tv(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create(bold ? "sans-serif" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    static TextView tvMedium(Context c, String text, float sp, int color) {
        TextView t = tv(c, text, sp, color, false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static LinearLayout linear(Context c, int orientation) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(orientation);
        return l;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    static LinearLayout.LayoutParams lpM(Context c, int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.5f)));
        p.setMargins(0, dp(c, 10), 0, dp(c, 2));
        v.setLayoutParams(p);
        return v;
    }

    /** 胶囊按钮：填充色 + 水波纹 + 居中文字。 */
    static TextView pillButton(Context c, String text, int bg, int fg, int rippleColor, final Runnable onClick) {
        TextView t = tvMedium(c, text, 13.5f, fg);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 11), dp(c, 16), dp(c, 11));
        t.setBackground(ripple(solid(bg, 100, c), rippleColor));
        t.setClickable(true);
        t.setFocusable(true);
        if (onClick != null) {
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onClick.run();
                }
            });
        }
        return t;
    }

    static void setEnabled(TextView v, boolean enabled) {
        if (v == null) return;
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1f : 0.4f);
    }

    static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.ROOT, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(java.util.Locale.ROOT, "%.1f MB", mb);
        return String.format(java.util.Locale.ROOT, "%.2f GB", mb / 1024.0);
    }
}