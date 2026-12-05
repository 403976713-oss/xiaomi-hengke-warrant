package com.workbuddy.xhw;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.util.*;

/** 双参数表之一：19 项 × 3 周期 + 实时七行，按数值降序，周期可筛选。 */
final class ParamPanelView extends ScrollView {
    private final String code;
    private final boolean index;
    private final ConfigStore cfg;
    private final LinearLayout root, rows;
    private final Map<String, Button> periodBtns = new LinkedHashMap<>();
    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Set<String> periodOn = new LinkedHashSet<>(Arrays.asList(ParamCalc.PERIODS));
    private final List<Item> order = new ArrayList<>();
    private static final String[] LIVE = {"实时价格", "实时均价", "红均", "绿均", "当天最高", "当天最低", "开盘价"};

    private static class Item {
        String period, name, label;
        boolean live;
        View row;
        TextView nameTv, valTv, pctTv;
        CheckBox cb;
        Double value;
    }

    String codeOf() { return code; }

    ParamPanelView(Context c, String code, ConfigStore cfg) {
        super(c);
        this.code = code;
        this.index = ConfigStore.IDX.equals(code);
        this.cfg = cfg;
        setBackgroundColor(Ui.BG);
        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(c, 6), Ui.dp(c, 5), Ui.dp(c, 6), Ui.dp(c, 6));
        addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView title = Ui.tv(c, index ? "恒生科技指数 · 总参数表" : "小米集团 · 总参数表", 12, Ui.HEAD);
        title.setPadding(0, 0, Ui.dp(c, 8), 0);
        root.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        for (String p : ParamCalc.PERIODS) {
            Button b = Ui.btn(c, p, 10);
            b.setOnClickListener(v -> {
                if (!periodOn.add(p)) periodOn.remove(p);
                paintButtons();
                update(DataBus.snaps.get(code), DataBus.quotes.get(code));
            });
            periodBtns.put(p, b);
            root.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        root.addView(header(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        rows = new LinearLayout(c);
        rows.setOrientation(LinearLayout.VERTICAL);
        root.addView(rows, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        for (String p : ParamCalc.PERIODS) {
            for (String name : ParamCalc.PARAM_NAMES) addItem(p, name, p + name, false);
        }
        for (String label : LIVE) addItem("实时", label, label, true);
        paintButtons();
    }

    private LinearLayout header(Context c) {
        LinearLayout h = new LinearLayout(c);
        h.setBackgroundColor(Ui.PANEL);
        String[] heads = {"参数", "数值", "涨跌幅", "提醒"};
        int[] widths = {95, 74, 78, 48};
        for (int i = 0; i < heads.length; i++) {
            TextView t = Ui.tv(c, heads[i], 10, Ui.HEAD);
            t.setGravity(i == 0 ? Gravity.LEFT : Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(c, widths[i]),
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            h.addView(t, lp);
        }
        return h;
    }

    private void addItem(String period, String name, String label, boolean live) {
        Context c = getContext();
        Item it = new Item();
        it.period = period;
        it.name = name;
        it.label = label;
        it.live = live;
        LinearLayout row = new LinearLayout(c);
        row.setPadding(Ui.dp(c, 2), Ui.dp(c, 1), Ui.dp(c, 2), Ui.dp(c, 1));
        it.row = row;
        int[] widths = {95, 74, 78, 48};
        it.nameTv = Ui.tv(c, label, 10, live ? liveColor(label) : Ui.TEXT);
        it.valTv = Ui.tv(c, "—", 10, Ui.MUTED);
        it.pctTv = Ui.tv(c, "—", 10, Ui.MUTED);
        it.valTv.setGravity(Gravity.CENTER);
        it.pctTv.setGravity(Gravity.CENTER);
        row.addView(it.nameTv, new LinearLayout.LayoutParams(Ui.dp(c, widths[0]),
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(it.valTv, new LinearLayout.LayoutParams(Ui.dp(c, widths[1]),
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(it.pctTv, new LinearLayout.LayoutParams(Ui.dp(c, widths[2]),
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        it.cb = Ui.cb(c);
        it.cb.setVisibility(live ? android.view.View.INVISIBLE : android.view.View.VISIBLE);
        if (!live) {
            it.cb.setChecked(cfg.alertOn(code, period, name));
            it.cb.setOnCheckedChangeListener((b, on) -> {
                cfg.setAlert(code, period, name, on);
                DataBus.publish();
            });
        }
        row.addView(it.cb, new LinearLayout.LayoutParams(Ui.dp(c, widths[3]),
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        items.put(period + "|" + name, it);
    }

    private int liveColor(String label) {
        switch (label) {
            case "实时价格": return Ui.UP;
            case "实时均价": return Ui.CYAN;
            case "红均": return Ui.UP;
            case "绿均": return Ui.DOWN;
            case "当天最高": return Ui.PURPLE;
            case "当天最低": return Ui.DOWN;
            case "开盘价": return Ui.GOLD;
            default: return Ui.TEXT;
        }
    }

    private void paintButtons() {
        for (Map.Entry<String, Button> e : periodBtns.entrySet()) {
            boolean on = periodOn.contains(e.getKey());
            e.getValue().setBackgroundColor(on ? Ui.BLUE : Ui.CELL);
        }
    }

    void update(ParamCalc.Snap snap, Quote q) {
        Double prev = q == null ? null : q.prev;
        if (prev == null && q != null && q.price > 0 && q.chg != null && q.chg > -1) {
            prev = q.price / (1 + q.chg);
        }
        for (Item it : items.values()) {
            if (it.live) {
                if (q == null) it.value = null;
                else if ("实时价格".equals(it.name)) it.value = q.price;
                else if ("实时均价".equals(it.name)) it.value = index ? null : q.avg;
                else if ("红均".equals(it.name)) it.value = index ? null : q.avgRed;
                else if ("绿均".equals(it.name)) it.value = index ? null : q.avgGreen;
                else if ("当天最高".equals(it.name)) it.value = q.high;
                else if ("当天最低".equals(it.name)) it.value = q.low;
                else it.value = q.open;
            } else {
                it.value = ParamCalc.pickValue(snap, it.period, it.name);
            }
            int nd = ("实时均价".equals(it.name) || "红均".equals(it.name) || "绿均".equals(it.name)) ? 3 : 2;
            it.valTv.setText(Ui.fmt(it.value, nd));
            Double pct = (it.value != null && prev != null && prev > 0 && it.value > 0)
                    ? (it.value - prev) / prev * 100 : null;
            it.pctTv.setText(Ui.pct(pct));
            int base = it.live ? liveColor(it.name) : Ui.TEXT;
            if (!it.live && cfg.alertOn(code, it.period, it.name)) base = Ui.BLUE;
            boolean flash = DataBus.flashOn;
            if (it.live && !"实时价格".equals(it.name)) flash = false;
            if (!it.live) {
                flash = flash && isNearTarget(it.value, q);
            }
            int color = Ui.flash(base, flash);
            it.nameTv.setTextColor(color);
            it.valTv.setTextColor(it.value == null ? Ui.MUTED : color);
            it.pctTv.setTextColor(Ui.chgColor(pct));
        }
        // 重新排序并重新挂载
        List<Item> shown = new ArrayList<>();
        for (Item it : items.values()) {
            if (!it.live && (!periodOn.contains(it.period) || it.value == null)) continue;
            shown.add(it);
        }
        shown.sort((a, b) -> {
            int c = Boolean.compare(b.value != null, a.value != null);
            if (c != 0) return c;
            c = Double.compare(nz(b.value), nz(a.value));
            return c;
        });
        if (!sameOrder(shown)) {
            order.clear();
            order.addAll(shown);
            rows.removeAllViews();
            for (Item it : shown) rows.addView(it.row);
        }
    }

    private double nz(Double v) { return v == null ? 0 : v; }

    private boolean sameOrder(List<Item> shown) {
        if (shown.size() != order.size()) return false;
        for (int i = 0; i < shown.size(); i++) if (shown.get(i) != order.get(i)) return false;
        return true;
    }

    private boolean isNearTarget(Double value, Quote q) {
        if (value == null || q == null || q.price <= 0) return false;
        double near = cfg.nearPct();
        for (double v : DataBus.nearLevels) {
            if (!Double.isNaN(v) && v == value && Math.abs(q.price - v) / v <= near) return true;
        }
        return false;
    }
}
