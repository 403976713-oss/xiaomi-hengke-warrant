package com.workbuddy.xhw;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 竖屏精简版：顶部两行参数 + 正T网格(固定高度) + 底部购/沽轮证。 */
public class MainActivity extends Activity {
    private ConfigStore cfg;
    private ZhengTPanelView ztPanel;
    private TextView noteTv;
    private EditText nearEt, secEt, perEt;
    private WarrantStripView strip;
    private Button alertBtn;
    private View topView;
    private LinearLayout root;
    private int topH, stripH;
    private final Handler main = new Handler();
    // 多股票切换：点标题选股 + 左右滑动
    private List<ConfigStore.Stock> stocks = new ArrayList<>();
    private TextView titleTv;
    private GestureDetector swipeDetector;
    private float swipeDownX = -1, swipeDownY = -1;
    private boolean swipeHandled = false;
    private static final int REQ_SETTINGS = 10;
    // 参数输入框自动失焦：初始 10 秒；有操作最多延长 5 秒（上限 15 秒，不累加）；回车立即失焦
    private final Handler focusHandler = new Handler();
    private EditText activeEt;
    private Runnable focusTimer;
    private boolean focusExtended;
    private long focusStartedAt;
    private final Runnable busListener = this::render;
    private final Runnable flasher = new Runnable() {
        @Override public void run() {
            DataBus.flashOn = !DataBus.flashOn;
            DataBus.publish();
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        cfg = new ConfigStore(new java.io.File(getFilesDir(), "data"));
        stocks = cfg.stocks();
        DataBus.currentCode = cfg.currentCode();
        for (ConfigStore.Stock st : stocks) {
            if (st.code.equals(DataBus.currentCode)) { DataBus.currentName = st.name; break; }
        }
        setupSwipe();

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        // 界面整体右移约 2 个字符，抵消原先左侧贴边、右侧留白过多的偏轴感
        root.setPadding(Ui.dp(this, 20), 0, 0, 0);
        setContentView(root);

        // 用固定高度分配，彻底规避 LinearLayout weight 在部分机型上测量为 0 的问题
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getMetrics(dm);
        int usableH = dm.heightPixels;
        stripH = Ui.dp(this, 54);   // 底部购/沽两行固定高度

        // 顶栏按实际测量高度分配：固定 84dp 会在两行内容下方留出一行空白，
        // 这里去掉多余空白，让表格上移并多显示一行。
        topView = buildTop();
        topView.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        topH = topView.getMeasuredHeight();
        if (topH < Ui.dp(this, 48)) topH = Ui.dp(this, 48);
        root.addView(topView, new LinearLayout.LayoutParams(-1, topH));

        int tableH = usableH - topH - stripH;
        if (tableH < Ui.dp(this, 200)) tableH = Ui.dp(this, 200);

        ztPanel = new ZhengTPanelView(this, cfg);
        root.addView(ztPanel, new LinearLayout.LayoutParams(-1, tableH));

        strip = new WarrantStripView(this);
        root.addView(strip, new LinearLayout.LayoutParams(-1, stripH));

        noteTv = Ui.tv(this, "", 9, Ui.WARN);
        noteTv.setPadding(Ui.dp(this, 6), Ui.dp(this, 1), Ui.dp(this, 6), Ui.dp(this, 1));
        noteTv.setVisibility(View.GONE);
        root.addView(noteTv, new LinearLayout.LayoutParams(-1, -2));

        DataBus.listen(busListener);
        askNotificationPermission();
        startWatch();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || ztPanel == null) return;
        // 布局完成后用实际可用高度再校正一次，避免状态栏差异导致底部被挤出屏幕
        int avail = root.getHeight();
        if (avail <= 0) return;
        int tableH = avail - topH - stripH;
        if (tableH > 0) {
            ztPanel.setLayoutParams(new LinearLayout.LayoutParams(-1, tableH));
        }
    }

    /**
     * 按绝对截止时刻安排失焦：自获得焦点起算，无操作 10 秒；
     * 有操作后延长到 15 秒（10+5），但 5 秒不累加，绝不超过 15 秒。
     */
    private void armFocusTimer(final EditText et) {
        if (focusTimer != null) focusHandler.removeCallbacks(focusTimer);
        if (activeEt != et) return;
        long deadline = focusStartedAt + (focusExtended ? 15_000L : 10_000L);
        long delay = deadline - System.currentTimeMillis();
        if (delay < 0) delay = 0;
        focusTimer = new Runnable() {
            @Override public void run() {
                if (activeEt != et || !et.hasFocus()) return;
                clearFocusNow(et);
            }
        };
        focusHandler.postDelayed(focusTimer, delay);
    }

