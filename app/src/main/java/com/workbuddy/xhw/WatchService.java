package com.workbuddy.xhw;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.*;

import java.io.File;
import java.util.*;
import java.util.concurrent.*;

import com.workbuddy.xhw.WarrantEngine.Row;

/** 前台服务：定时拉行情/参数、跑提醒状态机，并把快照发到 DataBus。
 *  参数线程与行情线程分离——K线回溯慢时不能把 5 秒行情刷新也堵死。 */
public class WatchService extends Service {
    public static final String ACTION_REFRESH = "com.workbuddy.xhw.REFRESH";
    public static final String ACTION_CONFIG = "com.workbuddy.xhw.CONFIG";
    private static final String CHANNEL = "xhw_watch";
    private static final int NOTIFY_ID = 20261204;

    private HandlerThread thread;      // 行情线程
    private Handler handler;
    private HandlerThread pthread;     // 参数线程
    private Handler pHandler;
    private ConfigStore cfg;
    private KlineRepo kline;
    private WarrantPool pool;
    private PulseEngine pulse;
    private final Map<String, ZhengT.State> ztStates = new HashMap<>();
    private ToneGenerator tone;
    private int failCount = 0;
    private String lastAutoFetchDay = "";
    private final Map<String, Long> lastBeep = new ConcurrentHashMap<>();
    /** stale 缓存强刷节流：每只股票 10 分钟最多强制回源一次 */
    private final Map<String, Long> lastForceRefresh = new ConcurrentHashMap<>();
    /** 上一次全量轮证代码集，quick 刷新时只更新其中成交额靠前的子集 */
    private volatile List<String> lastPoolCodes = new ArrayList<>();

    @Override
    public void onCreate() {
        super.onCreate();
        File data = new File(getFilesDir(), "data");
        cfg = new ConfigStore(data);
        kline = new KlineRepo(data);
        pool = new WarrantPool(this, data);
        pulse = new PulseEngine((side, qty, px, reason) -> {
            DataBus.lastSignal = String.format("%s %d股 @ %.3f · %s", side, qty, px, reason);
            beep();
        });
        thread = new HandlerThread("xhw-quote");
        thread.start();
        handler = new Handler(thread.getLooper());
        pthread = new HandlerThread("xhw-params");
        pthread.start();
        pHandler = new Handler(pthread.getLooper());
        try { tone = new ToneGenerator(AudioManager.STREAM_ALARM, 75); } catch (Exception ignored) {}
        startForeground(NOTIFY_ID, notification("盯盘启动，正在取数…"));
    }

