package com.workbuddy.xhw;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.*;

import java.util.*;

/** 波段网格：五个输入 + 昨收/今开基准 + 档位表 + 汇总/警告。 */
final class GridPanelView extends ScrollView {
    private final Context c;
    private final ConfigStore cfg;
    private final LinearLayout root, table;
    private final EditText upper, lower, shares, keep, buy;
    private final Button prevBtn, openBtn;
    private final TextView baseTv, sumTv, warnTv;
    private org.json.JSONObject g;

    GridPanelView(Context c, ConfigStore cfg) {
        super(c);
        this.c = c;
        this.cfg = cfg;
        this.g = cfg.grid();
        setBackgroundColor(Ui.BG);
        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(c, 6), Ui.dp(c, 5), Ui.dp(c, 6), Ui.dp(c, 6));
        addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = Ui.tv(c, "波段网格交易 · 小米 01810", 12, Ui.HEAD);
        root.addView(title);

        LinearLine f1 = new LinearLine(c);
        upper = addField(f1, "上限", "upper", 55);
        lower = addField(f1, "下限", "lower", 55);
        shares = addField(f1, "总持仓", "shares", 68);
        keep = addField(f1, "底仓", "keep", 62);
        buy = addField(f1, "可买股", "buy", 62);
        root.addView(f1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLine f2 = new LinearLine(c);
        f2.addView(Ui.tv(c, "基准", 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 34),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        prevBtn = Ui.btn(c, "昨收", 10);
        openBtn = Ui.btn(c, "今开", 10);
        prevBtn.setOnClickListener(v -> setBase("prev"));
        openBtn.setOnClickListener(v -> setBase("open"));
        f2.addView(prevBtn, new LinearLayout.LayoutParams(Ui.dp(c, 54), ViewGroup.LayoutParams.WRAP_CONTENT));
        f2.addView(openBtn, new LinearLayout.LayoutParams(Ui.dp(c, 54), ViewGroup.LayoutParams.WRAP_CONTENT));
        baseTv = Ui.tv(c, "", 10, Ui.MUTED);
        baseTv.setPadding(Ui.dp(c, 8), 0, 0, 0);
        f2.addView(baseTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(f2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        table = new LinearLayout(c);
        table.setOrientation(LinearLayout.VERTICAL);
        root.addView(table, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        sumTv = Ui.tv(c, "", 10, Ui.TEXT);
        sumTv.setSingleLine(false);
        root.addView(sumTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        warnTv = Ui.tv(c, "", 10, Ui.WARN);
        warnTv.setSingleLine(false);
        root.addView(warnTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        paintBase();
    }

    private EditText addField(LinearLayout line, String label, String key, int widthDp) {
        line.addView(Ui.tv(c, label, 10, Ui.HEAD), new LinearLayout.LayoutParams(Ui.dp(c, 46),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText e = Ui.et(c, String.valueOf(g.optDouble(key, 0)), 10, widthDp);
        e.setOnFocusChangeListener((v, focus) -> {
            if (!focus) {
                try { cfg.setGridField(key, Double.parseDouble(e.getText().toString().trim())); }
                catch (Exception ignored) { e.setText(String.valueOf(cfg.grid().optDouble(key, 0))); }
                g = cfg.grid();
                update();
            }
        });
        line.addView(e, new LinearLayout.LayoutParams(Ui.dp(c, widthDp),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private void setBase(String src) {
        cfg.setGridField("base_src", src);
        g = cfg.grid();
        paintBase();
        update();
    }

    private void paintBase() {
        String src = g.optString("base_src", "prev");
        prevBtn.setBackgroundColor("prev".equals(src) ? Ui.BLUE : Ui.CELL);
        openBtn.setBackgroundColor("open".equals(src) ? Ui.BLUE : Ui.CELL);
    }

    void update() {
        Quote q = DataBus.quotes.get(ConfigStore.STOCK);
        ParamCalc.Snap snap = DataBus.snaps.get(ConfigStore.STOCK);
        GridCalc.Plan p = GridCalc.recalc(cfg, snap,
                q == null ? null : q.price, q == null ? null : q.open, q == null ? null : q.prev);
        paintBase();
        baseTv.setText(p.err != null ? "✗ " + p.err : String.format(Locale.US,
                "基准 %s %.2f · 格距 %.2f · 每手 %d 股",
                "prev".equals(g.optString("base_src", "prev")) ? "昨收" : "今开",
                nz(p.base), p.STEP, p.lot));
        baseTv.setTextColor(p.err != null ? Ui.UP : Ui.MUTED);
        renderTable(p, q);
        renderSummary(p, q);
    }

    private void renderTable(GridCalc.Plan p, Quote q) {
        table.removeAllViews();
        String[] heads = {"方向", "价位", "★", "手", "股数", "金额"};
        int[] wd = {40, 58, 26, 34, 66, 70};
        LinearLine h = new LinearLine(c);
        for (int i = 0; i < heads.length; i++) {
            TextView t = Ui.tv(c, heads[i], 9, Ui.HEAD);
            t.setGravity(Gravity.CENTER);
            h.addView(t, new LinearLayout.LayoutParams(Ui.dp(c, wd[i]), ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        table.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        List<GridCalc.Level> all = new ArrayList<>();
        all.addAll(p.sells);
        all.addAll(p.buys);
        all.sort((a, b) -> Double.compare(b.p, a.p));
        double now = q == null || q.price <= 0 ? nz(p.base) : q.price;
        for (GridCalc.Level lv : all) {
            boolean doneSell = "卖".equals(sideOf(p, lv)) && lv.p <= now + 1e-9;
            boolean doneBuy = "买".equals(sideOf(p, lv)) && lv.p >= now - 1e-9;
            boolean done = doneSell || doneBuy;
            int color = done ? Ui.MUTED : ("卖".equals(sideOf(p, lv)) ? Ui.DOWN : Ui.UP);
            String[] cells = {
                    sideOf(p, lv), Ui.fmt(lv.p, 2), lv.n > 1 ? String.valueOf(lv.n) : "—",
                    String.valueOf(GridCalc.lots(lv)), String.valueOf(GridCalc.lots(lv) * p.lot),
                    wan(lv.p * GridCalc.lots(lv) * p.lot)
            };
            LinearLine row = new LinearLine(c);
            for (int i = 0; i < cells.length; i++) {
                TextView t = Ui.tv(c, cells[i], 9, i == 2 && lv.n > 1 && !done ? Ui.GOLD : color);
                t.setGravity(Gravity.CENTER);
                row.addView(t, new LinearLayout.LayoutParams(Ui.dp(c, wd[i]),
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            final GridCalc.Level flv = lv;
            row.setOnClickListener(v -> showTip(flv));
            table.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (p.base != null) {
            LinearLine mark = new LinearLine(c);
            TextView t = Ui.tv(c, String.format(Locale.US, "%s %.2f",
                    "prev".equals(g.optString("base_src", "prev")) ? "昨收" : "今开", p.base), 9, Ui.GOLD);
            t.setGravity(Gravity.CENTER);
            mark.setBackgroundColor(Ui.CELL);
            mark.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            table.addView(mark);
        }
    }

    private String sideOf(GridCalc.Plan p, GridCalc.Level lv) {
        return p.sells.contains(lv) ? "卖" : "买";
    }

    private void showTip(GridCalc.Level lv) {
        if (lv.names.isEmpty()) return;
        Toast.makeText(c, String.format(Locale.US, "%.2f · %d线 %s", lv.p, lv.n,
                String.join("、", lv.names.subList(0, Math.min(6, lv.names.size())))),
                Toast.LENGTH_SHORT).show();
    }

    private void renderSummary(GridCalc.Plan p, Quote q) {
        double now = q == null || q.price <= 0 ? nz(p.base) : q.price;
        int pendS = 0, pendB = 0;
        double ps = 0, pa = 0, pb = 0, pba = 0, ds = 0, db = 0, allBuy = 0;
        for (GridCalc.Level lv : p.sells) {
            double sh = GridCalc.lots(lv) * (double) p.lot;
            if (lv.p <= now + 1e-9) ds += sh; else { pendS++; ps += sh; pa += lv.p * sh; }
        }
        for (GridCalc.Level lv : p.buys) {
            double sh = GridCalc.lots(lv) * (double) p.lot;
            allBuy += sh;
            if (lv.p >= now - 1e-9) db += sh; else { pendB++; pb += sh; pba += lv.p * sh; }
        }
        String s = String.format(Locale.US,
                "待卖 %d档 · %s · %s\n待买 %d档 · %s · %s\n已过卖 %s · 已买 %s\n底仓 %s · 余可买 %s",
                pendS, ws(ps), pa > 0 ? wan(pa) : "—",
                pendB, ws(pb), pba > 0 ? wan(pba) : "—",
                ws(ds), ws(db), ws(p.keepSh),
                ws(Math.max(0, Math.min(p.BUY, p.gridSh) - allBuy)));
        sumTv.setText(s);
        List<String> warns = new ArrayList<>();
        if (!p.warn.isEmpty()) warns.add(p.warn);
        if (p.gridSh <= 0 && p.SH > 0) warns.add("网格仓为 0：总持仓要大于底仓");
        if (p.gridSh > 0 && pb + db > 0 && (pb + db) / p.gridSh < 0.95) {
            warns.add(String.format(Locale.US, "可买只够接 %.0f%% 网格仓",
                    (pb + db) / p.gridSh * 100));
        }
        if (p.BUY > p.gridSh + 1e-9) warns.add("可买超网格仓，多的用不上");
        if (p.base != null) {
            if (p.base < p.L - 1e-9) warns.add(String.format(Locale.US, "⚠ 基准 %.2f 低于下限 %.2f", p.base, p.L));
            else if (p.base > p.U + 1e-9) warns.add(String.format(Locale.US, "⚠ 基准 %.2f 高于上限 %.2f", p.base, p.U));
        }
        warnTv.setText(String.join("\n", warns));
    }

    private static double nz(Double v) { return v == null ? 0 : v; }

    private static String ws(double v) {
        return Math.abs(v) >= 1e4 ? String.format(Locale.US, "%.2f万股", v / 1e4)
                : String.format(Locale.US, "%.0f股", v);
    }

    private static String wan(double v) {
        if (Math.abs(v) >= 1e8) return String.format(Locale.US, "%.2f亿", v / 1e8);
        if (Math.abs(v) >= 1e4) return String.format(Locale.US, "%.1f万", v / 1e4);
        return String.format(Locale.US, "%.0f", v);
    }

    private static class LinearLine extends LinearLayout {
        LinearLine(Context c) { super(c); setOrientation(LinearLayout.HORIZONTAL); }
    }
}
