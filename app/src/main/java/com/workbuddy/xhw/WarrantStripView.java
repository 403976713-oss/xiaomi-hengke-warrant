package com.workbuddy.xhw;

import android.content.Context;
import android.view.Gravity;
import android.widget.*;

import java.util.*;

import com.workbuddy.xhw.WarrantEngine.Row;
import com.workbuddy.xhw.WarrantPool.Warrant;

/** 底部购/沽：简洁居中两行，代码、剩余天数、成交额。 */
final class WarrantStripView extends LinearLayout {
    private final Map<String, TextView> cells = new HashMap<>();

    WarrantStripView(Context c) {
        super(c);
        setOrientation(LinearLayout.VERTICAL);
        setBackgroundColor(Ui.CELL);
        setPadding(Ui.dp(c, 4), Ui.dp(c, 2), Ui.dp(c, 4), Ui.dp(c, 2));
        addRow(c, "Call", "购");
        addRow(c, "Put", "沽");
    }

    private void addRow(Context c, String kind, String label) {
        TextView t = Ui.tv(c, label + "  —", 11, Ui.GOLD);
        t.setGravity(Gravity.CENTER);
        cells.put(kind, t);
        addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    void update() {
        for (String[] k : new String[][]{{"Call", "购"}, {"Put", "沽"}}) {
            String kind = k[0];
            TextView t = cells.get(kind);
            if (t == null) continue;
            List<Row> list = DataBus.warrants.get(kind);
            Row r = list == null || list.isEmpty() ? null : list.get(0);
            String code, remain, turn;
            boolean est;
            if (r != null) {
                code = String.valueOf(r.code);
                remain = r.remain == null ? "—" : String.format(Locale.US, "%.0f", r.remain);
                double to = Math.max(nz(r.to), nz(r.toPrev));
                turn = to > 0 ? String.format(Locale.US, "%.0f万", to) : "—";
                est = "cache".equals(r.src);
            } else {
                Warrant w = bestFromPool(kind);
                if (w == null) {
                    t.setText(k[1] + "  —");
                    t.setTextColor(Ui.MUTED);
                    continue;
                }
                code = w.code;
                remain = String.valueOf(w.remain);
                turn = w.toCsv > 0 ? String.format(Locale.US, "%.0f万", w.toCsv / 10.0) : "—";
                est = true;
            }
            t.setText(String.format(Locale.US, "%s %s  剩%s天  额%s", k[1], code, remain, turn));
            t.setTextColor(est ? Ui.MUTED : Ui.GOLD);
        }
    }

    private static Warrant bestFromPool(String kind) {
        Warrant best = null;
        for (Warrant w : DataBus.pool) {
            if (w == null || !kind.equals(w.kind)) continue;
            if (best == null || w.toCsv > best.toCsv) best = w;
        }
        return best;
    }

    private static double nz(Double v) { return v == null ? 0 : v; }
}
