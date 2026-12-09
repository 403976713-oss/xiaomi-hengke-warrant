package com.workbuddy.xhw;

import java.text.SimpleDateFormat;
import java.util.*;

import org.json.JSONObject;

import com.workbuddy.xhw.WarrantPool.Warrant;

/** 轮证指标、六项评分与「区间来回 ROI 优先」优选（engine.py + score.py）。 */
final class WarrantEngine {
    private static final double ROI_TIE = 0.30;
    private static final double BUY_FLOOR_RATIO = 0.05;

    static class Row {
        String code, name, kind, issuer, maturity, src;
        Double w, chg, strike, ratio, remain, iv, delta, lev, be;
        Double to, toPrev, oshare, issueSize, turn;
        Double score, roi, slip, mDist;
        List<Double[]> preds = new ArrayList<>();   // {目标价, 预判轮价, 涨跌}
        int rank;
    }

    private WarrantEngine() {}

    static double round2(double v) { return Math.floor(Math.abs(v) * 100 + 0.5) / 100 * (v >= 0 ? 1 : -1); }

    /** 目标价：5 对参数，认购取小、认沽取大。 */
    static double[][] deriveTargets(ParamCalc.Snap snap) {
        String[][] pairs = {{"极上轨", "上轨"}, {"5明", "5均"}, {"10明", "10均"},
                {"20明", "20均"}, {"下轨", "极下轨"}};
        double[] call = new double[5], put = new double[5];
        for (int i = 0; i < pairs.length; i++) {
            Double a = ParamCalc.pickValue(snap, "日K", pairs[i][0]);
            Double b = ParamCalc.pickValue(snap, "日K", pairs[i][1]);
            List<Double> vals = new ArrayList<>();
            if (a != null) vals.add(a);
            if (b != null) vals.add(b);
            if (vals.isEmpty()) { call[i] = Double.NaN; put[i] = Double.NaN; }
            else { call[i] = round2(Collections.min(vals)); put[i] = round2(Collections.max(vals)); }
        }
        return new double[][]{call, put};
    }

    /** 目标价区间 (下限, 中枢, 上限)；不足 2 档返回 null。 */
    static double[] band(double[] targets) {
        List<Double> ts = new ArrayList<>();
        for (double t : targets) if (!Double.isNaN(t) && !ts.contains(t)) ts.add(t);
        Collections.sort(ts);
        if (ts.size() < 2) return null;
        if (ts.size() == 2) return new double[]{ts.get(0), (ts.get(0) + ts.get(1)) / 2, ts.get(1)};
        double m;
        if (ts.size() % 2 == 1) m = ts.get(ts.size() / 2);
        else m = (ts.get(ts.size() / 2 - 1) + ts.get(ts.size() / 2)) / 2;
        return new double[]{ts.get(0), m, ts.get(ts.size() - 1)};
    }

