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
    // 缓存结构版本：v1.9 起轮证条目带 delta_csv/iv_csv，旧缓存无这些字段会导致新选法不生效。
    // 版本不匹配即作废、用随包新种子重建，确保升级后立即按新口径选优。
    private static final int CACHE_SCHEMA = 2;

    static class Warrant {
        String code, issuer, kind, maturity, u;
        double strike, ratio, toCsv;
        Double ivCsv;
        Double deltaCsv;   // HKEX 列12 Delta%（每轮Δ×100）；每股Δ=(deltaCsv/100)×换股比
        Double oshare, issueSize;
        int remain;
    }

    private final Context ctx;
    private final File dataDir;

    WarrantPool(Context ctx, File dataDir) {
        this.ctx = ctx;
        this.dataDir = dataDir;
        if (!dataDir.exists()) dataDir.mkdirs();
    }

    /** 缓存文件按标的隔离：每只股票一个池，杜绝切换标的时串用上一只的轮证。 */
    private File cacheFile(String underlying) {
        String safe = underlying == null ? "" : underlying.replaceAll("[^0-9a-zA-Z]", "");
        if (safe.isEmpty()) safe = "unknown";
        return new File(dataDir, "pool_" + safe + ".json");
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

    /** 读指定标的的缓存（按标的隔离，绝不读回别的股票的池）。 */
    private JSONObject readCache(String underlying) {
        File f = cacheFile(underlying);
        if (!f.exists()) return null;
        if (f.length() > 64L * 1024 * 1024) return null;
        try {
            JSONObject d = new JSONObject(new String(Files.readAllBytes(f.toPath()), "UTF-8"));
            // 版本校验：旧版缓存没有 delta_csv/iv_csv，结构版本不符则作废重建，
            // 否则升级后当天非 force 会一直复用旧缓存、新选法不生效。
            if (d.optInt("schema", 0) != CACHE_SCHEMA) return null;
            // 双保险：缓存内每一条都必须属于该标的，否则整份作废
            JSONArray arr = d.optJSONArray("pool");
            if (arr == null || arr.length() == 0) return null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject w = arr.optJSONObject(i);
                if (w == null) continue;
                String wu = w.optString("u", "");
                if (!wu.isEmpty() && !underlying.equals(ukey(wu))) return null;
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** 首次离线：把随包种子中属于该标的的轮证初始化为其专属缓存（覆盖 74 个常用港股）。 */
    private void initSeedCache(String underlying) {
        try {
            JSONObject seed = new JSONObject(new String(readAsset("pool_seed.json"), "UTF-8"));
            JSONArray all = seed.optJSONArray("pool");
            JSONArray mine = new JSONArray();
            for (int i = 0; all != null && i < all.length(); i++) {
                JSONObject w = all.optJSONObject(i);
                if (w != null && underlying.equals(ukey(w.optString("u", "")))) put(mine, w);
            }
            if (mine.length() == 0) return;
            JSONObject out = new JSONObject();
            put(out, "schema", CACHE_SCHEMA);
            put(out, "built", today());
            put(out, "seed", true);
            put(out, "pool", mine);
            writeJson(out, underlying);
        } catch (Exception ignored) {}
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = ctx.getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** 从随包种子按标的取池，作为缓存失效/下载失败时的可靠兜底。 */
    private List<Warrant> seedList(String underlying) {
        try {
            JSONObject seed = new JSONObject(new String(readAsset("pool_seed.json"), "UTF-8"));
            JSONArray all = seed.optJSONArray("pool");
            JSONArray mine = new JSONArray();
            for (int i = 0; all != null && i < all.length(); i++) {
                JSONObject w = all.optJSONObject(i);
                if (w != null && underlying.equals(ukey(w.optString("u", "")))) put(mine, w);
            }
            return toList(mine);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private void writeJson(JSONObject o, String underlying) {
        try {
            File target = cacheFile(underlying);
            File tmp = new File(dataDir, target.getName() + ".tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8")) {
                w.write(o.toString());
            }
            if (target.exists() && !target.delete()) return;
            tmp.renameTo(target);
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
                put(w, "delta_csv", num(r[12]));   // 列12 Delta%（每轮Δ×100）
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
        put(out, "schema", CACHE_SCHEMA);
        put(out, "built", today());   // 顶层也写一份，供 readCache 的 fresh 判断使用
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
            w.u = o.optString("u", "");
            w.code = o.optString("code", "");
            w.issuer = o.optString("issuer", "");
            w.kind = o.optString("kind", "");
            w.maturity = o.optString("maturity", "");
            w.strike = o.optDouble("strike", 0);
            w.ratio = o.optDouble("ratio", 0);
            w.toCsv = o.optDouble("to_csv", 0);
            w.ivCsv = o.has("iv_csv") && !o.isNull("iv_csv") ? o.optDouble("iv_csv") : null;
            w.deltaCsv = o.has("delta_csv") && !o.isNull("delta_csv") ? o.optDouble("delta_csv") : null;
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
        int minDays = cfg.warrantInt("min_days", 60);
        double minTurnover = cfg.warrantDouble("min_turnover", 1000.0);

        // 0) 首次切到该标的：随包种子先落地成专属缓存，保证秒出（HKEX 下载慢也不空白）
        if (readCache(underlying) == null) initSeedCache(underlying);

        // 1) 本标的专属缓存（已按标的隔离 + 逐条校验归属），当天且非强制则直接用
        JSONObject cached = readCache(underlying);
        List<Warrant> cachedList = cached == null ? new ArrayList<>() : toList(cached.optJSONArray("pool"));
        boolean fresh = cached != null && today().equals(cached.optString("built", ""));
        if (!force && fresh && !cachedList.isEmpty()) {
            return new Object[]{cachedList, Boolean.TRUE.equals(cached.optBoolean("seed")) ? "轮证池使用内置种子" : ""};
        }

        // 2) 需要更新：优先用本地 HKEX 全市场表按本标的筛（无需重下），force 时才联网重下
        File csv = newestCsv();
        if (force || csv == null) {
            // HKEX 单文件约 1.7MB，移动端 15s 容易超时；放宽到 25s 并重试一次。
            // 失败也不慌：步骤 0 已让种子落地，此处失败直接沿用种子池。
            for (int attempt = 0; attempt < 2 && csv == null; attempt++) {
                try {
                    byte[] raw = HttpUtil.get(URL, null, 25000);
                    if (raw.length < 100000 || raw.length > 32L * 1024 * 1024) {
                        throw new IOException("HKEX 返回数据异常：" + raw.length + " 字节");
                    }
                    // eng 版（chi 版返回空表），文件名与每日优选口径一致
                    csv = new File(dataDir, "hkex_dwFullList_"
                            + new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()) + "_eng.csv");
                    try (OutputStream out = new FileOutputStream(csv)) { out.write(raw); }
                } catch (Exception ignored) {
                    csv = null;
                }
            }
        }
        if (csv != null) {
            JSONObject built = parseCsv(csv, minDays, minTurnover, underlying);
            List<Warrant> list = toList(built.optJSONArray("pool"));
            if (!list.isEmpty()) {
                writeJson(built, underlying);
                return new Object[]{list, ""};
            }
        }

        // 3) 随包种子兜底（覆盖 74 个常用港股，含腾讯 00700），并初始化为其专属缓存
        List<Warrant> seedList = seedList(underlying);
        if (!seedList.isEmpty()) {
            initSeedCache(underlying);
            return new Object[]{seedList, "轮证池使用内置种子缓存"};
        }

        // 4) 该标的当天缓存（即使不新鲜）也只用它自己的，绝不串回别的股票
        if (!cachedList.isEmpty()) return new Object[]{cachedList, "轮证池沿用旧缓存"};

        // 5) 真的没有：返回空池，界面显示"—"，不再错误显示小米的轮证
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
