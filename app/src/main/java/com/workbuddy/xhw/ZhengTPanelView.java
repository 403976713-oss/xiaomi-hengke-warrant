package com.workbuddy.xhw;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.util.*;

/** 正T网格总表：现价并排、认购/认沽列随每档价位预测轮价。
 *  内容不变时跳过整表重建（此前每秒 removeAllViews+重建 26×7 个控件，低端机掉帧）。 */
final class ZhengTPanelView extends ScrollView {
    private final Context c;
    private final ConfigStore cfg;
    private final LinearLayout root, table;
    private final TextView statusTv;
    private String lastRenderKey = "";
    private String lastStatus = null;

    ZhengTPanelView(Context c, ConfigStore cfg) {
        super(c);
        this.c = c;
        this.cfg = cfg;
        setBackgroundColor(Ui.BG);
        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 4));
        addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        statusTv = Ui.tv(c, "", 9, Ui.WARN);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setVisibility(View.GONE);
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        table = new LinearLayout(c);
        table.setOrientation(LinearLayout.VERTICAL);
        root.addView(table, new LinearLayout.LayoutParams(-2, -2));
    }

    /** 选定轮证的参数：优先后台优选第一名，否则从池里按成交额取最活跃的一只。 */
    private static final class Pick {
        String code, kind;
        double strike, ratio, remain, iv;
    }

    private static Pick pick(String kind) {
        List<WarrantEngine.Row> ranked = DataBus.warrants.get(kind);
        if (ranked != null && !ranked.isEmpty()) {
            WarrantEngine.Row r = ranked.get(0);
            if (r.strike != null && r.ratio != null && r.ratio > 0) {
                Pick p = new Pick();
                p.code = r.code;
                p.kind = kind;
                p.strike = r.strike;
                p.ratio = r.ratio;
                p.remain = r.remain == null ? 0 : r.remain;
                p.iv = r.iv == null ? 0 : r.iv;
                if (p.iv > 0) return p;
            }
        }
        WarrantPool.Warrant best = null;
        for (WarrantPool.Warrant w : DataBus.pool) {
            if (w == null || !kind.equals(w.kind)) continue;
            if (best == null || w.toCsv > best.toCsv) best = w;
        }
        if (best == null || best.strike <= 0 || best.ratio <= 0) return null;
        Pick p = new Pick();
        p.code = best.code;
        p.kind = kind;
        p.strike = best.strike;
        p.ratio = best.ratio;
        p.remain = best.remain;
        p.iv = best.ivCsv == null ? 0 : best.ivCsv / 100.0;
        return p;
    }

    /** 以该档正股价位为标的价，用选定轮证的 IV/条款预测轮价。 */
    private static String pred(Pick p, double stock) {
        if (p == null || p.iv <= 0 || p.strike <= 0 || p.ratio <= 0) return "—";
        Double v = Pricing.predictPrice(stock, p.strike, p.remain, p.iv, p.kind, p.ratio);
        return v == null || v < 0 ? "—" : String.format(Locale.US, "%.3f", v);
    }

    void update() {
        String code = DataBus.currentCode;
        Map<String, ZhengT.Targets> tracks = ZhengT.tracksFromSnap(DataBus.snaps.get(code));
        List<ZhengT.Signal> rows = ZhengT.mergedRows(tracks, cfg);

        // 现价并入总表，按价位一起排序，数字格式与价位列一致
        Quote q = DataBus.quotes.get(code);
        Double price = q == null ? null : q.price;
        if (price != null && price > 0) {
            ZhengT.Signal live = new ZhengT.Signal();
            live.live = true;
            live.period = "";
            live.name = "现价";
            live.side = "现";
            live.price = price;
            rows.add(live);
            rows.sort((a, b) -> {
                int k = Double.compare(b.price, a.price);
                if (k != 0) return k;
                return a.live ? -1 : (b.live ? 1 : 0);
            });
        }

        String st = DataBus.ztStatus;
        if (!st.equals(lastStatus)) {
            lastStatus = st;
            if (st == null || st.isEmpty()) {
                statusTv.setVisibility(View.GONE);
            } else {
                statusTv.setVisibility(View.VISIBLE);
                statusTv.setText(st);
                statusTv.setTextColor(Ui.WARN);
            }
        }

        // 指纹包含每行数据与预测值：内容完全没变就跳过 removeAllViews + 重建
        Pick call = pick("Call"), put = pick("Put");
        String key = buildKey(rows, call, put);
        if (key.equals(lastRenderKey)) return;
        lastRenderKey = key;
        renderRows(rows);
    }

    private static String buildKey(List<ZhengT.Signal> rows, Pick call, Pick put) {
        StringBuilder sb = new StringBuilder(256);
        sb.append(call == null ? "-" : call.code).append('/').append(call == null ? "-" : call.iv)
          .append('|').append(put == null ? "-" : put.code).append('/').append(put == null ? "-" : put.iv)
          .append('|');
        for (ZhengT.Signal s : rows) {
            sb.append(s.live ? 1 : 0).append(',').append(s.period).append(',').append(s.name).append(',')
              .append(s.price).append(',').append(s.parts).append(',').append(s.side).append(',')
              .append(pred(call, s.price)).append(',').append(pred(put, s.price)).append(';');
        }
        return sb.toString();
    }

    private void renderRows(List<ZhengT.Signal> rows) {
        table.removeAllViews();
        Pick call = pick("Call"), put = pick("Put");
        String[] heads = {"周期", "档位", "价位", "份", "购", "沽", "已交易"};
        if (call != null) heads[4] = "购" + call.code;
        if (put != null) heads[5] = "沽" + put.code;
        // 档位列由 60dp 加宽到 72dp，避免“上轨+20%”的 % 被裁；
        // 其后的价位/份/购/沽/已交易列整体右移约 2 个字符。
        int[] wd = {32, 72, 54, 34, 58, 58, 46};
        LinearLine h = new LinearLine(c);
        for (int i = 0; i < heads.length; i++) {
            TextView t = Ui.tv(c, "", 8, Ui.HEAD);
            // 购/沽 用灰色，后面的代码数字用黄色高亮
            if ((i == 4 || i == 5) && heads[i].length() > 1) {
                String s = heads[i];
                SpannableStringBuilder sb = new SpannableStringBuilder(s);
                sb.setSpan(new ForegroundColorSpan(Ui.GOLD), 1, s.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                t.setText(sb);
            } else {
                t.setText(heads[i]);
            }
            t.setGravity(Gravity.CENTER);
            h.addView(t, new LinearLayout.LayoutParams(Ui.dp(c, wd[i]), -2, 1));
        }
        table.addView(h, new LinearLayout.LayoutParams(-2, -2));

        for (ZhengT.Signal s : rows) {
            LinearLine row = new LinearLine(c);
            int color = s.live ? Ui.GOLD : ("卖".equals(s.side) ? Ui.DOWN : Ui.UP);
            // 6 个文本格 + 复选框 = 7 列，与表头一一对应（此前多了个空串，
            // 使复选框落到第 8 列，导致“已交易”表头与复选框永远错开）
            String[] cells = {s.live ? "" : s.period, s.live ? "现价" : s.name,
                    Ui.fmt(s.price, 3), s.live ? "" : String.valueOf(s.parts),
                    pred(call, s.price), pred(put, s.price)};
            for (int i = 0; i < cells.length; i++) {
                int cellColor = i == 4 ? Ui.UP : (i == 5 ? Ui.DOWN : color);
                TextView t = Ui.tv(c, cells[i], 10, cellColor);
                t.setGravity(Gravity.CENTER);
                row.addView(t, new LinearLayout.LayoutParams(Ui.dp(c, wd[i]), -2, 1));
            }
            CheckBox cb = Ui.cb(c);
            if (!s.live) {
                cb.setChecked(ZhengT.isTraded(cfg, s.period, s.key));
                final ZhengT.Signal fs = s;
                cb.setOnCheckedChangeListener((b, on) -> ZhengT.setTraded(cfg, fs.period, fs.key, on));
            } else {
                cb.setEnabled(false);
            }
            // 与“已交易”表头同列并居中，水平自然对齐
            LinearLine cbBox = new LinearLine(c);
            cbBox.setGravity(Gravity.CENTER);
            cbBox.addView(cb, new LinearLayout.LayoutParams(-2, -2));
            row.addView(cbBox, new LinearLayout.LayoutParams(Ui.dp(c, wd[6]), Ui.dp(c, 26), 1));
            // 整行可点切换“已交易”：复选框太小，手指不好点；点复选框本身仍走它自己的开关
            if (!s.live) {
                row.setOnClickListener(v -> cb.setChecked(!cb.isChecked()));
            }
            table.addView(row, new LinearLayout.LayoutParams(-2, Ui.dp(c, 26)));
        }
    }

    private static class LinearLine extends LinearLayout {
        LinearLine(Context c) { super(c); setOrientation(LinearLayout.HORIZONTAL); }
    }
}