    private static int daysBetween(String ymd, Date today) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            // 2026-12-09 修复：剩余天数 = 到期日 - 今天（必须为正）。
            // 原写成 today - maturity，得到负数，导致所有轮被 min_days 过滤掉、
            // 选优结果为空、界面落到 bestFromPool 按成交额兜底（误显示 20101）。
            return (int) ((f.parse(ymd).getTime() - today.getTime()) / 86400000L);
        } catch (Exception e) { return -9999; }
    }

    /** 这一帧的全部行：IV/Δ/杠杆由当前轮价反推。 */
    static List<Row> buildRows(ConfigStore cfg, List<Warrant> pool,
                               Map<String, Quote> quotes, double s, Date today) {
        List<Row> rows = new ArrayList<>();
        if (pool == null) return rows;
        for (Warrant w : pool) {
            String tc = QuoteRepo.asHk(w.code);
            Quote q = quotes.get(tc);
            Row r = new Row();
            r.code = w.code;
            r.name = q == null ? "" : q.name;
            r.issuer = w.issuer == null ? "" : w.issuer;
            r.kind = q != null && q.kind != null ? q.kind : w.kind;
            r.src = q == null ? null : q.src;
            r.strike = q != null && q.strike != null ? q.strike : w.strike;
            r.ratio = q != null && q.ratio != null ? q.ratio : w.ratio;
            r.maturity = q != null && q.maturity != null ? q.maturity : w.maturity;
            r.remain = r.maturity != null ? (double) daysBetween(r.maturity, today) : (double) w.remain;
            r.w = q == null ? null : q.price;
            if (q != null && q.prev != null && q.prev > 0) r.chg = q.price / q.prev - 1;
            r.to = q != null && q.amount != null && q.amount > 0 ? q.amount / 10000.0 : null;
            r.toPrev = w.toCsv > 0 ? w.toCsv / 10.0 : null;
            r.oshare = w.oshare;
            r.issueSize = w.issueSize;
            r.turn = turnoverRatio(q == null ? null : q.volume, w.issueSize, w.oshare);
            // 2026-12-09 选优方法：IV 取 HKEX 列13、Δ 取列12（每轮Δ×100）。
            // 每股Δ = (Delta%/100) × 换股比，等价于 BS 的 N(d1)（认沽用 |Δ|）。
            // 盘中轮价/成交额/正股价仍取实时，但 Δ/IV 用表内静态值，避免反推噪声。
            if (w.ivCsv != null && w.ivCsv > 0) r.iv = w.ivCsv / 100.0;   // CSV 里是百分数
            if (w.deltaCsv != null && r.ratio != null && r.ratio > 0) {
                r.delta = (w.deltaCsv / 100.0) * r.ratio;                 // 每股Δ
            }
            // 2026-12-09 修复：HKEX 表内认沽没有 Δ 列（覆盖 0/10），但 IV 有值。
            // 若 Δ 缺失而 IV 有值，用表内 IV 经 BS 反推 Δ（认沽返回负值，后续评分/杠杆一律 abs），
            // 否则认沽全部 delta=null 被 rankAndScore 过滤，界面落到 bestFromPool 按成交额取最大
            // （误显示 19094/18401）。这样认购仍用表内 Δ，认沽用表内 IV 反推，两端口径一致。
            if (r.delta == null && r.iv != null && r.iv > 0 && s > 0
                    && r.strike != null && r.strike > 0 && r.remain != null && r.remain > 0) {
                double t = r.remain / 365.0;
                r.delta = Pricing.bsDelta(s, r.strike, t, r.iv, r.kind);
            }
            // 表内 Δ/IV 都缺时（老缓存/无该列），退回用当前轮价反推，保证不空白
            if (r.iv == null && r.w != null && r.strike != null && r.ratio != null
                    && r.remain != null && r.remain > 0) {
                double t = r.remain / 365.0;
                r.iv = Pricing.impliedIv(s, r.strike, t, r.w * r.ratio, r.kind);
                if (r.iv != null && r.delta == null) r.delta = Pricing.bsDelta(s, r.strike, t, r.iv, r.kind);
            }
            if (r.delta != null && s > 0 && r.w != null && r.ratio != null) {
                r.lev = Pricing.effLeverage(r.delta, s, r.w, r.ratio);
            }
            // 收盘/休市取不到实时轮价时，用表内 IV 反推一个理论轮价，让认购/认沽仍能排序展示
            boolean noLive = r.w == null || r.w <= 0;
            if (noLive && r.iv != null && r.iv > 0 && r.strike != null
                    && r.ratio != null && r.ratio > 0 && r.remain != null && r.remain > 0) {
                Double theo = Pricing.predictPrice(s, r.strike, r.remain, r.iv, r.kind, r.ratio);
                if (theo != null && theo > 0) {
                    r.w = theo;
                    if (r.delta != null && s > 0) r.lev = Pricing.effLeverage(r.delta, s, r.w, r.ratio);
                    r.src = "cache";   // 标记为估算价
                }
            }
            if (r.strike != null && r.ratio != null && r.w != null) {
                r.be = Pricing.breakeven(r.strike, r.w, r.ratio, r.kind);
            }
            rows.add(r);
        }
        return rows;
    }

    private static Double turnoverRatio(Double vol, Double issueSize, Double oshare) {
        if (issueSize == null || oshare == null || vol == null) return null;
        double hold = issueSize * oshare / 100.0;
        if (hold <= 0 || vol <= 0) return null;
        return vol / hold;
    }

    private static double tickSize(double p) {
        if (p <= 0) return 0;
        if (p < 0.25) return 0.001;
        if (p < 0.50) return 0.005;
        if (p < 10.0) return 0.010;
        return 0.020;
    }

    private static double clamp(double x) { return Math.max(0, Math.min(1, x)); }

    private static double liqScore(double x, double lo, double hi) {
        if (x <= 0 || lo <= 0 || hi <= 0) return 0;
        if (x <= lo) return 0;
        double span = Math.log10(hi) - Math.log10(lo);
        return span <= 0 ? 100 : 100 * clamp((Math.log10(x) - Math.log10(lo)) / span);
    }

    private static int ivBucket(double ad, double tol) {
        if (!(tol > 0)) tol = 0.10;
        return (int) Math.round(ad / tol);
    }

    /** 六项评分，就地写入 score / slip。 */
    static void scoreGroup(List<Row> rows, ConfigStore cfg, double levMax) {
        if (rows.isEmpty()) return;
        JSONObject w = cfg.weights();
        double[] weight = {cfgDouble(w, "lev", 0.30), cfgDouble(w, "delta", 0.20),
                cfgDouble(w, "liq", 0.20), cfgDouble(w, "cost", 0.10),
                cfgDouble(w, "iv", 0.10), cfgDouble(w, "crowd", 0.10)};
        double dFull = cfg.warrantDouble("delta_full", 0.55);
        double ivTol = cfg.warrantDouble("iv_peer_tol", 0.10);
        double liqLo = cfg.warrantDouble("liq_lo", 50.0);
        double liqHi = cfg.warrantDouble("liq_hi", 3000.0);
        double crowdFull = cfg.warrantDouble("crowd_full", 40.0);
        double slipFull = cfg.warrantDouble("slip_full", 0.005);
        double slipZero = cfg.warrantDouble("slip_zero", 0.025);
        double dMin = cfg.warrantDouble("delta_min", 0.20);

        Map<Integer, List<Double>> buckets = new HashMap<>();
        for (Row r : rows) buckets.computeIfAbsent(ivBucket(Math.abs(nz(r.delta)), ivTol), k -> new ArrayList<>());
        for (Row r : rows) if (r.iv != null && r.iv > 0) buckets.get(ivBucket(Math.abs(nz(r.delta)), ivTol)).add(r.iv);
        Map<Integer, Double> med = new HashMap<>();
        for (Map.Entry<Integer, List<Double>> e : buckets.entrySet()) {
            List<Double> v = e.getValue();
            if (!v.isEmpty()) {
                Collections.sort(v);
                med.put(e.getKey(), v.get(v.size() / 2));
            }
        }
        for (Row r : rows) {
            double ad = Math.abs(nz(r.delta)), lev = nz(r.lev);
            double toEff = Math.max(nz(r.to), nz(r.toPrev));   // 万港元，乘 10 -> 千港元
            double sLev = 100 * clamp(levMax > 0 ? lev / levMax : 0);
            double sDel = 100 * clamp(dFull > dMin ? (ad - dMin) / (dFull - dMin) : 1);
            double sLiq = liqScore(toEff * 10, liqLo, liqHi);
            Double m = med.get(ivBucket(ad, ivTol));
            double sIv = 50;
            if (r.iv != null && m != null && m > 0) {
                sIv = 100 * clamp(1 - Math.max(0, r.iv / m - 1) / 0.4);
            }
            double sCwd = crowdFull > 0 ? 100 * clamp(1 - nz(r.oshare) / crowdFull) : 0;
            double[] sub = {sLev, sDel, sLiq, 0, sIv, sCwd};
            if (r.w != null && r.w > 0) {
                r.slip = tickSize(r.w) / r.w;
                double denom = slipZero - slipFull;
                sub[3] = denom != 0 ? 100 * clamp(1 - (r.slip - slipFull) / denom) : 100;
            } else sub[3] = 50;
            double score = 0;
            for (int i = 0; i < 6; i++) score += sub[i] * weight[i];
            r.score = score;
        }
    }

    private static double cfgDouble(JSONObject o, String k, double dft) {
        double v = o == null ? dft : o.optDouble(k, dft);
        return (v == v && Double.isFinite(v)) ? v : dft;
    }

    private static double nz(Double v) { return v == null ? 0 : v; }

    private static double roundTrip(Row r, double[] band, int predDays) {
        if (band == null || r.strike == null || r.ratio == null || r.iv == null || r.w == null) return Double.NaN;
        double t = Math.max(0, nz(r.remain) - predDays);
        Double wl = Pricing.predictPrice(band[0], r.strike, t, r.iv, r.kind, r.ratio);
        Double wm = Pricing.predictPrice(band[1], r.strike, t, r.iv, r.kind, r.ratio);
        Double wh = Pricing.predictPrice(band[2], r.strike, t, r.iv, r.kind, r.ratio);
        if (wl == null || wh == null) return Double.NaN;
        if ("Call".equals(r.kind)) {
            if (wl < BUY_FLOOR_RATIO * wh) return Double.NaN;
            return (0.5 * nz(wm) + 0.5 * wh) / wl - 1;
        }
        if (wh < BUY_FLOOR_RATIO * wl) return Double.NaN;
        return (0.5 * nz(wm) + 0.5 * wl) / wh - 1;
    }

    private static int roiBucket(Double roi) {
        if (roi == null || Double.isNaN(roi)) return 1_000_000_000;
        return (int) -Math.round(roi / ROI_TIE);
    }

    /** 认购/认沽各取 top_n（默认 1）。 */
    static Map<String, List<Row>> rankAndScore(ConfigStore cfg, List<Row> rows,
                                               double[] targetsCall, double[] targetsPut) {
        Map<String, List<Row>> out = new HashMap<>();
        double dMin = cfg.warrantDouble("delta_min", 0.20);
        double tol = cfg.warrantDouble("delta_tol", 0.005);
        double levMax = cfg.warrantDouble("lev_max", 10.0);
        double levMin = cfg.warrantDouble("lev_min", 0.0);
        int minDays = cfg.warrantInt("min_days", 60);
        int topN = Math.max(1, cfg.warrantInt("top_n", 1));
        int predDays = Math.max(0, cfg.warrantInt("pred_days", 1));
        for (String kind : new String[]{"Call", "Put"}) {
            double[] targets = "Call".equals(kind) ? targetsCall : targetsPut;
            double[] band = band(targets);
            List<Row> elig = new ArrayList<>();
            for (Row r : rows) {
                if (!kind.equals(r.kind) || r.w == null || r.delta == null || r.lev == null) continue;
                if (r.lev > levMax || Math.abs(r.delta) < dMin - tol) continue;
                if (levMin > 0 && r.lev < levMin) continue;
                if (nz(r.remain) < minDays) continue;
                if (band != null && r.strike != null && !(band[0] <= r.strike && r.strike <= band[2])) continue;
                elig.add(r);
            }
            // 兜底：目标价区间过窄导致某方向全空时，放宽行使价约束（保留方向/杠杆/剩余天），
            // 保证横条仍能择优展示；否则该方向一直空白。
            if (elig.isEmpty()) {
                for (Row r : rows) {
                    if (!kind.equals(r.kind) || r.w == null || r.delta == null || r.lev == null) continue;
                    if (nz(r.remain) < minDays) continue;
                    elig.add(r);
                }
            }
            scoreGroup(elig, cfg, levMax);
            // 2026-12-09 方法：认购/认沽按六项评分总分降序，纯以评分为准。
            // 不再用「区间来回 ROI 优先」——杠杆高多来自深度价外，Δ低/跟手差，
            // 六项里的跟手、打和会把这类轮压下去，避免挑到数字漂亮却不跟手的轮。
            for (Row r : elig) {
                if (band != null) {
                    double k = r.strike == null ? band[1] : r.strike;
                    r.mDist = Math.abs(k - band[1]) / ((band[2] - band[0]) != 0 ? (band[2] - band[0]) : 1);
                } else r.mDist = 0.0;
            }
            elig.sort((a, b) -> {
                int c = Double.compare(-nz(a.score), -nz(b.score));
                if (c != 0) return c;
                c = Double.compare(nz(a.mDist), nz(b.mDist));   // 同分时行使价近中枢者优先
                if (c != 0) return c;
                return String.valueOf(a.code).compareTo(String.valueOf(b.code));
            });
            for (int i = 0; i < elig.size(); i++) elig.get(i).rank = i + 1;
            List<Row> top = new ArrayList<>(elig.subList(0, Math.min(topN, elig.size())));
            for (Row r : top) {
                r.preds.clear();
                for (double tg : targets) {
                    if (Double.isNaN(tg)) continue;
                    double days = Math.max(0, nz(r.remain) - predDays);
                    Double p = Pricing.predictPrice(tg, r.strike, days, r.iv, r.kind, r.ratio);
                    double chg = (p != null && r.w != null && r.w > 0) ? p / r.w - 1 : Double.NaN;
                    r.preds.add(new Double[]{tg, p, chg});
                }
            }
            out.put(kind, top);
        }
        return out;
    }

    static List<String> warnFlags(Row r, ConfigStore cfg) {
        List<String> out = new ArrayList<>();
        double cw = cfg.warrantDouble("crowd_warn", 20.0);
        double tw = cfg.warrantDouble("turn_warn", 0.5);
        if (r.oshare != null && r.turn != null && r.oshare >= cw && r.turn < tw) {
            out.add(String.format(Locale.US, "有货没人换手（街货%.0f%%、换手%.2f倍）", r.oshare, r.turn));
        }
        if (r.slip != null && r.slip > 0.02) {
            out.add(String.format(Locale.US, "轮价太便宜：跳一个价位就是 %.1f%%", r.slip * 100));
        }
        return out;
    }
}
