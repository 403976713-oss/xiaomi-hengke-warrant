package com.workbuddy.xhw;

import java.util.*;

/** 实时均价交易状态机（app.py PulsePanel）：红均/绿均/实时均价三线与循环提醒。 */
final class PulseEngine {
    static final String[] MATRIX_KEYS = {"price", "red", "avg", "green"};
    private static final double EPS = 1e-9;
    private static final double STEP = 0.01;
    private static final int FIRST = 1000, FOLLOW = 400, MAX_STEP = 20;

    interface Signal {
        void onSignal(String side, int qty, double px, String reason);
    }

    private final Signal signal;
    private String mode;
    private Double anchor, price, avg, red, green;
    private int stepN, sold, bought;
    private String last = "";
    private String closeDay;
    private final List<Sample> hist = new ArrayList<>();
    private Date day;
    private double windowSec = 30, back = 0.01;

    private static class Sample {
        long t;
        Double red, green;
        Sample(long t, Double red, Double green) { this.t = t; this.red = red; this.green = green; }
    }

    PulseEngine(Signal signal) { this.signal = signal; }

    void configure(ConfigStore cfg) {
        org.json.JSONObject p = cfg.pulse();
        int w = p.optInt("window", 30);
        windowSec = (w >= 1 && w <= 3600) ? w : 30;
        double b = p.optDouble("back_pct", 1.0);
        back = (b >= 0.01 && b <= 100) ? b / 100.0 : 0.01;
    }

    private void resetDay() {
        day = new Date();
        closeDay = null;
        hist.clear();
        mode = null;
        anchor = null;
        stepN = 0;
        sold = 0;
        bought = 0;
        last = "";
    }

    private static Double positive(Double v) {
        return v != null && Double.isFinite(v) && v > 0 ? v : null;
    }

    /** 4×4 价差矩阵：值 = (列价 − 行价) / 行价 × 100 */
    Double[][] matrix() {
        if (price == null || avg == null || red == null || green == null) return null;
        double[] vals = {price, red, avg, green};
        Double[][] out = new Double[4][4];
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                out[i][j] = vals[i] != 0 ? (vals[j] - vals[i]) / vals[i] * 100 : null;
            }
        }
        return out;
    }

    private Boolean extremeOk(boolean isRed, double cur, long now) {
        int n = 0;
        double extreme = isRed ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        for (Sample s : hist) {
            if (now - s.t > windowSec * 1000L) continue;
            Double v = isRed ? s.red : s.green;
            if (v == null) continue;
            n++;
            if (isRed) extreme = Math.max(extreme, v); else extreme = Math.min(extreme, v);
        }
        if (n < 2) return null;
        return isRed ? cur <= extreme + EPS : cur >= extreme - EPS;
    }

    private void fire(String side, int qty, double px, String reason) {
        last = String.format(Locale.US, "%s %d股 @ %.3f · %s", side, qty, px, reason);
        if ("卖".equals(side)) sold += qty; else bought += qty;
        if (signal != null) signal.onSignal(side, qty, px, reason);
    }

    /** 返回 {红均状态, 绿均状态}，null=采集中，true=未创新高/低 */
    Boolean[] feed(Double price, Double avg, Double red, Double green) {
        this.price = positive(price);
        this.avg = positive(avg);
        this.red = positive(red);
        this.green = positive(green);
        if (this.price == null || this.avg == null || this.red == null || this.green == null) {
            return new Boolean[]{null, null};
        }
        Date today = new Date();
        Calendar ca = Calendar.getInstance(), cb = Calendar.getInstance();
        ca.setTime(day == null ? today : day);
        cb.setTime(today);
        if (ca.get(Calendar.YEAR) != cb.get(Calendar.YEAR)
                || ca.get(Calendar.DAY_OF_YEAR) != cb.get(Calendar.DAY_OF_YEAR)) resetDay();
        long now = System.currentTimeMillis();
        Boolean redOk = extremeOk(true, this.red, now);
        Boolean greenOk = extremeOk(false, this.green, now);
        hist.removeIf(s -> now - s.t > windowSec * 1000L);
        hist.add(new Sample(now, this.red, this.green));

        if ("sell".equals(mode)) {
            ladder(this.price, true);
            if (this.price <= avg + EPS && anchor != null
                    && (anchor - avg) / anchor >= back) {
                fire("买", FIRST, this.price, "卖后回均价");
                mode = null; anchor = null; stepN = 0;
            }
        } else if ("buy".equals(mode)) {
            ladder(this.price, false);
            if (this.price >= avg - EPS && anchor != null
                    && (avg - anchor) / anchor >= back) {
                fire("卖", FIRST, this.price, "买后回均价");
                mode = null; anchor = null; stepN = 0;
            }
        } else {
            if (Boolean.TRUE.equals(redOk) && this.price > this.red + EPS) {
                mode = "sell"; anchor = this.price; stepN = 0;
                fire("卖", FIRST, this.price, "价上红均·红均未新高");
            } else if (Boolean.TRUE.equals(greenOk) && this.price < this.green - EPS) {
                mode = "buy"; anchor = this.price; stepN = 0;
                fire("买", FIRST, this.price, "价下绿均·绿均未新低");
            }
        }
        return new Boolean[]{redOk, greenOk};
    }

    private void ladder(double px, boolean sell) {
        if (anchor == null || stepN >= MAX_STEP) return;
        while (stepN < MAX_STEP) {
            double target = anchor * Math.pow(1 + (sell ? STEP : -STEP), stepN + 1);
            if (sell ? px + EPS < target : px - EPS > target) break;
            stepN++;
            fire(sell ? "卖" : "买", FOLLOW, px,
                    "较触发价再" + (sell ? "涨" : "跌") + "1%");
        }
    }

    /** 15:30 平仓提醒（有行情、工作日、每天一次） */
    String checkClose(boolean hasQuote) {
        Calendar c = Calendar.getInstance();
        int wd = c.get(Calendar.DAY_OF_WEEK);
        if (wd == Calendar.SATURDAY || wd == Calendar.SUNDAY || !hasQuote) return null;
        if (c.get(Calendar.HOUR_OF_DAY) < 15
                || (c.get(Calendar.HOUR_OF_DAY) == 15 && c.get(Calendar.MINUTE) < 30)) return null;
        String today = String.format(Locale.US, "%04d-%03d", c.get(Calendar.YEAR), c.get(Calendar.DAY_OF_YEAR));
        if (today.equals(closeDay)) return null;
        closeDay = today;
        String msg = bought > 0
                ? String.format(Locale.US, "15:30 平仓提醒：卖出今日买入 %d 股（不管涨跌）", bought)
                : "15:30 平仓提醒：今日无买入，无需平仓";
        last = msg;
        if (signal != null) signal.onSignal("平", bought, price == null ? 0 : price, "15:30清仓");
        return msg;
    }

    String mode() { return mode; }
    int stepN() { return stepN; }
    Double anchor() { return anchor; }
    int sold() { return sold; }
    int bought() { return bought; }
    String last() { return last; }
    Double price() { return price; }
    Double avg() { return avg; }
    Double red() { return red; }
    Double green() { return green; }
    String closeHint() { return closeDay != null ? "已提醒 · 今日买入 " + bought + " 股" : "今日买入 " + bought + " 股"; }
    double backPct() { return back; }
    int windowSec() { return (int) windowSec; }
}
