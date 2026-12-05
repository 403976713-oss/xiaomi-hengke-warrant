package com.workbuddy.xhw;

import java.util.*;

/** 正T网格：三周期布林三轨、七档八规则、方向穿越一次提醒一次（zhengt.py）。 */
final class ZhengT {
    static final String[] PERIODS = {"日K", "周K", "月K"};
    static final String[] RULE_KEYS = {"up20", "up10", "up0", "mid_up", "mid_dn", "dn0", "dn10", "dn20"};
    static final String[] QTY_KEYS = {"up20", "up10", "up0", "mid", "dn0", "dn10", "dn20"};

    private static final String[][] RULES = {
            {"up20", "上轨+20%", "卖", "再卖，越过则装死"},
            {"up10", "上轨+10%", "卖", "减仓"},
            {"up0", "上轨", "卖", "卖掉其他，只留N份"},
            {"mid_up", "中轨(上)", "卖", "卖掉下方补仓的一半"},
            {"mid_dn", "中轨(下)", "买", "回补建仓"},
            {"dn0", "下轨", "买", "补仓"},
            {"dn10", "下轨-10%", "买", "加码"},
            {"dn20", "下轨-20%", "买", "加码，跌破则装死"}
    };

    static class Targets {
        double up20, up10, up0, mid, dn0, dn10, dn20;
    }

    static class Signal {
        String period, key, name, side, reason;
        int parts, shares;
        double price;
        boolean live;   // 现价插入行
    }

    interface OnSignal {
        void onSignal(String period, String side, int shares, double price, String reason);
    }

    static class State {
        Double last;
        String dead;
        Map<String, Integer> cnt = new HashMap<>();
        State() { for (String k : RULE_KEYS) cnt.put(k, 0); }
    }

    private ZhengT() {}

    static Double midFromParams(ParamCalc.Result r) {
        if (r == null) return null;
        for (String name : new String[]{"20均", "20明"}) {
            Double v = r.params.get(name);
            if (v != null && v > 0) return v;
        }
        return null;
    }

    static Targets targets(Double upper, Double mid, Double lower) {
        if (upper == null || mid == null || lower == null
                || Math.min(upper, Math.min(mid, lower)) <= 0) return null;
        Targets t = new Targets();
        t.up20 = upper * 1.20;
        t.up10 = upper * 1.10;
        t.up0 = upper;
        t.mid = mid;
        t.dn0 = lower;
        t.dn10 = lower * 0.90;
        t.dn20 = lower * 0.80;
        return t;
    }

    static Map<String, Targets> tracksFromSnap(ParamCalc.Snap snap) {
        Map<String, Targets> out = new LinkedHashMap<>();
        for (String p : PERIODS) {
            ParamCalc.Result r = snap == null ? null : snap.periods.get(p);
            out.put(p, r == null ? null : targets(r.params.get("上轨"), midFromParams(r), r.params.get("下轨")));
        }
        return out;
    }

    private static double targetOf(Targets t, String key) {
        switch (key) {
            case "up20": return t.up20;
            case "up10": return t.up10;
            case "up0": return t.up0;
            case "mid": return t.mid;
            case "dn0": return t.dn0;
            case "dn10": return t.dn10;
            case "dn20": return t.dn20;
            default: return Double.NaN;
        }
    }

    private static String qtyKey(String ruleKey) {
        return ruleKey.startsWith("mid") ? "mid" : ruleKey;
    }

    private static int qty(ConfigStore cfg, String qk) {
        org.json.JSONObject q = cfg.zhengt().optJSONObject("qty");
        int v = q == null ? 1 : q.optInt(qk, 1);
        return Math.max(0, Math.min(100000, v));
    }

    private static int perShare(ConfigStore cfg) {
        int v = cfg.zhengt().optInt("per_share", 1);
        return Math.max(1, Math.min(100000, v));
    }

    /** 三周期混排总表，按目标价降序。 */
    static List<Signal> mergedRows(Map<String, Targets> tracks, ConfigStore cfg) {
        List<Signal> out = new ArrayList<>();
        int idx = 0;
        for (String p : PERIODS) {
            Targets t = tracks.get(p);
            if (t == null) continue;
            for (String[] rule : RULES) {
                String key = rule[0];
                String qk = qtyKey(key);
                int parts = qty(cfg, qk);
                Signal s = new Signal();
                s.period = p;
                s.key = key;
                s.name = rule[1];
                s.side = rule[2];
                s.reason = rule[3];
                s.price = targetOf(t, qk);
                s.parts = parts;
                s.shares = parts * perShare(cfg);
                out.add(s);
                idx++;
            }
        }
        out.sort((a, b) -> {
            int c = Double.compare(b.price, a.price);
            return c != 0 ? c : Integer.compare(a.period.hashCode(), b.period.hashCode());
        });
        return out;
    }

    private static String deadZone(Double price, Targets t) {
        if (price == null || t == null) return null;
        if (price > t.up20) return "top";
        if (price < t.dn20) return "bottom";
        return null;
    }

    /** 喂入一个价格，返回本帧触发的提醒列表；首次喂价只建立 last。 */
    static List<Signal> evaluate(Double price, Targets t, ConfigStore cfg, State st) {
        st.dead = deadZone(price, t);
        if (price == null || t == null) return new ArrayList<>();
        double p = price;
        Double last = st.last;
        st.last = p;
        if (last == null) return new ArrayList<>();
        List<Signal> out = new ArrayList<>();
        for (String[] rule : RULES) {
            String key = rule[0];
            double lvl = targetOf(t, qtyKey(key));
            boolean cross = "卖".equals(rule[2]) ? (last < lvl && lvl <= p) : (last > lvl && lvl >= p);
            if (!cross) continue;
            st.cnt.put(key, nz(st.cnt.get(key)) + 1);
            String qk = qtyKey(key);
            int parts = qty(cfg, qk);
            if (parts <= 0) continue;
            Signal s = new Signal();
            s.period = null;
            s.key = key;
            s.name = rule[1];
            s.side = rule[2];
            s.reason = rule[3];
            s.price = Math.round(lvl * 1000.0) / 1000.0;
            s.parts = parts;
            s.shares = parts * perShare(cfg);
            out.add(s);
        }
        return out;
    }

    private static int nz(Integer v) { return v == null ? 0 : v; }

    /** 一次喂价到全部启用的周期。 */
    static void feed(Double price, Map<String, Targets> tracks, ConfigStore cfg,
                     Map<String, State> states, OnSignal cb) {
        if (price == null) return;
        for (String p : PERIODS) {
            org.json.JSONObject en = cfg.zhengt().optJSONObject("enabled");
            if (en != null && !en.optBoolean(p, true)) continue;
            Targets t = tracks.get(p);
            if (t == null) continue;
            State st = states.computeIfAbsent(p, k -> new State());
            for (Signal s : evaluate(price, t, cfg, st)) {
                if (cb != null) {
                    cb.onSignal(p, s.side, s.shares, s.price,
                            String.format(Locale.US, "%s %s（%s）", p, s.name, s.reason));
                }
            }
        }
    }

    static boolean isTraded(ConfigStore cfg, String period, String key) {
        return cfg.zhengtTraded(period + "|" + key);
    }

    static void setTraded(ConfigStore cfg, String period, String key, boolean on) {
        cfg.setZhengtTraded(period + "|" + key, on);
    }
}
