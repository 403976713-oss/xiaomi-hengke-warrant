package com.workbuddy.xhw;

import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 原项目 quotes.py 的 Java 移植：新浪 → 东财 → 腾讯三源接力。
 * 港股指数 hkHSTECH 走东财 124 段；窝轮条款只在腾讯源补齐。
 */
final class QuoteRepo {
    private static final String SINA_QT = "https://hq.sinajs.cn/list=";
    private static final String EM_ULIST = "https://push2.eastmoney.com/api/qt/ulist.np/get?ut=fa5fd1943c7b386f172d6893dbfba10b&secids="
            + "&fields=f1,f2,f3,f4,f5,f6,f12,f13,f14,f15,f16,f17,f18,f124";
    private static final String TX_QT = "https://qt.gtimg.cn/q=";

    private QuoteRepo() {}

    /** 行情请求代码归一：港股数字补 5 位/字母指数转大写；美股去掉交易所后缀；A股原样放行。
     *  2026-12-18 修复：旧版只认 hk/us，A股 sh/sz/bj 返回空被丢弃、美股带 .OQ/.N 后缀
     *  三源全不认，导致 A股/美股永远没现价。这里放行 A股、剥掉美股后缀。 */
    static String asHk(String symbol) {
        String s = symbol == null ? "" : symbol.trim();
        String low = s.toLowerCase(Locale.US);
        if (low.startsWith("us")) {
            String body = s.substring(2).trim();
            String up = body.toUpperCase(Locale.US);
            // 搜索结果存的是 usAAPL.OQ / usBRK.B.N，行情源只认纯 ticker
            if (up.endsWith(".OQ")) body = body.substring(0, body.length() - 3);
            else if (up.endsWith(".N") || up.endsWith(".O")) body = body.substring(0, body.length() - 2);
            if (body.matches("[A-Za-z0-9.\\-]{1,8}")) return "us" + body.toUpperCase(Locale.US);
            return "";
        }
        // A股：sh/sz/bj + 6 位数字，原样放行（东财/腾讯都认这个格式）
        if ((low.startsWith("sh") || low.startsWith("sz") || low.startsWith("bj"))
                && s.length() == 8 && s.substring(2).matches("\\d{6}")) {
            return low.substring(0, 2) + s.substring(2);
        }
        if (low.startsWith("hk")) s = s.substring(2).trim();
        if (s.matches("\\d{1,5}")) {
            StringBuilder b = new StringBuilder("hk");
            for (int i = s.length(); i < 5; i++) b.append('0');
            return b.append(s).toString();
        }
        if (s.matches("[A-Za-z]{2,8}")) return "hk" + s.toUpperCase(Locale.US);
        return "";
    }

    static String shortCode(String code) {
        String s = code == null ? "" : code.trim();
        String low = s.toLowerCase(Locale.US);
        // 2026-12-18：补 sh/sz/bj，否则 emSecid("sh600519") 会拼成 1.sh600519
        if (low.startsWith("hk") || low.startsWith("us")
                || low.startsWith("sh") || low.startsWith("sz") || low.startsWith("bj")) {
            return s.substring(2);
        }
        return s;
    }

    private static boolean isIndex(String code) {
        String b = shortCode(code);
        return b.matches("[A-Za-z]+");
    }

    private static boolean isUs(String code) {
        return code != null && code.toLowerCase(Locale.US).startsWith("us");
    }

    private static String sinaSym(String code) {
        if (isUs(code)) return "gb_" + shortCode(code).toLowerCase(Locale.US);
        if (code == null || !code.toLowerCase(Locale.US).startsWith("hk")) return "";
        return "rt_" + code;
    }

    private static String emSecid(String code) {
        if (code == null) return "";
        String c = code.toLowerCase(Locale.US);
        if (c.startsWith("hk")) return (isIndex(code) ? "124." : "116.") + shortCode(code);
        if (c.startsWith("us")) return "105." + shortCode(code).toUpperCase(Locale.US);
        if (c.startsWith("sh")) return "1." + shortCode(code);
        if (c.startsWith("sz")) return "0." + shortCode(code);
        return "";
    }

