package com.workbuddy.xhw;

/** 窝轮 BS 定价 / IV 反推 / 预判，照抄 pricing.py（r=4%、无股息）。 */
public final class Pricing {
    public static final double R = 0.04;
    private static final double HI_SIGMA = 5.0;
    private static final double LO_SIGMA = 1e-4;

    private Pricing() {}

    /** Abramowitz-Stegun 7.1.26 erf 近似，最大误差约 1.5e-7，足够 IV 二分。 */
    private static double erf(double x) {
        boolean neg = x < 0;
        double t = 1.0 / (1.0 + 0.3275911 * Math.abs(x));
        double y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t
                - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return neg ? -y : y;
    }

    private static double phi(double x) { return 0.5 * (1.0 + erf(x / Math.sqrt(2.0))); }

    private static String kind(String k) {
        if (k == null) return null;
        String s = k.trim().toLowerCase(java.util.Locale.US);
        return "call".equals(s) ? "Call" : ("put".equals(s) ? "Put" : null);
    }

    private static double[] d1d2(double s, double k, double t, double sigma) {
        if (s <= 0 || k <= 0 || t <= 0 || sigma <= 0) return null;
        double v = sigma * Math.sqrt(t);
        if (v <= 0) return null;
        double d1 = (Math.log(s / k) + (R + 0.5 * sigma * sigma) * t) / v;
        return new double[]{d1, d1 - v};
    }

    public static double bsPrice(double s, double k, double t, double sigma, String kind) {
        String kk = kind(kind);
        if (kk == null) return 0;
        double[] d = d1d2(s, k, t, sigma);
        if (d == null) return 0;
        if ("Call".equals(kk)) return s * phi(d[0]) - k * Math.exp(-R * t) * phi(d[1]);
        return k * Math.exp(-R * t) * phi(-d[1]) - s * phi(-d[0]);
    }

    public static double bsDelta(double s, double k, double t, double sigma, String kind) {
        String kk = kind(kind);
        if (kk == null) return 0;
        double[] d = d1d2(s, k, t, sigma);
        if (d == null) return 0;
        return "Call".equals(kk) ? phi(d[0]) : phi(d[0]) - 1.0;
    }

    /** 二分反推隐含波动率；无解返回 null。 */
    public static Double impliedIv(double s, double k, double t, double pricePerShare, String kind) {
        String kk = kind(kind);
        if (kk == null || pricePerShare <= 0 || s <= 0 || k <= 0 || t <= 0) return null;
        double cap = "Call".equals(kk) ? s : k * Math.exp(-R * t);
        if (pricePerShare > cap * 1.5) return null;
        double floor = bsPrice(s, k, t, LO_SIGMA, kk);
        if (pricePerShare < floor * 0.999) return null;
        double lo = LO_SIGMA, hi = HI_SIGMA;
        for (int i = 0; i < 80; i++) {
            double mid = 0.5 * (lo + hi);
            double val = bsPrice(s, k, t, mid, kk);
            if (Math.abs(val - pricePerShare) < 1e-7) return mid;
            if (val > pricePerShare) hi = mid; else lo = mid;
        }
        return 0.5 * (lo + hi);
    }

    public static Double effLeverage(double delta, double s, double wprice, double ratio) {
        double cost = wprice * ratio;
        if (cost <= 0 || s <= 0) return null;
        return Math.abs(delta) * s / cost;
    }

    public static Double predictPrice(double sNew, double k, double remainDays,
                                      Double sigma, String kind, double ratio) {
        String kk = kind(kind);
        if (kk == null || ratio <= 0 || sigma == null || sigma <= 0) return null;
        if (remainDays <= 0) {
            double intrinsic = "Call".equals(kk) ? Math.max(sNew - k, 0) : Math.max(k - sNew, 0);
            return intrinsic / ratio;
        }
        return bsPrice(sNew, k, remainDays / 365.0, sigma, kk) / ratio;
    }

    public static Double breakeven(double k, double wprice, double ratio, String kind) {
        String kk = kind(kind);
        if (kk == null || ratio == 0) return null;
        double perShare = wprice * ratio;
        return "Call".equals(kk) ? k + perShare : k - perShare;
    }
}
