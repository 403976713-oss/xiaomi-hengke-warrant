package com.workbuddy.xhw;

import java.io.*;
import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 配置存储：照搬桌面 config.json 的口径。标的为可变股票列表（最多 10 只），
 * 默认仍为「恒生科技指数 + 小米集团」以保证初始界面不变。
 * config.json 放应用私有 data 目录，原子写盘；每次读取前重载，避免服务/界面看到旧值。
 */
final class ConfigStore {
    static final String IDX = "hkHSTECH";
    static final String STOCK = "hk01810";
    static final int MAX_STOCKS = 10;

    static class Stock {
        String code, name;
        Map<String, Map<String, Boolean>> alerts = new LinkedHashMap<>();
    }

    private final File path;
    private JSONObject cfg;
    /** 上次读盘时文件的 mtime；未变化则不重复读整个 JSON（提醒检查每 5 秒会高频调用） */
    private long loadedMtime = Long.MIN_VALUE;

    ConfigStore(File dir) {
        if (!dir.exists()) dir.mkdirs();
        path = new File(dir, "config.json");
        cfg = load();
        loadedMtime = path.exists() ? path.lastModified() : 0;
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (Exception ignored) {}
    }
    private static void put(JSONArray a, Object v) {
        try { a.put(v); } catch (Exception ignored) {}
    }

    private JSONObject defaultAlerts(boolean index) {
        JSONObject pa = new JSONObject();
        for (String p : ParamCalc.PERIODS) {
            JSONObject po = new JSONObject();
            for (String nm : ParamCalc.PARAM_NAMES) {
                boolean on = false;
                if (p.equals("日K")) {
                    if (index) {
                        on = nm.equals("极上轨") || nm.equals("上轨") || nm.equals("5均")
                                || nm.equals("10均") || nm.equals("20均") || nm.equals("250均")
                                || nm.equals("下轨") || nm.equals("极下轨");
                    } else {
                        on = nm.equals("5明") || nm.equals("5均") || nm.equals("10均")
                                || nm.equals("30均") || nm.equals("60均") || nm.equals("120均")
                                || nm.equals("250明") || nm.equals("下轨") || nm.equals("极下轨");
                    }
                } else if (p.equals("周K") && !index && nm.equals("极上轨")) {
                    on = true;
                }
                put(po, nm, on);
            }
            put(pa, p, po);
        }
        return pa;
    }

    private JSONObject defaults() {
        JSONObject d = new JSONObject();
        JSONArray stocks = new JSONArray();
        JSONObject idx = new JSONObject();
        put(idx, "code", IDX);
        put(idx, "name", "恒生科技指数");
        put(idx, "param_alerts", defaultAlerts(true));
        put(stocks, idx);
        JSONObject stk = new JSONObject();
        put(stk, "code", STOCK);
        put(stk, "name", "小米集团－Ｗ");
        put(stk, "param_alerts", defaultAlerts(false));
        put(stocks, stk);
        put(d, "stocks", stocks);
        put(d, "refresh_sec", 5);
        put(d, "alert_near_pct", 0.002);
        put(d, "alert_hold", 5);
        put(d, "underlying", STOCK);
        JSONObject af = new JSONObject();
        put(af, "enabled", true);
        put(af, "at", "08:30");
        put(af, "retry_min", 5);
        put(d, "auto_fetch", af);

        JSONObject grid = new JSONObject();
        put(grid, "upper", 31.0); put(grid, "lower", 24.0);
        put(grid, "shares", 22000); put(grid, "keep", 10000);
        put(grid, "buy", 0); put(grid, "base_src", "prev");
        put(grid, "step", 0.75); put(grid, "lot", 200);
        put(d, "grid", grid);
        JSONObject pulse = new JSONObject();
        put(pulse, "window", 30); put(pulse, "back_pct", 1.0);
        put(d, "pulse", pulse);
        JSONObject zt = new JSONObject();
        put(zt, "per_share", 200);
        JSONObject qty = new JSONObject();
        put(qty, "up20", 5); put(qty, "up10", 5); put(qty, "up0", 10);
        put(qty, "mid", 10); put(qty, "dn0", 20); put(qty, "dn10", 10); put(qty, "dn20", 10);
        put(zt, "qty", qty);
        JSONObject en = new JSONObject();
        put(en, "日K", true); put(en, "周K", true); put(en, "月K", true);
        put(zt, "enabled", en);
        put(zt, "traded", new JSONObject());
        put(d, "zhengt", zt);
        return d;
    }

