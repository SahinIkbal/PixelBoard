package com.akshaykadam.pixelboard.extension.rambler;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import com.akshaykadam.pixelboard.extension.keyboard.KeyboardThemeColors;

/** Use the last sampled keyboard palette in settings, where the keyboard may be hidden. */
final class DeepgramTheme {
    final int bg, card, ink, muted, accent, onAccent, key;
    final float density;

    static void remember(Context context, int bg, int accent) {
        SharedPreferences prefs = context.getSharedPreferences(DeepgramProfile.PREFS, 0);
        if (prefs.getInt("keyboardBg", 0) != bg || prefs.getInt("keyboardAccent", 0) != accent) {
            prefs.edit().putInt("keyboardBg", bg).putInt("keyboardAccent", accent).apply();
        }
    }

    DeepgramTheme(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        SharedPreferences prefs = context.getSharedPreferences(DeepgramProfile.PREFS, 0);
        boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        bg = prefs.getInt("keyboardBg", night ? 0xff17181c : 0xfff1f3f8);
        boolean dark = KeyboardThemeColors.isDark(bg);
        ink = KeyboardThemeColors.ensureContrastingIcon(bg, 0);
        card = dark ? KeyboardThemeColors.deriveSurfaceColor(bg, ink, .065f)
                : KeyboardThemeColors.blendColors(bg, Color.WHITE, .74f);
        muted = KeyboardThemeColors.blendColors(card, ink, .76f);
        key = KeyboardThemeColors.deriveSurfaceColor(card, ink, .10f);
        int sampled = prefs.getInt("keyboardAccent", 0);
        accent = sampled != 0 && KeyboardThemeColors.contrastRatio(sampled, card) >= 3
                && KeyboardThemeColors.colorDistance(sampled, ink) > 30
                ? sampled : dark ? 0xffacc7ff : 0xff2958a7;
        onAccent = KeyboardThemeColors.ensureContrastingIcon(accent, 0);
    }

    int dp(int n) { return Math.round(n * density); }

    GradientDrawable rounded(int fill, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    LinearLayout group(LinearLayout parent) {
        LinearLayout section = new LinearLayout(parent.getContext());
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(dp(14), dp(10), dp(14), dp(10));
        section.setBackground(rounded(card, 22));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(9);
        parent.addView(section, lp);
        return section;
    }

    TextView heading(LinearLayout parent, String text, int size) {
        TextView label = new TextView(parent.getContext());
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(size <= 14 ? accent : ink);
        label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        label.setPadding(dp(4), dp(10), dp(4), dp(4));
        parent.addView(label);
        return label;
    }

    ColorStateList tint() {
        return new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}}, new int[]{accent, muted});
    }

    Switch toggle(LinearLayout parent, String title, boolean checked) {
        Switch control = new Switch(parent.getContext());
        control.setText(title);
        control.setTextColor(ink);
        control.setTextSize(16);
        control.setMinHeight(dp(54));
        control.setSwitchPadding(dp(14));
        control.setPadding(dp(4), dp(6), dp(4), dp(6));
        control.setThumbTintList(tint());
        control.setTrackTintList(new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}},
                new int[]{KeyboardThemeColors.blendColors(card, accent, .45f), key}));
        control.setChecked(checked);
        parent.addView(control);
        return control;
    }

    void action(Button button, boolean primary) {
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(44));
        button.setPadding(dp(12), dp(6), dp(12), dp(6));
        button.setTextColor(primary ? onAccent : ink);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((ink & 0xffffff) | 0x28000000),
                rounded(primary ? accent : key, 24), null));
    }

    void fields(LinearLayout form) {
        for (int i = 0; i < form.getChildCount(); i++) {
            View field = form.getChildAt(i);
            if (field instanceof EditText || field instanceof Spinner) {
                field.setBackground(rounded(key, 14));
                field.setPadding(dp(12), dp(10), dp(12), dp(10));
                field.setMinimumHeight(dp(52));
                ((LinearLayout.LayoutParams)field.getLayoutParams()).topMargin = dp(8);
            }
            if (field instanceof TextView text) {
                text.setTextColor(field instanceof EditText || field instanceof CheckBox ? ink : muted);
                text.setHintTextColor(muted);
            }
            if (field instanceof CheckBox check) {
                check.setButtonTintList(tint());
                check.setMinHeight(dp(50));
            }
        }
    }

    void dialog(AlertDialog dialog) {
        dialog.getWindow().setBackgroundDrawable(rounded(card, 26));
        for (int id : new int[]{-1,-2,-3}) {
            Button button = dialog.getButton(id);
            if (button != null) {
                button.setTextColor(accent);
                button.setAllCaps(false);
            }
        }
    }
}
