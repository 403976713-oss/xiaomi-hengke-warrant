package com.workbuddy.xhw;

import android.content.Context;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

/** HKEX 全市场轮证表 → 小米轮证池（照抄 pool.py 的筛选口径）。 */
final class WarrantPool {
    private static final String URL = "https://www.hkex.com.hk/eng/dwrc/search/dwFullList.csv";

    static class Warrant {
        String code, issuer, kind, maturity;
        double strike, ratio, toCsv;
        Double ivCsv;
        Double oshare, issueSize;
        int remain;
    }

    private final Context ctx;
    private final File dataDir;
    private final File cache;

    WarrantPool(Context ctx, File dataDir) {
        this.ctx = ctx;
        this.dataDir = dataDir;
        if (!dataDir.exists()) dataDir.mkdirs();
        this.cache = new File(dataDir, "pool.json");
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (Exception ignored) {}
    }
    private static void put(JSONArray a, Object v) {
        try { a.put(v); } catch (Exception ignored) {}
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /** 读缓存；没有就用随包附带的种子缓存（首次离线也能看到轮证条）。 */
    private JSONObject readCache() {
        File f = cache.exists() ? cache : null;
        if (f == null) {
            try {
                byte[] raw = readAsset("pool_seed.json");
                JSONObject seed = new JSONObject(new String(raw, "UTF-8"));
                put(seed, "built", today());
                writeJson(seed);
                return seed;
            } catch (Exception e) {
                return null;
            }
        }
        if (f.length() > 64L * 1024 * 1024) return null;
        try {
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = ctx.getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** 直接从随包种子读池，作为缓存失效时的可靠兜底。 */
    private List<Warrant> seedList() {
        try {
            JSONObject seed = new JSONObject(new String(readAsset("pool_seed.json"), "UTF-8"));
            return toList(seed.optJSONArray("pool"));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private void writeJson(JSONObject o) {
        try {
            File tmp = new File(dataDir, "pool.json.tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8")) {
                w.write(o.toString());
            }
            if (cache.exists() && !cache.delete()) return;
            tmp.renameTo(cache);
        } catch (Exception ignored) {}
    }

    private static Double num(String s) {
        if (s == null) return null;
        String v = s.trim().replace(",", "").replace("%", "");
        if (v.isEmpty() || v.equals("-") || v.equals("N/A") || v.equals("NA")) return null;
        try { return Double.parseDouble(v); } catch (Exception e) { return null; }
    }

    private static String ukey(String s) {
        String v = s == null ? "" : s.trim();
        if (v.toLowerCase(Locale.US).startsWith("hk")) v = v.substring(2);
        if (v.matches("\\d+")) {
            while (v.length() < 5) v = "0" + v;
        }
        return v;
    }

    private static String parseDate(String s) {
        if (s == null) return null;
        for (String fmt : new String[]{"dd-MM-yyyy", "yyyy-MM-dd", "dd/MM/yyyy"}) {
            try {
                Date d = new SimpleDateFormat(fmt, Locale.US).parse(s.trim());
                return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static int daysBetween(String ymd, String today) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            return (int) ((f.parse(today).getTime() - f.parse(ymd).getTime()) / 86400000L);
        } catch (Exception e) {
            return -9999;
        }
    }

    private JSONObject parseCsv(File csv, int minDays, double minTurnover, String underlying) {
        JSONArray pool = new JSONArray();
        JSONObject meta = new JSONObject();
        put(meta, "built", today());
        put(meta, "csv", csv.getName());
        put(meta, "u", underlying);
        put(meta, "underlyings", underlying);
        put(meta, "min_days", minDays);
        put(meta, "min_turnover", minTurnover);
        int nCall = 0, nPut = 0;
        try {
            Charset cs = Charset.forName("UTF-16");
            List<String> lines = Files.readAllLines(csv.toPath(), cs);
            for (int i = 2; i < lines.size(); i++) {
                String[] r = lines.get(i).split("\t", -1);
                if (r.length < 21) continue;
                if (!underlying.equals(ukey(r[2]))) continue;
                String cp = r[3] == null ? "" : r[3].trim();
                String kind = cp.startsWith("Call") ? "Call" : (cp.startsWith("Put") ? "Put" : null);
                if (kind == null) continue;
                String mat = parseDate(r[6]);
                if (mat == null) continue;
                Double strike = num(r[8]), ratio = num(r[9]);
                if (strike == null || ratio == null || strike <= 0 || ratio <= 0) continue;
                int remain = daysBetween(mat, today());
                double to = num(r[18]) == null ? 0 : num(r[18]);
                JSONObject w = new JSONObject();
                put(w, "u", underlying);
                put(w, "code", r[0] == null ? "" : r[0].trim());
                put(w, "issuer", r[1] == null ? "" : r[1].trim());
                put(w, "kind", kind);
                put(w, "strike", strike);
                put(w, "ratio", ratio);
                put(w, "maturity", mat);
                put(w, "remain", remain);
                put(w, "to_csv", to);
                put(w, "iv_csv", num(r[13]));
                put(w, "oshare", num(r[11]));
                put(w, "issue_size", num(r[10]));
                if (remain < minDays || to < minTurnover) continue;
                put(pool, w);
                if ("Call".equals(kind)) nCall++; else nPut++;
            }
        } catch (Exception ignored) {}
        put(meta, "n_call", nCall);
        put(meta, "n_put", nPut);
        JSONObject out = new JSONObject();
        put(out, "meta", meta);
        put(out, "pool", pool);
        return out;
    }

    private static List<Warrant> toList(JSONArray arr) {
        List<Warrant> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Warrant w = new Warrant();
            w.code = o.optString("code", "");
            w.issuer = o.optString("issuer", "");
            w.kind = o.optString("kind", "");
            w.maturity = o.optString("maturity", "");
            w.strike = o.optDouble("strike", 0);
            w.ratio = o.optDouble("ratio", 0);
            w.toCsv = o.optDouble("to_csv", 0);
            w.ivCsv = o.has("iv_csv") && !o.isNull("iv_csv") ? o.optDouble("iv_csv") : null;
            w.oshare = o.has("oshare") && !o.isNull("oshare") ? o.optDouble("oshare") : null;
            w.issueSize = o.has("issue_size") && !o.isNull("issue_size") ? o.optDouble("issue_size") : null;
            w.remain = o.optInt("remain", 0);
            if (!w.code.isEmpty() && w.strike > 0 && w.ratio > 0) out.add(w);
        }
        return out;
    }

    /**
     * 返回 {list, note}；force=true 时强制重下 HKEX 表。
     * underlying 为标的港股短码（如 01810）；指数/美股/A股传空串，返回空池。
     */
    Object[] load(ConfigStore cfg, boolean force, String underlying) {
        if (underlying == null || underlying.isEmpty()) {
            return new Object[]{new ArrayList<Warrant>(), ""};
        }
        JSONObject cached = readCache();
        int minDays = cfg.warrantInt("min_days", 60);
        double minTurnover = cfg.warrantDouble("min_turnover", 1000.0);
        boolean fresh = cached != null && today().equals(cached.optString("built", ""))
                && underlying.equals(cached.optString("u", "01810"));
        List<Warrant> cachedList = cached == null ? new ArrayList<>() : toList(cached.optJSONArray("pool"));
        if (!force && fresh && !cachedList.isEmpty()) {
            return new Object[]{cachedList, ""};
        }
        // 需要联网更新：先尝试 HKEX（全市场表，按标的筛选）
        if (force) {
            try {
                File f = newestCsv();
                if (f == null || force) {
                    // 30s 会把参数线程堵死，降到 15s；文件仍走校验
                    byte[] raw = HttpUtil.get(URL, null, 15000);
                    if (raw.length < 100000 || raw.length > 32L * 1024 * 1024) {
                        throw new IOException("HKEX 返回数据异常：" + raw.length + " 字节");
                    }
                    f = new File(dataDir, "hkex_" + new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()) + ".csv");
                    try (OutputStream out = new FileOutputStream(f)) { out.write(raw); }
                }
                JSONObject built = parseCsv(f, minDays, minTurnover, underlying);
                List<Warrant> list = toList(built.optJSONArray("pool"));
                if (!list.isEmpty()) {
                    writeJson(built);
                    return new Object[]{list, ""};
                }
            } catch (Exception ignored) {}
        }
        // 该标的无在线轮证：小米用随包种子兜底；其它标的回退自身缓存或空
        if ("01810".equals(underlying)) {
            List<Warrant> seedList = seedList();
            if (!seedList.isEmpty()) return new Object[]{seedList, "轮证池使用内置种子缓存"};
        }
        if (!cachedList.isEmpty()) return new Object[]{cachedList, "轮证池沿用旧缓存"};
        return new Object[]{new ArrayList<Warrant>(), "该标的无港股轮证"};
    }

    /** 本地最新的 HKEX 全市场 CSV（有则复用，避免重复下载）。 */
    private File newestCsv() {
        File[] fs = dataDir.listFiles((dir, name) -> name.startsWith("hkex_") && name.endsWith(".csv"));
        if (fs == null || fs.length == 0) return null;
        Arrays.sort(fs, (a, b) -> b.getName().compareTo(a.getName()));
        return fs[0];
    }
}