    private JSONObject read() {
        if (!path.exists() || path.length() > 8L * 1024 * 1024) return null;
        try (Reader r = new InputStreamReader(new FileInputStream(path), "UTF-8")) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
            return new JSONObject(sb.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private JSONObject load() {
        JSONObject o = read();
        return o != null ? o : defaults();
    }

    private synchronized void reloadIfChanged() {
        long m = path.exists() ? path.lastModified() : 0;
        if (m == loadedMtime) return;
        JSONObject o = read();
        if (o != null) {
            cfg = o;
            loadedMtime = m;
        }
    }

    synchronized void save() {
        try {
            File tmp = new File(path.getParentFile(), "config.json.tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8")) {
                w.write(cfg.toString());
            }
            if (path.exists() && !path.delete()) return;
            if (tmp.renameTo(path)) {
                loadedMtime = path.lastModified();
            } else {
                // rename 失败时兜底复制，保证配置不丢
                try (InputStream in = new FileInputStream(tmp);
                     OutputStream out = new FileOutputStream(path)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                if (!tmp.delete()) { /* 忽略 */ }
                loadedMtime = path.lastModified();
            }
        } catch (Exception ignored) {}
    }

    // ---------------- 股票与提醒 ----------------
    /** 是否指数代码（港股字母后缀，如 hkHSTECH）。 */
    static boolean isIndexCode(String code) {
        if (code == null) return false;
        return IDX.equals(code);
    }

    /** 可变股票列表：按配置顺序返回，最多 MAX_STOCKS 只；空则回退默认两只。 */
    List<Stock> stocks() {
        reloadIfChanged();
        List<Stock> out = new ArrayList<>();
        JSONArray arr = cfg.optJSONArray("stocks");
        if (arr != null) {
            for (int i = 0; i < arr.length() && out.size() < MAX_STOCKS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String code = o.optString("code", "");
                if (code == null || code.trim().isEmpty()) continue;
                Stock s = new Stock();
                s.code = code;
                s.name = o.optString("name", code);
                JSONObject pa = o.optJSONObject("param_alerts");
                for (String p : ParamCalc.PERIODS) {
                    Map<String, Boolean> pm = new LinkedHashMap<>();
                    JSONObject po = pa == null ? null : pa.optJSONObject(p);
                    for (String nm : ParamCalc.PARAM_NAMES) {
                        pm.put(nm, po == null || !po.has(nm) || po.optBoolean(nm, false));
                    }
                    s.alerts.put(p, pm);
                }
                out.add(s);
            }
        }
        if (out.isEmpty()) {
            // 兜底：配置里没有有效股票时补回默认两只，其它配置（网格/提醒等）原样保留
            JSONObject def = defaults();
            JSONArray darr = def.optJSONArray("stocks");
            put(cfg, "stocks", darr);
            put(cfg, "current", STOCK);
            save();
            for (int i = 0; i < darr.length(); i++) {
                JSONObject o = darr.optJSONObject(i);
                Stock s = new Stock();
                s.code = o.optString("code");
                s.name = o.optString("name");
                JSONObject pa = o.optJSONObject("param_alerts");
                for (String p : ParamCalc.PERIODS) {
                    Map<String, Boolean> pm = new LinkedHashMap<>();
                    JSONObject po = pa == null ? null : pa.optJSONObject(p);
                    for (String nm : ParamCalc.PARAM_NAMES) {
                        pm.put(nm, po == null || po.optBoolean(nm, false));
                    }
                    s.alerts.put(p, pm);
                }
                out.add(s);
            }
        }
        return out;
    }

    /** 原子保存股票列表（顺序即切换顺序）。 */
    void setStocks(List<Stock> list) {
        reloadIfChanged();
        JSONArray arr = new JSONArray();
        for (Stock s : list) {
            if (arr.length() >= MAX_STOCKS) break;
            if (s == null || s.code == null || s.code.trim().isEmpty()) continue;
            JSONObject o = new JSONObject();
            put(o, "code", s.code);
            put(o, "name", s.name == null || s.name.isEmpty() ? s.code : s.name);
            JSONObject pa = (s.alerts == null || s.alerts.isEmpty())
                    ? defaultAlerts(isIndexCode(s.code)) : alertsJson(s.alerts);
            put(o, "param_alerts", pa);
            put(arr, o);
        }
        put(cfg, "stocks", arr);
        // 若当前选中股被删掉，回退到默认标的
        String cur = cfg.optString("current", "");
        boolean still = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && o.optString("code").equals(cur)) { still = true; break; }
        }
        if (!still) put(cfg, "current", STOCK);
        save();
    }

