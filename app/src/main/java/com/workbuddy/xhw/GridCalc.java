package com.workbuddy.xhw;

import java.util.*;

/** 波段网格：参数位聚类成密集压力/支撑档 + 数量分配（app.py GridPanel 核心）。 */
final class GridCalc {
    static final int MAXLV = 12, MAXD = 5;
    private static final double KW = 0.5;

    private static final String[] LEVEL_NAMES = {"极上轨", "上轨", "下轨", "极下轨", "5后",
            "5均", "5明", "10均", "10明", "20均", "20明", "30均", "30明",
            "60均", "60明", "120均", "120明", "250均", "250明"};

    static class Level {
        double p;
        int n;
        int lots;
        List<String> names = new ArrayList<>();
    }

    static class Plan {
        Double base;
        double U, L, SH, BUY, STEP;
        String err, warn = "";
        List<Level> sells = new ArrayList<>(), buys = new ArrayList<>();
        int gridSh, keepSh, lot;
        String srcUp = "等距", srcDn = "等距";
    }

    private GridCalc() {}

    /** ATR14（真实波幅均值），用于自动格距。 */
    static Double atr14(List<Bar> bars) {
        if (bars == null || bars.size() < 2) return null;
        List<Double> trs = new ArrayList<>();
        for (int i = 1; i < bars.size(); i++) {
            Bar b = bars.get(i), p = bars.get(i - 1);
            if (b.high == null || b.low == null || p.close == null) continue;
            trs.add(Math.max(b.high - b.low,
                    Math.max(Math.abs(b.high - p.close), Math.abs(b.low - p.close))));
        }
        if (trs.isEmpty()) return null;
        double sum = 0;
        List<Double> tail = trs.subList(Math.max(0, trs.size() - 14), trs.size());
        for (double v : tail) sum += v;
        return sum / tail.size();
    }

    /** 建议格距 = 0.55×ATR14，按 0.05 取整。 */
    static Double suggestStep(Double atr) {
        if (atr == null || atr <= 0) return null;
        double tick = 0.05;
        return round2(Math.max(tick, Math.round(atr * 0.55 / tick) * tick));
    }

    static double round2(double v) {
        return Math.floor(Math.abs(v) * 100 + 0.5) / 100 * (v >= 0 ? 1 : -1);
    }

    /** 带名称的价格位 */
    private static class PLevel {
        double v;
        String name;
        PLevel(double v, String name) { this.v = v; this.name = name; }
    }

    private static List<GridCalc.Zone> cluster(List<PLevel> levels, double tol, double span, double minGap) {
        List<PLevel> sorted = new ArrayList<>(levels);
        sorted.sort(Comparator.comparingDouble(x -> x.v));
        List<List<PLevel>> zones = new ArrayList<>();
        List<PLevel> cur = new ArrayList<>();
        if (!sorted.isEmpty()) cur.add(sorted.get(0));
        for (int i = 1; i < sorted.size(); i++) {
            PLevel x = sorted.get(i);
            if (x.v - cur.get(cur.size() - 1).v <= tol && x.v - cur.get(0).v <= span) cur.add(x);
            else { zones.add(cur); cur = new ArrayList<>(); cur.add(x); }
        }
        if (!cur.isEmpty()) zones.add(cur);
        List<Zone> out = new ArrayList<>();
        for (List<PLevel> z : zones) {
            Zone zo = new Zone();
            double sum = 0;
            for (PLevel x : z) { sum += x.v; zo.names.add(x.name); }
            zo.value = sum / z.size();
            zo.n = z.size();
            zo.lo = z.get(0).v;
            zo.hi = z.get(z.size() - 1).v;
            out.add(zo);
        }
        if (minGap > 0) {
            List<Zone> merged = new ArrayList<>();
            for (Zone z : out) {
                Zone prev = merged.isEmpty() ? null : merged.get(merged.size() - 1);
                if (prev != null && z.value - prev.value < minGap) {
                    int n = prev.n + z.n;
                    prev.value = (prev.value * prev.n + z.value * z.n) / n;
                    prev.n = n;
                    prev.names.addAll(z.names);
                    prev.lo = Math.min(prev.lo, z.lo);
                    prev.hi = Math.max(prev.hi, z.hi);
                } else {
                    Zone copy = new Zone();
                    copy.value = z.value; copy.n = z.n; copy.lo = z.lo; copy.hi = z.hi;
                    copy.names.addAll(z.names);
                    merged.add(copy);
                }
            }
            out = merged;
        }
        return out;
    }

    static class Zone {
        double value, lo, hi;
        int n;
        List<String> names = new ArrayList<>();
    }

    private static List<PLevel> namedLevels(ParamCalc.Snap snap) {
        List<PLevel> out = new ArrayList<>();
        if (snap == null) return out;
        for (String p : ParamCalc.PERIODS) {
            ParamCalc.Result r = snap.periods.get(p);
            if (r == null) continue;
            for (String name : LEVEL_NAMES) {
                Double v = r.params.get(name);
                if (v != null && v > 0) out.add(new PLevel(v, p + name));
            }
        }
        return out;
    }

    /** 大余数法把 total 手按权重分档，合计恒定。 */
    static int[] allocLots(int total, List<Double> weights) {
        int[] out = new int[weights.size()];
        if (total <= 0 || weights.isEmpty()) return out;
        double sum = 0;
        for (double w : weights) sum += w;
        if (sum <= 0) return out;
        double[] raw = new double[weights.size()];
        for (int i = 0; i < weights.size(); i++) {
            raw[i] = total * weights.get(i) / sum;
            out[i] = (int) Math.floor(raw[i]);
        }
        int used = 0;
        for (int x : out) used += x;
        int rem = total - used;
        Integer[] order = new Integer[weights.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(raw[b] - out[b], raw[a] - out[a]));
        for (int i = 0; i < Math.min(rem, order.length); i++) out[order[i]]++;
        return out;
    }