    /** 新浪：GBK、需 Referer；港股 rt_hk 字段 2开 3昨收 4高 5低 6现价 11额 12量。 */
    static Map<String, Quote> fetchSina(List<String> codes, int timeoutMs) {
        Map<String, Quote> out = new HashMap<>();
        Map<String, String> want = new LinkedHashMap<>();
        for (String c : codes) {
            String sym = sinaSym(c);
            if (!sym.isEmpty()) want.put(sym, c);
        }
        if (want.isEmpty()) return out;
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://finance.sina.com.cn");
        try {
            String text = HttpUtil.getText(SINA_QT + String.join(",", want.keySet()), "GBK", headers, timeoutMs);
            for (String line : text.split("\\r?\\n")) {
                int hq = line.indexOf("hq_str_"), eq = line.indexOf('=');
                if (hq < 0 || eq < 0) continue;
                String key = line.substring(hq + 7, eq).trim();
                String code = want.get(key);
                if (code == null) continue;
                int q1 = line.indexOf("=\"", eq), q2 = line.lastIndexOf('"');
                if (q1 < 0 || q2 <= q1) continue;
                String[] f = line.substring(q1 + 2, q2).split(",", -1);
                if (f.length < 13) continue;
                Double px = HttpUtil.finite(f[6]);
                if (px == null || px <= 0) continue;
                Quote q = new Quote(f.length > 1 && !f[1].isEmpty() ? f[1] : f[0], px,
                        HttpUtil.finite(f[3]), HttpUtil.finite(f[2]),
                        HttpUtil.finite(f[4]), HttpUtil.finite(f[5]), "sina",
                        HttpUtil.finite(f[11]), HttpUtil.finite(f[12]));
                out.put(code, q);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** 东财：JSON；港股正股/窝轮 116，港股指数 124，沪深A股 1/0，美股 105，必须按市场分组请求。 */
    static Map<String, Quote> fetchEm(List<String> codes, int timeoutMs) {
        Map<String, Quote> out = new HashMap<>();
        Map<String, Map<String, String>> groups = new LinkedHashMap<>();
        for (String c : codes) {
            String secid = emSecid(c);
            if (secid.isEmpty()) continue;
            int dot = secid.indexOf('.');
            if (dot < 0) continue;
            String prefix = secid.substring(0, dot + 1);
            groups.computeIfAbsent(prefix, k -> new LinkedHashMap<>()).put(secid, c);
        }
        for (Map.Entry<String, Map<String, String>> g : groups.entrySet()) {
            if (g.getValue().isEmpty()) continue;
            try {
                Map<String, String> headers = new HashMap<>();
                headers.put("Referer", "https://quote.eastmoney.com/");
                String url = EM_ULIST.replace("secids=", "secids=" + String.join(",", g.getValue().keySet()));
                String text = HttpUtil.getText(url, "UTF-8", headers, timeoutMs);
                JSONArray diff = new JSONObject(text).optJSONObject("data").optJSONArray("diff");
                if (diff == null) continue;
                for (int i = 0; i < diff.length(); i++) {
                    JSONObject d = diff.optJSONObject(i);
                    if (d == null) continue;
                    String key = d.opt("f13") + "." + d.opt("f12");
                    String code = g.getValue().get(key);
                    if (code == null) continue;
                    int dp = 3;
                    try {
                        int v = Integer.parseInt(String.valueOf(d.opt("f1")));
                        if (v >= 0 && v <= 10) dp = v;
                    } catch (Exception ignored) {}
                    double scale = Math.pow(10, dp);
                    Double px = scaled(d.opt("f2"), scale);
                    if (px == null || px <= 0) continue;
                    Quote q = new Quote(String.valueOf(d.opt("f14")), px,
                            scaled(d.opt("f18"), scale), scaled(d.opt("f17"), scale),
                            scaled(d.opt("f15"), scale), scaled(d.opt("f16"), scale), "em",
                            HttpUtil.finite(str(d.opt("f6"))), HttpUtil.finite(str(d.opt("f5"))));
                    out.put(code, q);
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Double scaled(Object o, double scale) {
        Double v = HttpUtil.finite(str(o));
        return v == null ? null : v / scale;
    }

    /** 腾讯：分号分隔；字段 1名 3现价 4昨收 5开 32涨跌% 33高 34低 36量 37额；窝轮 44比 45行使价 47到期 63购沽。 */
    static Map<String, Quote> fetchTencent(List<String> codes, int timeoutMs) {
        Map<String, Quote> out = new HashMap<>();
        for (int start = 0; start < codes.size(); start += 60) {
            List<String> chunk = codes.subList(start, Math.min(codes.size(), start + 60));
            List<String> syms = new ArrayList<>();
            for (String c : chunk) syms.add(c);
            try {
                String text = HttpUtil.getText(TX_QT + String.join(",", syms), "GBK", null, timeoutMs);
                for (String raw : text.split(";")) {
                    String line = raw.trim();
                    int eq = line.indexOf('=');
                    if (!line.startsWith("v_") || eq < 0) continue;
                    String code = line.substring(2, eq).trim();
                    String body = line.substring(eq + 1).trim();
                    if (body.length() >= 2 && body.startsWith("\"") && body.endsWith("\"")) {
                        body = body.substring(1, body.length() - 1);
                    }
                    String[] f = body.split("~", -1);
                    if (f.length < 20) continue;
                    Double px = HttpUtil.finite(f[3]);
                    if (px == null || px <= 0) continue;
                    Quote q = new Quote(f[1], px, HttpUtil.finite(f[4]), HttpUtil.finite(f[5]),
                            HttpUtil.finite(f[33]), HttpUtil.finite(f[34]), "tx",
                            HttpUtil.finite(f[37]), HttpUtil.finite(f[36]));
                    String qz = f[63] == null ? "" : f[63].trim();
                    if (qz.equals("QZ-CALL")) q.kind = "Call";
                    else if (qz.equals("QZ-PUT")) q.kind = "Put";
                    else if (q.name != null && q.name.contains("购")) q.kind = "Call";
                    else if (q.name != null && q.name.contains("沽")) q.kind = "Put";
                    if (qz.startsWith("QZ-")) {
                        q.ratio = HttpUtil.finite(f[44]);
                        q.strike = HttpUtil.finite(f[45]);
                        q.maturity = f[47] == null ? null : f[47].trim();
                        q.premium = HttpUtil.finite(f[39]);
                        q.lot = HttpUtil.finite(f[29]);
                    }
                    out.put(code, q);
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** 接力入口：已取到价的代码不再进下一个源；腾讯源额外补齐窝轮条款。 */
    static Map<String, Quote> fetchQuotes(List<String> codes, int timeoutMs) {
        Map<String, Quote> out = new LinkedHashMap<>();
        List<String> todo = new ArrayList<>();
        // 归一化代码 → 原始代码：界面按 currentCode(原始，如 usAAPL.OQ) 取价，
        // 轮证按 asHk(归一化) 取价，两者都要在结果里留一份键。
        Map<String, String> normToOrig = new LinkedHashMap<>();
        for (String c : codes) {
            String k = asHk(c);
            if (k.isEmpty()) continue;
            if (!normToOrig.containsKey(k)) normToOrig.put(k, c);
            if (!todo.contains(k)) todo.add(k);
        }
        Map<String, Quote> sina = fetchSina(todo, timeoutMs);
        for (Map.Entry<String, Quote> e : sina.entrySet()) out.put(e.getKey(), e.getValue());
        todo.removeAll(out.keySet());
        if (!todo.isEmpty()) {
            Map<String, Quote> em = fetchEm(todo, timeoutMs);
            for (Map.Entry<String, Quote> e : em.entrySet()) out.put(e.getKey(), e.getValue());
            todo.removeAll(out.keySet());
        }
        if (!todo.isEmpty()) out.putAll(fetchTencent(todo, timeoutMs));
        // 腾讯条款补齐：即便前两源已给出价格，轮证条款仍要取一次
        List<String> needTerms = new ArrayList<>();
        for (Quote q : out.values()) {
            if (q.isWarrant() && (q.ratio == null || q.strike == null || q.maturity == null)) {
                String code = null;
                for (Map.Entry<String, Quote> e : out.entrySet()) if (e.getValue() == q) { code = e.getKey(); break; }
                if (code != null) needTerms.add(code);
            }
        }
        if (!needTerms.isEmpty()) {
            Map<String, Quote> tx = fetchTencent(needTerms, timeoutMs);
            for (Map.Entry<String, Quote> e : tx.entrySet()) {
                Quote old = out.get(e.getKey()), fresh = e.getValue();
                if (old == null) continue;
                if (fresh.ratio != null) old.ratio = fresh.ratio;
                if (fresh.strike != null) old.strike = fresh.strike;
                if (fresh.maturity != null) old.maturity = fresh.maturity;
                if (fresh.kind != null) old.kind = fresh.kind;
                if (fresh.premium != null) old.premium = fresh.premium;
                if (fresh.lot != null) old.lot = fresh.lot;
            }
        }
        // 原始代码别名：归一化键(如 usAAPL)和原始键(如 usAAPL.OQ)都指向同一报价对象，
        // 这样界面按 currentCode 取、轮证按 asHk 取都能命中。
        for (Map.Entry<String, String> e : normToOrig.entrySet()) {
            String norm = e.getKey(), orig = e.getValue();
            if (norm.equals(orig)) continue;
            Quote q = out.get(norm);
            if (q != null) out.put(orig, q);
        }
        return out;
    }
}
