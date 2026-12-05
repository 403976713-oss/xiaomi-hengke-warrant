package com.workbuddy.xhw;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.*;

import java.util.*;

/** 实时均价交易：三实时线 + 4×4 价差矩阵 + 买卖循环状态。 */
final class PulsePanelView extends ScrollView {
    private final Context c;
    private final ConfigStore cfg;
    private final LinearLayout root;
    private final Map<String, TextView> priceCells = new LinkedHashMap<>();
    private final TextView[][] matrix = new TextView[4][4];
    private final TextView statusTv, cycleTv, todayTv, lastTv;
    private final EditText windowEt, backEt;

    PulsePanelView(Context c, ConfigStore cfg) {
        super(c);
        this.c = c;
        this.cfg = cfg;
        setBackgroundColor(Ui.BG);
        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(c, 6), Ui.dp(c, 5), Ui.dp(c, 6), Ui.dp(c, 6));
        addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.tv(c, "实时均价交易 · 仅提醒不下单", 12, Ui.HEAD));

        LinearLine cfgLine = new LinearLine(c);
        cfgLine.addView(Ui.tv(c, "观察", 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 34), -2));
        windowEt = Ui.et(c, String.valueOf(cfg.pulse().optInt("window", 30)), 10, 48);
        windowEt.setOnFocusChangeListener((v, f) -> commitInt(windowEt, "window", 1, 3600, 30));
        cfgLine.addView(windowEt, new LinearLayout.LayoutParams(Ui.dp(c, 48), -2));
        cfgLine.addView(Ui.tv(c, "秒   价差", 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 62), -2));
        backEt = Ui.et(c, String.valueOf(cfg.pulse().optDouble("back_pct", 1.0)), 10, 48);
        backEt.setOnFocusChangeListener((v, f) -> {
            if (!f) {
                try {
                    double v2 = Double.parseDouble(backEt.getText().toString());
                    if (v2 >= 0.01 && v2 <= 100) cfg.setPulseField("back_pct", v2);
                    else backEt.setText(String.valueOf(cfg.pulse().optDouble("back_pct", 1.0)));
                } catch (Exception e) {
                    backEt.setText(String.valueOf(cfg.pulse().optDouble("back_pct", 1.0)));
                }
            }
        });
        cfgLine.addView(backEt, new LinearLayout.LayoutParams(Ui.dp(c, 48), -2));
        cfgLine.addView(Ui.tv(c, "%", 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 14), -2));
        cfgLine.addView(Ui.tv(c, "  （列相对行 %，超阈值闪耀）", 10, Ui.MUTED), new LinearLayout.LayoutParams(-2, -2));
        root.addView(cfgLine, new LinearLayout.LayoutParams(-2, -2));

        LinearLine prices = new LinearLine(c);
        for (String k : PulseEngine.MATRIX_KEYS) {
            String label = "price".equals(k) ? "现价" : "red".equals(k) ? "红均" : "avg".equals(k) ? "均价" : "绿均";
            int color = "price".equals(k) ? Ui.UP : "red".equals(k) ? Ui.UP
                    : "avg".equals(k) ? Ui.CYAN : Ui.DOWN;
            prices.addView(Ui.tv(c, label, 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 36), -2));
            TextView v = Ui.tv(c, "—", 11, color);
            priceCells.put(k, v);
            prices.addView(v, new LinearLayout.LayoutParams(Ui.dp(c, 72), -2));
        }
        root.addView(prices, new LinearLayout.LayoutParams(-2, -2));

        LinearLine mh = new LinearLine(c);
        mh.addView(Ui.tv(c, "价差矩阵", 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 70), -2));
        for (String k : PulseEngine.MATRIX_KEYS) {
            TextView t = Ui.tv(c, "price".equals(k) ? "现" : "red".equals(k) ? "红" : "avg".equals(k) ? "均" : "绿", 10, Ui.HEAD);
            t.setGravity(Gravity.CENTER);
            mh.addView(t, new LinearLayout.LayoutParams(Ui.dp(c, 62), -2));
        }
        root.addView(mh, new LinearLayout.LayoutParams(-2, -2));
        for (int i = 0; i < 4; i++) {
            LinearLine row = new LinearLine(c);
            TextView lab = Ui.tv(c, "price".equals(PulseEngine.MATRIX_KEYS[i]) ? "现" :
                    "red".equals(PulseEngine.MATRIX_KEYS[i]) ? "红" :
                            "avg".equals(PulseEngine.MATRIX_KEYS[i]) ? "均" : "绿", 10, Ui.HEAD);
            row.addView(lab, new LinearLayout.LayoutParams(Ui.dp(c, 70), -2));
            for (int j = 0; j < 4; j++) {
                TextView t = Ui.tv(c, "—", 10, Ui.MUTED);
                t.setGravity(Gravity.CENTER);
                matrix[i][j] = t;
                row.addView(t, new LinearLayout.LayoutParams(Ui.dp(c, 62), -2));
            }
            root.addView(row, new LinearLayout.LayoutParams(-2, -2));
        }

        statusTv = Ui.tv(c, "红均采集中 / 绿均采集中", 10, Ui.MUTED);
        statusTv.setSingleLine(false);
        root.addView(statusTv, new LinearLayout.LayoutParams(-2, -2));
        cycleTv = Ui.tv(c, "循环：等待触发", 11, Ui.MUTED);
        root.addView(cycleTv, new LinearLayout.LayoutParams(-2, -2));
        todayTv = Ui.tv(c, "今日 卖 0 / 买 0 股", 10, Ui.TEXT);
        root.addView(todayTv, new LinearLayout.LayoutParams(-2, -2));
        lastTv = Ui.tv(c, "", 10, Ui.GOLD);
        lastTv.setSingleLine(false);
        root.addView(lastTv, new LinearLayout.LayoutParams(-2, -2));
    }

    private void commitInt(EditText e, String key, int lo, int hi, int dft) {
        if (e == null || e.isFocused()) return;
        try {
            int v = Integer.parseInt(e.getText().toString().trim());
            if (v < lo || v > hi) throw new NumberFormatException();
            cfg.setPulseField(key, v);
        } catch (Exception ex) {
            e.setText(String.valueOf(cfg.pulse().optInt(key, dft)));
        }
    }

    void update() {
        Quote q = DataBus.quotes.get(ConfigStore.STOCK);
        Double[] vals = new Double[]{
                q == null ? null : q.price, q == null ? null : q.avgRed,
                q == null ? null : q.avg, q == null ? null : q.avgGreen};
        String[] keys = {"price", "red", "avg", "green"};
        for (int i = 0; i < 4; i++) {
            TextView t = priceCells.get(keys[i]);
            t.setText(Ui.fmt(vals[i], 3));
            if ("price".equals(keys[i])) t.setTextColor(Ui.flash(Ui.UP, DataBus.flashOn));
        }
        Double[][] m = matrixFrom(vals);
        double threshold = cfg.pulse().optDouble("back_pct", 1.0);
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                Double v = m == null ? null : m[i][j];
                TextView t = matrix[i][j];
                t.setText(v == null ? "—" : (Math.abs(v) < 100 ? Ui.pct(v) : String.format(Locale.US, "%+.1f", v)));
                int color = Ui.MUTED;
                if (v != null) {
                    if (Math.abs(v) > threshold) color = Ui.flash(v > 0 ? Ui.UP : Ui.DOWN, DataBus.flashOn);
                    else color = Ui.chgColor(v);
                }
                t.setTextColor(color);
            }
        }
        Boolean[] st = DataBus.pulseStatus;
        statusTv.setText(String.format(Locale.US, "红均 %s · 绿均 %s",
                statusText(st == null ? null : st[0], "未新高"),
                statusText(st == null ? null : st[1], "未新低")));
        cycleTv.setText("循环：" + cycleText());
        todayTv.setText(String.format(Locale.US, "今日 卖 %d / 买 %d 股 · 第 %d 档%s",
                DataBus.pulseSold, DataBus.pulseBought, DataBus.pulseStep,
                DataBus.pulseAnchor == null ? ""
                        : String.format(Locale.US, " · 锚定 %.3f", DataBus.pulseAnchor)));
        lastTv.setText(DataBus.lastSignal);
    }

    private String statusText(Boolean ok, String ready) {
        if (ok == null) return "采集中";
        return ok ? ready : "创新" + (ready.equals("未新高") ? "高" : "低");
    }

    private String cycleText() {
        return DataBus.pulseMode;
    }

    private static Double[][] matrixFrom(Double[] v) {
        for (Double x : v) if (x == null || x == 0) return null;
        Double[][] out = new Double[4][4];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++) out[i][j] = (v[j] - v[i]) / v[i] * 100;
        return out;
    }

    private static class LinearLine extends LinearLayout {
        LinearLine(Context c) { super(c); setOrientation(LinearLayout.HORIZONTAL); }
    }
}
