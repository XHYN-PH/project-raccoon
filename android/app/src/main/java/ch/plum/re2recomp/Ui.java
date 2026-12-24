package ch.plum.re2recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Colors, language and view styling shared by the launcher screens (dark + accent color). */
final class Ui {
    static final int BG = Color.rgb(18, 19, 23);
    static final int CARD = Color.rgb(27, 28, 35);
    static final int LINE = Color.rgb(48, 49, 60);
    static int ACCENT = Color.rgb(157, 139, 255);
    static int TILE = Color.rgb(55, 51, 81);
    static final int TEXT = Color.rgb(242, 242, 247);
    static final int MUTED = Color.rgb(170, 172, 186);

    static final String PREF_ACCENT = "accent";   // index into ACCENTS
    static final String PREF_LANG = "app_lang";   // system | ar | en | de
    static final int[][] ACCENTS = {
            {157, 139, 255}, {74, 168, 255}, {53, 201, 160}, {255, 100, 112}, {255, 165, 61}};

    /** Settings shared with the game process; multi-process mode picks up what it wrote. */
    @SuppressWarnings("deprecation")
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE | Context.MODE_MULTI_PROCESS);
    }

    static int accentIndex(Context c) {
        int i = prefs(c).getInt(PREF_ACCENT, 0);
        return i < 0 || i >= ACCENTS.length ? 0 : i;
    }

    static void loadAccent(Context c) {
        int[] a = ACCENTS[accentIndex(c)];
        ACCENT = Color.rgb(a[0], a[1], a[2]);
        /* Selected tiles are the accent mixed into the card color. */
        TILE = Color.rgb((a[0] + 3 * 27) / 4, (a[1] + 3 * 28) / 4, (a[2] + 3 * 35) / 4);
    }

    /** Applies the in-app language choice; call from attachBaseContext. */
    static Context localize(Context base) {
        String lang = prefs(base).getString(PREF_LANG, "system");
        if ("system".equals(lang)) return base;
        Configuration c = new Configuration();
        c.fontScale = 0; /* keep the system font size */
        c.setLocale(new Locale(lang));
        return base.createConfigurationContext(c);
    }

    /** A line icon drawn in the accent color. */
    static Drawable icon(Context c, int res) {
        Drawable d = c.getDrawable(res).mutate();
        d.setTint(ACCENT);
        return d;
    }

    /** Page header with a back arrow, shown on every sub-page. */
    static LinearLayout backHeader(Context c, TextView title, View.OnClickListener back) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button b = new Button(c);
        flat(b);
        b.setBackground(pressable(c, CARD, 24));
        b.setContentDescription(c.getString(R.string.btn_back));
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon(c, R.drawable.ic_back), null, null, null);
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        b.setOnClickListener(back);
        row.addView(b, new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48)));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTextColor(TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        row.addView(title);
        return row;
    }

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
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon(c, icon), null,
                c.getDrawable(R.drawable.ic_chevron), null);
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
