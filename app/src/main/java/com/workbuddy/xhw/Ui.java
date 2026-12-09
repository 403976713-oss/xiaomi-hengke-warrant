package com.workbuddy.xhw;

import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.*;

/** 轻量 UI 工具：所有代码尺寸走 dp（LayoutParams 的 int 是 px）。 */
final class Ui {
    static final int BG = Color.parseColor("#101319");
    static final int PANEL = Color.parseColor("#1B2029");
    static final int CELL = Color.parseColor("#171C24");
    static final int TEXT = Color.parseColor("#E6E9EF");
    static final int MUTED = Color.parseColor("#8C94A3");
    static final int HEAD = Color.parseColor("#A8B2C5");
    static final int BLUE = Color.parseColor("#3D7EFF");
    static final int UP = Color.parseColor("#E0483C");     // 涨=红
    static final int DOWN = Color.parseColor("#2DBE7A");   // 跌=绿
    static final int GOLD = Color.parseColor("#FFD452");
    static final int CYAN = Color.parseColor("#35C9D6");
    static final int PURPLE = Color.parseColor("#C77DFF");
    static final int WARN = Color.parseColor("#F5C451");

    private Ui() {}

    static int dp(Context c, float v) {
        return (int) (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()) + 0.5f);
    }

    static TextView tv(Context c, String text, int size, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        return t;
    }

    static EditText et(Context c, String value, int size, int widthDp) {
        EditText e = new EditText(c);
        e.setText(value);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        e.setTextColor(TEXT);
        e.setBackgroundColor(Color.parseColor("#262D3A"));
        e.setPadding(Ui.dp(c, 5), Ui.dp(c, 2), Ui.dp(c, 5), Ui.dp(c, 2));
        e.setGravity(Gravity.CENTER_VERTICAL);
        e.setSingleLine(true);
        e.setMinWidth(Ui.dp(c, widthDp));
        return e;
    }

    static Button btn(Context c, String text, int size) {
        Button b = new Button(c);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(BLUE);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(Ui.dp(c, 7), Ui.dp(c, 2), Ui.dp(c, 7), Ui.dp(c, 2));
        b.setIncludeFontPadding(false);
        return b;
    }

    static CheckBox cb(Context c) {
        CheckBox b = new CheckBox(c);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        b.setButtonTintList(android.content.res.ColorStateList.valueOf(BLUE));
        return b;
    }

    static void add(ViewGroup parent, android.view.View v, int w, int h) {
        parent.addView(v, new ViewGroup.LayoutParams(w, h));
    }

    static String fmt(Double v, int nd) {
        if (v == null || Double.isNaN(v) || Double.isInfinite(v)) return "—";
        return String.format(java.util.Locale.US, "%." + nd + "f", v);
    }

    static String pct(Double v) {
        if (v == null || Double.isNaN(v)) return "—";
        return String.format(java.util.Locale.US, "%+.2f%%", v);
    }

    static int chgColor(Double v) {
        if (v == null || Double.isNaN(v)) return MUTED;
        return v > 0 ? UP : v < 0 ? DOWN : TEXT;
    }

    static int flash(int base, boolean on) { return on ? GOLD : base; }
}
