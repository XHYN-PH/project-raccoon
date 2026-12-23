package ch.plum.re2recomp;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;

/** Colors and view styling shared by the launcher screens (dark + violet). */
final class Ui {
    static final int BG = Color.rgb(18, 19, 23);
    static final int CARD = Color.rgb(27, 28, 35);
    static final int LINE = Color.rgb(48, 49, 60);
    static final int ACCENT = Color.rgb(157, 139, 255);
    static final int TILE = Color.rgb(55, 51, 81);
    static final int TEXT = Color.rgb(242, 242, 247);
    static final int MUTED = Color.rgb(170, 172, 186);

    static int dp(Context c, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    static GradientDrawable round(Context c, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static RippleDrawable pressable(Context c, int color, int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), round(c, color, radiusDp),
                round(c, Color.WHITE, radiusDp));
    }

    static TextView text(Context c, int sp, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    static Button flat(Button b) {
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    static Button pill(Button b, int color, int textColor) {
        flat(b);
        b.setBackground(pressable(b.getContext(), color, 28));
        b.setTextColor(textColor);
        b.setPadding(dp(b.getContext(), 22), 0, dp(b.getContext(), 22), 0);
        return b;
    }

    /** A settings row: icon at the start, chevron at the end. */
    static Button row(Button b, int icon) {
        Context c = b.getContext();
        flat(b);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTextAlignment(Button.TEXT_ALIGNMENT_VIEW_START);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(TEXT);
        b.setMinHeight(dp(c, 68));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        b.setBackground(pressable(c, Color.TRANSPARENT, 20));
        b.setCompoundDrawablePadding(dp(c, 16));
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, R.drawable.ic_chevron, 0);
        return b;
    }

    /** Turns "Title: value" (or "Title\nvalue") into a title with a smaller grey second line. */
    static void twoLines(Button b) {
        if (b == null) return;
        String s = b.getText().toString();
        int cut = s.indexOf('\n');
        if (cut < 0) {
            cut = s.indexOf(": ");
            if (cut < 0) return;
            s = s.substring(0, cut) + "\n" + s.substring(cut + 2);
        }
        SpannableString out = new SpannableString(s);
        out.setSpan(new RelativeSizeSpan(0.82f), cut + 1, s.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new ForegroundColorSpan(MUTED), cut + 1, s.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setText(out);
    }
}