    /** 立即取消焦点并收起键盘。 */
    private void clearFocusNow(EditText et) {
        et.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(et.getWindowToken(), 0);
    }

    /** 有点击/输入/删除操作：只延长一次到 15 秒上限，之后重排也不累加。 */
    private void onEditAction(EditText et) {
        if (activeEt != et || focusExtended) return;
        focusExtended = true;
        armFocusTimer(et);
    }

    /** 首次点击进入编辑不算“期间操作”，避免刚进入就把 10 秒延长成 15 秒。 */
    private void onClickEdit(EditText et) {
        if (System.currentTimeMillis() - focusStartedAt < 500L) return;
        onEditAction(et);
    }

    /** 回车（软键盘动作键或物理 Enter）立即取消焦点。 */
    private void bindEnter(EditText et) {
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        et.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_UNSPECIFIED
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
            if (enter) {
                clearFocusNow(et);   // 提交由 clearFocus 触发的 onFocusChange(false) 完成
                return true;
            }
            return false;
        });
    }

    /** 焦点离开：停止该输入框的倒计时。 */
    private void cancelFocusTimer(EditText et) {
        if (activeEt == et) {
            if (focusTimer != null) focusHandler.removeCallbacks(focusTimer);
            focusTimer = null;
            activeEt = null;
        }
    }

    /** 内容变动也算一次操作。 */
    private TextWatcher watch(final EditText et) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { onEditAction(et); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        };
    }

    private LinearLayout.LayoutParams lp(int dpW) {
        return new LinearLayout.LayoutParams(Ui.dp(this, dpW), -2);
    }

    private View buildTop() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Ui.PANEL);
        box.setPadding(Ui.dp(this, 4), Ui.dp(this, 3), Ui.dp(this, 4), Ui.dp(this, 3));

        LinearLine row1 = new LinearLine(this);
        titleTv = Ui.tv(this, currentTitle(), 10, Ui.GOLD);
        titleTv.setOnClickListener(v -> showStockPicker());
        row1.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));
        Button refresh = Ui.btn(this, "刷新数据", 10);
        refresh.setOnClickListener(v -> {
            Intent i = new Intent(this, WatchService.class);
            i.setAction(WatchService.ACTION_REFRESH);
            startWatch(i);
            Toast.makeText(this, "已提交刷新", Toast.LENGTH_SHORT).show();
        });
        row1.addView(refresh, lp(72));
        alertBtn = Ui.btn(this, "提醒：关", 10);
        alertBtn.setOnClickListener(v -> {
            DataBus.alertSound = !DataBus.alertSound;
            paintAlert();
        });
        // 用右边距让两个按钮整体左移约 3 字符（不加额外子 View，避免顶栏测量异常）
        LinearLayout.LayoutParams alertLp = lp(74);
        alertLp.rightMargin = Ui.dp(this, 30);
        row1.addView(alertBtn, alertLp);
        box.addView(row1, new LinearLayout.LayoutParams(-1, -2));

        LinearLine row2 = new LinearLine(this);
        row2.addView(Ui.tv(this, "接近", 10, Ui.HEAD), lp(30));
        nearEt = Ui.et(this, String.format(Locale.US, "%.2f", cfg.nearPct() * 100), 10, 42);
        nearEt.setOnFocusChangeListener((v, f) -> {
            if (f) {
                activeEt = nearEt;
                focusStartedAt = System.currentTimeMillis();
                focusExtended = false;
                armFocusTimer(nearEt);
            } else {
                cancelFocusTimer(nearEt);
                commitNear();
            }
        });
        nearEt.setOnClickListener(v -> onClickEdit(nearEt));
        nearEt.addTextChangedListener(watch(nearEt));
        bindEnter(nearEt);
        row2.addView(nearEt, lp(42));
        row2.addView(Ui.tv(this, "%", 11, Ui.HEAD), lp(15));
        row2.addView(space(this), lp(10));
        row2.addView(Ui.tv(this, "间隔", 10, Ui.HEAD), lp(30));
        secEt = Ui.et(this, String.valueOf(cfg.refreshSec()), 10, 30);
        secEt.setOnFocusChangeListener((v, f) -> {
            if (f) {
                activeEt = secEt;
                focusStartedAt = System.currentTimeMillis();
                focusExtended = false;
                armFocusTimer(secEt);
            } else {
                cancelFocusTimer(secEt);
                commitSec();
            }
        });
        secEt.setOnClickListener(v -> onClickEdit(secEt));
        secEt.addTextChangedListener(watch(secEt));
        bindEnter(secEt);
        row2.addView(secEt, lp(30));
        row2.addView(Ui.tv(this, "秒", 11, Ui.HEAD), lp(17));
        row2.addView(space(this), lp(10));
        row2.addView(Ui.tv(this, "每份", 10, Ui.HEAD), lp(32));
        perEt = Ui.et(this, String.valueOf(cfg.zhengt().optInt("per_share", 1)), 10, 40);
        perEt.setOnFocusChangeListener((v, f) -> {
            if (f) {
                activeEt = perEt;
                focusStartedAt = System.currentTimeMillis();
                focusExtended = false;
                armFocusTimer(perEt);
            } else {
                cancelFocusTimer(perEt);
                commitPer();
            }
        });
        perEt.setOnClickListener(v -> onClickEdit(perEt));
        perEt.addTextChangedListener(watch(perEt));
        bindEnter(perEt);
        row2.addView(perEt, lp(40));
        row2.addView(Ui.tv(this, "股", 11, Ui.HEAD), lp(15));
        box.addView(row2, new LinearLayout.LayoutParams(-1, -2));

        paintAlert();
        return box;
    }

    private View space(android.content.Context c) {
        return new View(c);
    }

    // ---------------- 多股票切换 ----------------

    /** 标题文字：当前股票名 + 下拉提示（点按弹出选股）。 */
    private String currentTitle() {
        String name = DataBus.currentName;
        if (name == null || name.isEmpty()) name = "股票网格交易";
        return name + " ▾";
    }

    /** 点标题弹出股票列表，末尾附「管理股票」进入设置页。 */
    private void showStockPicker() {
        stocks = cfg.stocks();
        if (stocks.isEmpty()) { showStockSettings(); return; }
        int n = stocks.size();
        String[] labels = new String[n + 1];
        int curIdx = -1;
        for (int i = 0; i < n; i++) {
            ConfigStore.Stock s = stocks.get(i);
            labels[i] = (s.code.equals(DataBus.currentCode) ? "✓ " : "   ") + s.name;
            if (s.code.equals(DataBus.currentCode)) curIdx = i;
        }
        labels[n] = "⚙ 管理股票…";
        final String[] items = labels;
        new AlertDialog.Builder(this)
                .setTitle("切换股票")
                .setSingleChoiceItems(items, curIdx, (d, which) -> {
                    if (which >= n) { d.dismiss(); showStockSettings(); return; }
                    d.dismiss();
                    selectStock(which);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showStockSettings() {
        startActivityForResult(new Intent(this, SettingsActivity.class), REQ_SETTINGS);
    }

    /** 选中第 idx 只：持久化当前股票，同步标题/Bus 并触发后台重算。 */
    private void selectStock(int idx) {
        stocks = cfg.stocks();
        if (idx < 0 || idx >= stocks.size()) return;
        ConfigStore.Stock s = stocks.get(idx);
        cfg.setCurrentCode(s.code);
        DataBus.currentCode = s.code;
        DataBus.currentName = s.name;
        if (titleTv != null) titleTv.setText(currentTitle());
        render();
        Intent i = new Intent(this, WatchService.class);
        i.setAction(WatchService.ACTION_CONFIG);
        startWatch(i);
        Toast.makeText(this, "已切换到 " + s.name, Toast.LENGTH_SHORT).show();
    }

    /** 左右滑动切换股票（首尾循环）。 */
    private void setupSwipe() {
        swipeDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                return trySwipe(e2.getX() - e1.getX(), e2.getY() - e1.getY());
            }
        });
    }

    private boolean trySwipe(float dx, float dy) {
        int min = Ui.dp(this, 60);
        if (Math.abs(dx) < min) return false;
        if (Math.abs(dx) < Math.abs(dy) * 1.5f) return false;
        if (stocks.size() < 2) return false;
        int cur = -1;
        for (int i = 0; i < stocks.size(); i++) {
            if (stocks.get(i).code.equals(DataBus.currentCode)) { cur = i; break; }
        }
        if (cur < 0) cur = 0;
        int next = dx < 0 ? cur + 1 : cur - 1;
        if (next < 0) next = stocks.size() - 1;
        if (next >= stocks.size()) next = 0;
        selectStock(next);
        return true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            swipeDownX = ev.getX(); swipeDownY = ev.getY(); swipeHandled = false;
        }
        if (swipeDetector != null) swipeDetector.onTouchEvent(ev);
        if (a == MotionEvent.ACTION_UP && swipeDownX >= 0 && !swipeHandled) {
            if (trySwipe(ev.getX() - swipeDownX, ev.getY() - swipeDownY)) swipeHandled = true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SETTINGS) {
            stocks = cfg.stocks();
            String code = cfg.currentCode();
            DataBus.currentCode = code;
            DataBus.currentName = "";
            for (ConfigStore.Stock s : stocks) if (s.code.equals(code)) { DataBus.currentName = s.name; break; }
            if (titleTv != null) titleTv.setText(currentTitle());
            render();
            Intent i = new Intent(this, WatchService.class);
            i.setAction(WatchService.ACTION_CONFIG);
            startWatch(i);
        }
    }

    private void commitNear() {
        if (nearEt == null || nearEt.isFocused()) return;
        try {
            double pct = Double.parseDouble(nearEt.getText().toString().trim());
            if (pct < 0 || pct > 20) throw new NumberFormatException();
            cfg.setAlertParams(Math.round(pct * 100.0) / 10000.0, cfg.refreshSec());
            nearEt.setText(String.format(Locale.US, "%.2f", cfg.nearPct() * 100));
        } catch (Exception e) {
            nearEt.setText(String.format(Locale.US, "%.2f", cfg.nearPct() * 100));
        }
    }

    private void commitSec() {
        if (secEt == null || secEt.isFocused()) return;
        try {
            int v = Integer.parseInt(secEt.getText().toString().trim());
            if (v < 1 || v > 10) throw new NumberFormatException();
            cfg.setAlertParams(cfg.nearPct(), v);
        } catch (Exception e) {
            secEt.setText(String.valueOf(cfg.refreshSec()));
        }
    }

    private void commitPer() {
        if (perEt == null || perEt.isFocused()) return;
        try {
            int v = Integer.parseInt(perEt.getText().toString().trim());
            if (v < 1 || v > 100000) throw new NumberFormatException();
            cfg.setZhengtField("per_share", v);
        } catch (Exception e) {
            perEt.setText(String.valueOf(cfg.zhengt().optInt("per_share", 1)));
        }
    }

    private void paintAlert() {
        if (alertBtn == null) return;
        alertBtn.setText(DataBus.alertSound ? "提醒：开" : "提醒：关");
        alertBtn.setBackgroundColor(DataBus.alertSound ? Ui.UP : Ui.CELL);
    }

    private void render() {
        try {
            if (ztPanel != null) ztPanel.update();
            if (strip != null) strip.update();
            String n = DataBus.paramsBusy ? "参数更新中…"
                    : (!DataBus.note.isEmpty() ? DataBus.note : "");
            if (noteTv != null) {
                noteTv.setText(n == null ? "" : n);
                noteTv.setVisibility(n == null || n.isEmpty() ? View.GONE : View.VISIBLE);
            }
            paintAlert();
        } catch (Exception ignored) {}
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
    }

    private void startWatch() { startWatch(null); }

    private void startWatch(Intent i) {
        if (i == null) i = new Intent(this, WatchService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
        else startService(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        stocks = cfg.stocks();
        if (titleTv != null) titleTv.setText(currentTitle());
        main.post(flasher);
        render();
        EditText et = focusedEt();
        if (et != null) {
            activeEt = et;
            focusStartedAt = System.currentTimeMillis();
            focusExtended = false;
            armFocusTimer(et);
        }
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(flasher);
        if (focusTimer != null) focusHandler.removeCallbacks(focusTimer);
        super.onPause();
    }

    private EditText focusedEt() {
        if (nearEt != null && nearEt.hasFocus()) return nearEt;
        if (secEt != null && secEt.hasFocus()) return secEt;
        if (perEt != null && perEt.hasFocus()) return perEt;
        return null;
    }

    @Override
    protected void onDestroy() {
        DataBus.unlisten(busListener);
        main.removeCallbacksAndMessages(null);
        focusHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private static class LinearLine extends LinearLayout {
        LinearLine(android.content.Context c) { super(c); setOrientation(LinearLayout.HORIZONTAL); }
    }
}