    private static JSONObject alertsJson(Map<String, Map<String, Boolean>> alerts) {
        JSONObject pa = new JSONObject();
        for (Map.Entry<String, Map<String, Boolean>> e : alerts.entrySet()) {
            JSONObject po = new JSONObject();
            Map<String, Boolean> pm = e.getValue();
            if (pm != null) for (Map.Entry<String, Boolean> x : pm.entrySet()) put(po, x.getKey(), x.getValue());
            put(pa, e.getKey(), po);
        }
        return pa;
    }

    /** 当前选中的股票代码（持久化）。默认小米，保证初始界面不变。 */
    String currentCode() {
        reloadIfChanged();
        String c = cfg.optString("current", "");
        if (c == null || c.isEmpty()) return STOCK;
        for (Stock s : stocks()) if (s.code.equals(c)) return c;
        return STOCK;
    }

    void setCurrentCode(String code) {
        reloadIfChanged();
        put(cfg, "current", code);
        save();
    }

    /** 当前标的对应的 HKEX 轮证标的短码（5 位数字港股正股）；指数/美股/A股返回空。 */
    String warrantUnderlying() {
        String cur = currentCode();
        if (cur == null || !cur.toLowerCase(Locale.US).startsWith("hk")) return "";
        String body = cur.substring(2);
        return body.matches("\\d{5}") ? body : "";
    }

    boolean alertOn(String code, String period, String name) {
        for (Stock s : stocks()) {
            if (s.code.equals(code)) {
                Map<String, Boolean> pm = s.alerts.get(period);
                return pm != null && Boolean.TRUE.equals(pm.get(name));
            }
        }
        return false;
    }

