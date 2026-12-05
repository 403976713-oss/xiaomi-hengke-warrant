package com.workbuddy.xhw;

import android.os.Handler;
import android.os.Looper;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import com.workbuddy.xhw.WarrantEngine.Row;

/** 服务与界面之间的最新快照总线（零依赖，避免 AndroidX / LocalBroadcastManager）。 */
final class DataBus {
    /** 当前选中的股票代码（决定表格/购沽显示哪只）。 */
    static volatile String currentCode = ConfigStore.STOCK;
    static volatile String currentName = "小米集团－Ｗ";
    static volatile Map<String, ParamCalc.Snap> snaps = new LinkedHashMap<>();
    static volatile Map<String, Quote> quotes = new LinkedHashMap<>();
    static volatile List<WarrantPool.Warrant> pool = new ArrayList<>();
    static volatile Map<String, List<Row>> warrants = new LinkedHashMap<>();
    static volatile double[][] targets = new double[][]{{}, {}};
    static volatile List<Bar> xiaomiBars = new ArrayList<>();
    static volatile String note = "";
    static volatile String warrantNote = "";
    static volatile long stamp = 0;
    static volatile boolean paramsBusy = false;
    static volatile boolean flashOn = false;
    static volatile boolean alertSound = false;
    static volatile double[] nearLevels = new double[]{Double.NaN, Double.NaN};
    static volatile String lastSignal = "";
    static volatile Boolean[] pulseStatus = new Boolean[]{null, null};
    static volatile int pulseSold = 0, pulseBought = 0, pulseStep = 0;
    static volatile String pulseMode = "等待";
    static volatile Double pulseAnchor = null;
    static volatile String ztStatus = "";

    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private DataBus() {}

    static void listen(Runnable r) { if (!LISTENERS.contains(r)) LISTENERS.add(r); }
    static void unlisten(Runnable r) { LISTENERS.remove(r); }

    static void publish() {
        MAIN.post(() -> {
            for (Runnable r : LISTENERS) {
                try { r.run(); } catch (Exception ignored) {}
            }
        });
    }
}