    /** 重算整张网格。 */
    static Plan recalc(ConfigStore cfg, ParamCalc.Snap snap, Double price, Double open, Double prev) {
        org.json.JSONObject g = cfg.grid();
        Plan p = new Plan();
        p.U = g.optDouble("upper", 31.0);
        p.L = g.optDouble("lower", 24.0);
        p.SH = Math.max(0, g.optDouble("shares", 22000));
        double buy = Math.max(0, g.optDouble("buy", 0));
        double keep = Math.max(0, g.optDouble("keep", 10000));
        p.STEP = g.optDouble("step", 0.75);
        p.lot = Math.max(1, g.optInt("lot", 200));
        p.BUY = buy;
        String baseSrc = g.optString("base_src", "prev");
        if ("prev".equals(baseSrc)) p.base = prev != null && prev > 0 ? prev : (open != null && open > 0 ? open : price);
        else p.base = open != null && open > 0 ? open : price;
        int keepSh = (int) (Math.floor(keep / p.lot) * p.lot);
        p.keepSh = keepSh;
        if (p.U <= p.L) p.err = "上限必须大于下限";
        else if (p.STEP <= 0) p.err = "格距还没算出来（等 K 线数据）";
        else if (keepSh > p.SH) p.err = String.format(Locale.US, "底仓 %.0f 股 大于 总持仓 %.0f 股", keepSh, p.SH);
        if (p.err != null) return p;

        int n = (int) Math.floor((p.U - p.L) / p.STEP + 1e-9);
        List<Double> eq = new ArrayList<>();
        for (int k = 0; k <= n; k++) eq.add(p.L + k * p.STEP);
        List<Level> up = new ArrayList<>(), dn = new ArrayList<>();
        if (p.base != null) {
            double tol = Math.max(0.08, p.STEP * 0.45);
            double span = Math.max(0.30, p.STEP);
            double gap = Math.max(0.20, p.STEP * 0.60);
            for (Zone z : cluster(namedLevels(snap), tol, span, gap)) {
                if (z.value < p.L - 1e-9 || z.value > p.U + 1e-9) continue;
                Level lv = new Level();
                lv.p = round2(z.value);
                lv.n = z.n;
                lv.names.addAll(z.names);
                if (lv.p > p.base + 1e-9) up.add(lv);
                else if (lv.p < p.base - 1e-9) dn.add(lv);
            }
            if (!up.isEmpty()) p.srcUp = "参数位";
            if (!dn.isEmpty()) p.srcDn = "参数位";
            if (up.isEmpty()) for (double v : eq) if (v > p.base + 1e-9) up.add(simple(v));
            if (dn.isEmpty()) {
                List<Double> rev = new ArrayList<>(eq);
                Collections.reverse(rev);
                for (double v : rev) if (v < p.base - 1e-9) dn.add(simple(v));
            }
            if (up.size() > MAXLV || dn.size() > MAXLV) {
                p.warn = String.format(Locale.US, "档位过多（上%d/下%d）：只挂最近 %d 档", up.size(), dn.size(), MAXLV);
            }
            up = new ArrayList<>(up.subList(0, Math.min(MAXLV, up.size())));
            dn = new ArrayList<>(dn.subList(0, Math.min(MAXLV, dn.size())));
        } else {
            List<Double> rev = new ArrayList<>(eq);
            Collections.reverse(rev);
            for (double v : rev) up.add(simple(v));
        }
        int gridSh = (int) ((p.SH - keepSh) / p.lot * p.lot);
        gridSh = Math.max(0, Math.min(gridSh, (int) (p.SH / p.lot * p.lot)));
        p.gridSh = gridSh;
        int glots = gridSh > 0 ? gridSh / p.lot : 0;
        if (!up.isEmpty()) {
            int[] lots = allocLots(glots, weights(up));
            for (int i = 0; i < up.size(); i++) {
                Level lv = up.get(i);
                lv.n = lv.n;   // 份数存于 lots，n 保留重合参数数
                p.sells.add(copyWithLots(lv, lots[i]));
            }
        }
        if (!dn.isEmpty()) {
            int cap = (int) (Math.min(buy, gridSh) / p.lot);
            int[] lots = allocLots(cap, weights(dn));
            for (int i = 0; i < dn.size(); i++) p.buys.add(copyWithLots(dn.get(i), lots[i]));
        }
        return p;
    }

    private static Level simple(double v) {
        Level lv = new Level();
        lv.p = v;
        lv.n = 0;
        return lv;
    }

    private static Level copyWithLots(Level src, int lots) {
        Level lv = new Level();
        lv.p = src.p; lv.n = src.n; lv.names.addAll(src.names);
        lv.lots = lots;
        return lv;
    }

    /** 给 Level 动态加的份数字段通过映射返回，避免改动结构。 */
    static int lots(Level lv) { return lv.lots; }

    private static List<Double> weights(List<Level> items) {
        List<Double> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            int n = Math.min(MAXD, Math.max(1, items.get(i).n));
            out.add((1.0 + 0.35 * (n - 1)) * Math.pow(i + 1, KW));
        }
        return out;
    }
}