    private Notification notification(String text) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "盯盘数据", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("股票网格交易")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void notifyText(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIFY_ID, notification(text));
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            pHandler.post(() -> {
                refreshParams(true);
                refreshQuotes(false);
            });
        } else if (intent != null && ACTION_CONFIG.equals(intent.getAction())) {
            // 切换股票：优先用缓存快速出数（无缓存的新股票会自动联网取一次），
            // 不做 force 全量重下，否则每切一次都要重下所有 K 线导致长时间空白。
            pHandler.post(() -> {
                refreshParams(false);
                refreshQuotes(false);
            });
        } else {
            pHandler.post(this::paramsLoop);
            handler.post(this::quoteLoop);
        }
        return START_STICKY;
    }

    private void beep() {
        try { if (tone != null) tone.startTone(ToneGenerator.TONE_PROP_BEEP, 220); } catch (Exception ignored) {}
    }

    // ---------------- 参数循环 ----------------
    private void paramsLoop() {
        try {
            refreshParams(false);
            autoFetchCheck();
        } catch (Throwable t) {
            DataBus.warrantNote = "参数线程异常：" + t.getMessage();
        } finally {
            pHandler.postDelayed(this::paramsLoop, 60_000);
        }
    }

    private void autoFetchCheck() {
        String at = cfg.autoFetchAt();
        String day = UsSession.bjDate();
        if (lastAutoFetchDay.equals(day) || !cfg.autoFetchEnabled()) return;
        String now = ParamCalc.nowBeijingHm();
        if (now.compareTo(at) < 0) return;
        lastAutoFetchDay = day;
        refreshParams(true);
    }

    private void refreshParams(boolean force) {
        DataBus.paramsBusy = true;
        DataBus.publish();
        // 基于旧快照合并：某只股票本次取数失败时保留它已有的数据，避免切过去一片空白
        Map<String, ParamCalc.Snap> snaps = new LinkedHashMap<>(DataBus.snaps);
        String err = "";
        List<ConfigStore.Stock> stocks = cfg.stocks();
        // 并行拉 K 线：串行时弱网下 10 只股票能把两个循环都堵住
        int n = Math.max(1, Math.min(4, stocks.size()));
        ExecutorService es = Executors.newFixedThreadPool(n);
        Map<String, Future<Object[]>> futs = new LinkedHashMap<>();
        for (ConfigStore.Stock st : stocks) {
            final String code = st.code;
            futs.put(code, es.submit(() -> kline.daily(code, force, 6000)));
        }
        Map<String, List<Bar>> barsByCode = new LinkedHashMap<>();
        List<String> staleCodes = new ArrayList<>();
        for (Map.Entry<String, Future<Object[]>> e : futs.entrySet()) {
            String code = e.getKey();
            try {
                Object[] r = e.getValue().get();
                if (!Boolean.TRUE.equals(r[0])) {
                    err = String.valueOf(r[2]);
                    continue;
                }
                @SuppressWarnings("unchecked") List<Bar> bars = (List<Bar>) r[1];
                barsByCode.put(code, bars);
                String src = String.valueOf(r[3]);
                // 按股票所属市场算会话归属日与盘中状态（美股用美东日历/收盘、A股港股用北京）
                int mkt = UsSession.marketIdx(code);
                String anchor = UsSession.anchorDate(mkt);
                boolean dayOpen = UsSession.isOpen(mkt);
                ParamCalc.Snap snap = ParamCalc.computeAll(bars, anchor, dayOpen, false);
                snap.src = src;
                snap.stamp = System.currentTimeMillis();
                snaps.put(code, snap);
                if ("stale".equals(src) && !force) staleCodes.add(code);
            } catch (Exception ex) {
                err = ex.getClass().getSimpleName() + ":" + ex.getMessage();
            }
        }
        es.shutdown();
        if (!snaps.isEmpty()) DataBus.snaps = snaps;
        // 当前股票的 ATR 步进（波段网格口径保留）——直接复用上面已取到的 bars，不再二次读缓存
        String cur = cfg.currentCode();
        List<Bar> curBars = barsByCode.get(cur);
        if (curBars == null || curBars.isEmpty()) curBars = klineBarsFromCache(cur);
        if (!curBars.isEmpty()) {
            DataBus.xiaomiBars = curBars;
            Double atr = GridCalc.atr14(curBars);
            Double step = GridCalc.suggestStep(atr);
            if (step != null) {
                double curStep = cfg.grid().optDouble("step", 0);
                if (Math.abs(curStep - step) > 1e-9) cfg.setGridField("step", step);
            }
        }
        ParamCalc.Snap xm = snaps.get(cur);
        if (xm != null) DataBus.targets = WarrantEngine.deriveTargets(xm);
        // 轮证池按当前标的筛选；指数/美股/A股无对应港股轮证时为空
        String underlying = cfg.warrantUnderlying();
        Object[] pr = pool.load(cfg, force, underlying);
        @SuppressWarnings("unchecked") List<WarrantPool.Warrant> p = (List<WarrantPool.Warrant>) pr[0];
        DataBus.pool = p;
        List<String> poolCodes = new ArrayList<>();
        for (WarrantPool.Warrant w : p) {
            String c = QuoteRepo.asHk(w.code);
            if (!c.isEmpty()) poolCodes.add(c);
        }
        lastPoolCodes = poolCodes;
        DataBus.warrantNote = String.valueOf(pr[1]) + (err.isEmpty() ? "" : "；" + err);
        DataBus.paramsBusy = false;
        DataBus.stamp = System.currentTimeMillis();
        DataBus.publish();
        // 旧缓存的股票：先出数后，再在后台各自强刷一次（10 分钟节流）
        for (String code : staleCodes) {
            Long last = lastForceRefresh.get(code);
            long now = System.currentTimeMillis();
            if (last != null && now - last < 10 * 60_000L) continue;
            lastForceRefresh.put(code, now);
            pHandler.post(() -> {
                try {
                    Object[] r = kline.daily(code, true, 6000);
                    if (!Boolean.TRUE.equals(r[0])) return;
                    @SuppressWarnings("unchecked") List<Bar> bars = (List<Bar>) r[1];
                    int mkt = UsSession.marketIdx(code);
                    ParamCalc.Snap snap = ParamCalc.computeAll(bars,
                            UsSession.anchorDate(mkt), UsSession.isOpen(mkt), false);
                    snap.src = "net";
                    snap.stamp = System.currentTimeMillis();
                    Map<String, ParamCalc.Snap> m = new LinkedHashMap<>(DataBus.snaps);
                    m.put(code, snap);
                    DataBus.snaps = m;
                    if (code.equals(cfg.currentCode())) {
                        DataBus.xiaomiBars = bars;
                        DataBus.targets = WarrantEngine.deriveTargets(snap);
                    }
                    DataBus.publish();
                } catch (Exception ignored) {}
            });
        }
    }

    /** 从当前股票的 K 线缓存取 bars（给 ATR/波段口径用）。 */
    private List<Bar> klineBarsFromCache(String code) {
        try {
            Object[] r = kline.daily(code, false, 12000);
            if (Boolean.TRUE.equals(r[0])) {
                @SuppressWarnings("unchecked") List<Bar> bars = (List<Bar>) r[1];
                return bars;
            }
        } catch (Exception ignored) {}
        return new ArrayList<>();
    }

    // ---------------- 行情循环 ----------------
    private void quoteLoop() {
        long t0 = System.currentTimeMillis();
        try {
            refreshQuotes(true);
            failCount = 0;
        } catch (Throwable t) {
            failCount++;
            DataBus.note = "行情异常：" + t.getMessage();
        } finally {
            int mkt = UsSession.marketIdx(cfg.currentCode());
            // 2026-12-18：收盘后原固定 60s，切换股票后现价最长要等 60s 才补上，
            // 体感就是"没刷新、没现价"。缩短到 15s，失败再退到 30s。
            long wait = UsSession.isOpen(mkt) ? cfg.refreshSec() * 1000L : 15_000L;
            if (failCount >= 2) wait = Math.max(wait, 30_000L);
            long spent = System.currentTimeMillis() - t0;
            handler.postDelayed(this::quoteLoop, Math.max(500, wait - spent));
        }
    }

    /**
     * quick=true：只拉股票 + 轮证池成交额靠前的少量代码（5 秒行情循环用）；
     * quick=false：全量轮证报价（参数循环 / 手动刷新 / 切换股票时用）。
     * 未取到的代码保留旧报价，避免界面数字突然消失。
     */
    private void refreshQuotes(boolean quick) {
        String current = cfg.currentCode();
        DataBus.currentCode = current;
        List<ConfigStore.Stock> stocks = cfg.stocks();
        for (ConfigStore.Stock st : stocks) {
            if (current.equals(st.code)) { DataBus.currentName = st.name; break; }
        }
        List<String> codes = new ArrayList<>();
        for (ConfigStore.Stock st : stocks) codes.add(st.code);
        List<WarrantPool.Warrant> poolList = DataBus.pool;
        if (!quick) {
            for (WarrantPool.Warrant w : poolList) {
                String c = QuoteRepo.asHk(w.code);
                if (!c.isEmpty()) codes.add(c);
            }
        } else {
            // 5 秒刷新只带成交额靠前的轮证，避免每 tick 拉全池上百个代码
            List<WarrantPool.Warrant> sorted = new ArrayList<>(poolList);
            sorted.sort((a, b) -> Double.compare(b.toCsv, a.toCsv));
            int limit = 0;
            for (WarrantPool.Warrant w : sorted) {
                if (limit++ >= 16) break;
                String c = QuoteRepo.asHk(w.code);
                if (!c.isEmpty()) codes.add(c);
            }
            // 评分榜前排也保证在内（可能有成交额不高但条款好的）
            for (String kind : new String[]{"Call", "Put"}) {
                List<Row> rows = DataBus.warrants.get(kind);
                if (rows == null) continue;
                for (int i = 0; i < rows.size() && i < 4; i++) {
                    String c = QuoteRepo.asHk(rows.get(i).code);
                    if (!c.isEmpty() && !codes.contains(c)) codes.add(c);
                }
            }
        }
        Map<String, Quote> qs = QuoteRepo.fetchQuotes(codes, 4000);
        if (qs.isEmpty()) {
            failCount++;
            DataBus.note = "取不到价（行情源都没返回）";
            DataBus.publish();
            return;
        }
        // 与旧报价合并：quick 模式未覆盖的代码保留上一轮值，避免空白
        Map<String, Quote> merged = new LinkedHashMap<>(DataBus.quotes);
        merged.putAll(qs);
        DataBus.quotes = merged;
        DataBus.note = "";
        // 轮证这一帧：只针对当前股票（无港股轮证的标的 best 为空）
        Map<String, List<Row>> best = new LinkedHashMap<>();
        Quote curQ = merged.get(current);
        double s = curQ == null ? 0 : curQ.price;
        if (s > 0 && !DataBus.pool.isEmpty()) {
            try {
                List<Row> rows = WarrantEngine.buildRows(cfg, DataBus.pool, merged, s, new Date());
                // 2026-12-09 修复：目标价(日K参数)冷启动/清缓存后可能尚未算好(targets 为空)。
                // 旧逻辑在 targets 为空时整段跳过选优，DataBus.warrants 留空，界面遂落到
                // WarrantStripView.bestFromPool 按 toCsv(成交额)取最大——那不是选优结果，
                // 会稳定显示成交额最大的轮(如 20101)。改为传空 targets 让 band=null，
                // 仍按六项评分择优，保证任何时刻底部显示的都是真正的评分第一。
                double[] tc = DataBus.targets.length > 0 ? DataBus.targets[0] : new double[0];
                double[] tp = DataBus.targets.length > 1 ? DataBus.targets[1] : new double[0];
                best = WarrantEngine.rankAndScore(cfg, rows, tc, tp);
            } catch (Exception ignored) {}
        }
        DataBus.warrants = best;
        // 三套交易提醒：只针对当前股票（美股/A股无均价时 pulse 自动跳过）
        Quote xm = curQ;
        if (xm != null) {
            pulse.configure(cfg);
            Boolean[] st = pulse.feed(xm.price, xm.avg, xm.avgRed, xm.avgGreen);
            DataBus.pulseStatus = st;
            DataBus.pulseSold = pulse.sold();
            DataBus.pulseBought = pulse.bought();
            DataBus.pulseStep = pulse.stepN();
            DataBus.pulseMode = "sell".equals(pulse.mode()) ? "卖出中"
                    : "buy".equals(pulse.mode()) ? "买入中" : "等待触发";
            DataBus.pulseAnchor = pulse.anchor();
            if (xm.price > 0) {
                Map<String, ZhengT.Targets> tracks = ZhengT.tracksFromSnap(DataBus.snaps.get(current));
                ZhengT.feed(xm.price, tracks, cfg, ztStates,
                        (period, side, shares, price, reason) -> {
                            DataBus.lastSignal = reason + " · " + side + " " + shares + "股";
                            beep();
                        });
                ZhengT.Targets t = tracks.get("日K");
                String dead = t == null ? "" : (xm.price > t.up20 ? "▲ 装死不动" : xm.price < t.dn20 ? "▼ 装死不动" : "");
                DataBus.ztStatus = dead;
            }
            String close = pulse.checkClose(true);
            if (close != null) notifyText(close);
        }
        checkParamAlerts(merged);
        String note = DataBus.note.isEmpty() ? DataBus.warrantNote : DataBus.note;
        if (!note.isEmpty()) notifyText(note.length() > 40 ? note.substring(0, 40) : note);
        DataBus.stamp = System.currentTimeMillis();
        DataBus.publish();
    }

    /** 到价提醒：选中档位命中现价 ±near% 时响铃（按钮只管声音）。 */
    private void checkParamAlerts(Map<String, Quote> qs) {
        double near = cfg.nearPct();
        long hold = cfg.alertHold() * 1000L;
        long now = System.currentTimeMillis();
        for (ConfigStore.Stock stock : cfg.stocks()) {
            Quote q = qs.get(stock.code);
            ParamCalc.Snap snap = DataBus.snaps.get(stock.code);
            if (q == null || snap == null || q.price <= 0) continue;
            for (String period : ParamCalc.PERIODS) {
                ParamCalc.Result r = snap.periods.get(period);
                if (r == null) continue;
                for (String name : ParamCalc.PARAM_NAMES) {
                    if (!cfg.alertOn(stock.code, period, name)) continue;
                    Double v = r.params.get(name);
                    if (v == null || v <= 0) continue;
                    String key = stock.code + "|" + period + "|" + name;
                    Long prevAt = lastBeep.get(key);
                    boolean due = prevAt == null || now - prevAt >= hold;
                    if (Math.abs(q.price - v) / v <= near && DataBus.alertSound && due) {
                        beep();
                        lastBeep.put(key, now);
                        DataBus.nearLevels = new double[]{v, now};
                    }
                }
            }
        }
    }

    @Override
    public void onDestroy() {
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (thread != null) thread.quit();
        if (pHandler != null) pHandler.removeCallbacksAndMessages(null);
        if (pthread != null) pthread.quit();
        try { if (tone != null) tone.release(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
