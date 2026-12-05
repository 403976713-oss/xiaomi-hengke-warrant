package com.workbuddy.xhw;

/** 一只标的的实时行情快照（三源接力后的统一记录，含窝轮条款）。 */
public class Quote {
    /** 红均/绿均固定系数：红均=均价÷K，绿均=均价×K */
    public static final double AVG_K = 0.98848;

    public String name;
    public double price;
    public Double prev, open, high, low, chg, pct;
    /** 当日累计成交额与成交量，以及派生的三条均价线 */
    public Double amount, volume, avg, avgRed, avgGreen;
    /** 窝轮条款（腾讯源给出） */
    public String kind, maturity;
    public Double ratio, strike, premium, lot;
    public String src;
    public long ts;

    public Quote(String name, double price, Double prev, Double open,
                 Double high, Double low, String src) {
        this(name, price, prev, open, high, low, src, null, null);
    }

    public Quote(String name, double price, Double prev, Double open,
                 Double high, Double low, String src, Double amount, Double volume) {
        this.name = name;
        this.price = price;
        this.prev = prev;
        this.open = open;
        this.high = high;
        this.low = low;
        this.amount = amount;
        this.volume = volume;
        this.src = src;
        this.ts = System.currentTimeMillis();
        if (prev != null && prev > 0) {
            this.chg = price - prev;
            this.pct = chg / prev * 100.0;
        }
        computeAvg();
    }

    /** 实时均价=成交额÷成交量；需>0且落在当日低99%~高101%内，否则不显示 */
    private void computeAvg() {
        if (amount == null || volume == null || amount <= 0 || volume <= 0) return;
        double a = amount / volume;
        if (!(a > 0) || a >= 1e6) return;
        if (low != null && a < low * 0.99) return;
        if (high != null && a > high * 1.01) return;
        avg = a;
        avgRed = a / AVG_K;
        avgGreen = a * AVG_K;
    }

    public boolean isWarrant() { return "Call".equals(kind) || "Put".equals(kind); }
}