    void setAlert(String code, String period, String name, boolean on) {
        reloadIfChanged();
        JSONArray arr = cfg.optJSONArray("stocks");
        if (arr == null) { arr = new JSONArray(); put(cfg, "stocks", arr); }
        JSONObject target = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && code.equals(o.optString("code"))) { target = o; break; }
        }
        if (target == null) {
            target = new JSONObject();
            put(target, "code", code);
            put(target, "name", code);
            put(target, "param_alerts", defaultAlerts(isIndexCode(code)));
            put(arr, target);
        }
        JSONObject pa = target.optJSONObject("param_alerts");
        if (pa == null) { pa = defaultAlerts(isIndexCode(code)); put(target, "param_alerts", pa); }
        JSONObject po = pa.optJSONObject(period);
        if (po == null) { po = new JSONObject(); put(pa, period, po); }
        put(po, name, on);
        save();
    }

    // ---------------- 顶栏 / 轮证 ----------------
    int refreshSec() {
        reloadIfChanged();
        int v = cfg.optInt("refresh_sec", 5);
        return (v >= 1 && v <= 3600) ? v : 5;
    }

    double nearPct() {
        reloadIfChanged();
        double v = cfg.optDouble("alert_near_pct", 0.002);
        return (v >= 0 && v <= 0.20 && v == v) ? v : 0.002;
    }

    void setAlertParams(double pct, int sec) {
        reloadIfChanged();
        if (pct < 0 || pct > 0.20 || !Double.isFinite(pct)) pct = 0.002;
        if (sec < 1 || sec > 3600) sec = 5;
        put(cfg, "alert_near_pct", pct);
        put(cfg, "refresh_sec", sec);
        save();
    }

    int alertHold() {
        reloadIfChanged();
        int v = cfg.optInt("alert_hold", 5);
        return (v >= 0 && v <= 10) ? v : 5;
    }

    String underlying() { return currentCode(); }

    boolean autoFetchEnabled() {
        reloadIfChanged();
        JSONObject af = cfg.optJSONObject("auto_fetch");
        return af == null || af.optBoolean("enabled", true);
    }

    String autoFetchAt() {
        reloadIfChanged();
        JSONObject af = cfg.optJSONObject("auto_fetch");
        return af == null ? "08:30" : af.optString("at", "08:30");
    }

    double warrantDouble(String key, double dft) {
        reloadIfChanged();
        double v = cfg.optDouble(key, dft);
        return (v == v && Double.isFinite(v)) ? v : dft;
    }

    int warrantInt(String key, int dft) {
        reloadIfChanged();
        int v = cfg.optInt(key, dft);
        return v == 0 ? dft : v;
    }

    JSONObject weights() {
        reloadIfChanged();
        JSONObject w = cfg.optJSONObject("weights");
        return w == null ? new JSONObject() : w;
    }

    // ---------------- 波段网格 ----------------
    JSONObject grid() {
        reloadIfChanged();
        JSONObject g = cfg.optJSONObject("grid");
        return g == null ? new JSONObject() : g;
    }

    void setGridField(String key, Object value) {
        reloadIfChanged();
        JSONObject g = cfg.optJSONObject("grid");
        if (g == null) { g = new JSONObject(); put(cfg, "grid", g); }
        put(g, key, value);
        save();
    }

    // ---------------- 实时均价交易 ----------------
    JSONObject pulse() {
        reloadIfChanged();
        JSONObject p = cfg.optJSONObject("pulse");
        return p == null ? new JSONObject() : p;
    }

    void setPulseField(String key, Object value) {
        reloadIfChanged();
        JSONObject p = cfg.optJSONObject("pulse");
        if (p == null) { p = new JSONObject(); put(cfg, "pulse", p); }
        put(p, key, value);
        save();
    }

    // ---------------- 正T网格 ----------------
    JSONObject zhengt() {
        reloadIfChanged();
        JSONObject z = cfg.optJSONObject("zhengt");
        return z == null ? new JSONObject() : z;
    }

    void setZhengtField(String key, Object value) {
        reloadIfChanged();
        JSONObject z = cfg.optJSONObject("zhengt");
        if (z == null) { z = new JSONObject(); put(cfg, "zhengt", z); }
        put(z, key, value);
        save();
    }

    void setZhengtQty(String key, int qty) {
        reloadIfChanged();
        JSONObject z = cfg.optJSONObject("zhengt");
        if (z == null) { z = new JSONObject(); put(cfg, "zhengt", z); }
        JSONObject q = z.optJSONObject("qty");
        if (q == null) { q = new JSONObject(); put(z, "qty", q); }
        put(q, key, Math.max(0, Math.min(100000, qty)));
        save();
    }

    void setZhengtTraded(String key, boolean on) {
        reloadIfChanged();
        JSONObject z = cfg.optJSONObject("zhengt");
        if (z == null) { z = new JSONObject(); put(cfg, "zhengt", z); }
        JSONObject t = z.optJSONObject("traded");
        if (t == null) { t = new JSONObject(); put(z, "traded", t); }
        if (on) put(t, key, true);
        else {
            try { t.remove(key); } catch (Exception ignored) {}
        }
        save();
    }

    boolean zhengtTraded(String key) {
        JSONObject t = zhengt().optJSONObject("traded");
        return t != null && t.optBoolean(key, false);
    }
}
