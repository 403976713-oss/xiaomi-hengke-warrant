package com.workbuddy.xhw;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.Map;

/** 轻量 HTTP 工具：支持指定编码（新浪/腾讯是 GBK）与 Referer 头。 */
final class HttpUtil {
    private static final String UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";
    private static final int MAX = 4 * 1024 * 1024;

    private HttpUtil() {}

    /** GET 返回字节流；headers 可含 Referer / User-Agent；超时毫秒。
     *  连接超时取 timeoutMs 上限 5s，读超时用 timeoutMs；禁止 https→http 降级跳转。 */
    static byte[] get(String url, Map<String, String> headers, int timeoutMs) throws IOException {
        String target = url;
        for (int hop = 0; hop < 3; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(Math.min(timeoutMs, 5000));
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", UA_WEB);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            try {
                int code = conn.getResponseCode();
                // 手动跟随重定向，但拒绝 https→http 降级，防中间人剥离加密
                if (code == 301 || code == 302 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) throw new IOException("HTTP " + code + " 无地址");
                    java.net.URI from = java.net.URI.create(target);
                    java.net.URI to = from.resolve(loc);
                    if ("https".equalsIgnoreCase(from.getScheme()) && !"https".equalsIgnoreCase(to.getScheme())) {
                        throw new IOException("拒绝 https→http 降级跳转");
                    }
                    target = to.toString();
                    continue;
                }
                if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                InputStream in = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX) throw new IOException("响应过大");
                    bos.write(buf, 0, n);
                }
                in.close();
                return bos.toByteArray();
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    static String getText(String url, String charset, Map<String, String> headers, int timeoutMs) throws IOException {
        byte[] raw = get(url, headers, timeoutMs);
        return new String(raw, Charset.forName(charset));
    }

    /** 有限数：NaN/Infinity/解析失败 → null */
    static Double finite(String x) {
        if (x == null) return null;
        try {
            double v = Double.parseDouble(x.trim());
            return (v == v && Math.abs(v) < 1e15) ? v : null;
        } catch (Exception e) {
            return null;
        }
    }
}
