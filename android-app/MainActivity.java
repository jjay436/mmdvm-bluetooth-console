package com.bd7msl.mmdvmphone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * MMDVM 手机主机 —— 在手机上直接运行 MMDVMHost，
 * 通过蓝牙 SPP 或 USB OTG 接 MMDVM 热点板。
 */
public class MainActivity extends Activity implements HostCore.Sink {

    private static final int REQ_BT = 1001;
    private static final int REQ_NOTIF = 1002;

    private TextView tvStatus;
    private Button btnRetry;
    private TextView tvStats;
    private String statsShown = "";
    private boolean repairHintShown = false;
    private boolean loginHintShown = false;
    private String keepDeviceKey = null;
    private TextView tvLog;
    private Spinner spMode;
    private Spinner spDevice;
    private Button btnStart;
    private Button btnStop;

    // 后台保活：主界面常驻一行状态 + 首次打开时的向导页
    private TextView tvKeepAlive;
    private boolean showingGuide = false;
    private boolean guideFromMain = false;
    private long lastTickAt = 0;

    // 实时活动（接收 / 发射）
    private TextView tvRx, tvTx;
    private boolean rxOn = false, txOn = false;
    private long rxAt = 0, txAt = 0;

    // 最近通联卡片（左右两栏：上一条 / 最近）
    private TextView tvRcCall, tvRcId, tvRcWhere, tvRcPos, tvRcMeta;
    private String rcCall = "", rcGps = "", rcTarget = "", rcSrc = "", rcAlias = "";
    private long rcAt = 0;
    private TextView tvRc2Call, tvRc2Id, tvRc2Where, tvRc2Meta;
    private String rc2Call = "", rc2Gps = "", rc2Target = "", rc2Src = "", rc2Alias = "";
    private long rc2At = 0;
    private android.widget.FrameLayout logHost;
    private boolean idsLoading = false;
    /** 呼号库改为按需下载（包体从 4.74 MB 降到 600 KB 左右），同一次运行只试一遍 */
    private boolean idsFetchTried = false;
    private static final String IDS_GZ_URL = "https://github.com/jjay436/mmdvm-bluetooth-console"
            + "/releases/download/v1.24/ids-detail.dat.gz";

    // 日志渲染节流：逐行 setText 会在通话密集时把主线程拖住、间接造成丢帧
    private final StringBuilder logTextBuf = new StringBuilder();
    private final java.util.ArrayList<String> logQueue = new java.util.ArrayList<String>();
    private boolean logPostPending = false;
    private boolean logFlushPending = false;
    private final Runnable logFlushRun = new Runnable() {
        public void run() {
            logFlushPending = false;
            if (tvLog == null) return;
            if (tvLog.isShown()) tvLog.setText(logTextBuf.toString());
        }
    };

    // APRS-IS 上传
    private AprsUploader aprs;
    private TextView tvAprsState;
    private final StringBuilder aprsLogBuf = new StringBuilder();
    private android.widget.TextView aprsLogView;
    private double gpsLat = 0, gpsLon = 0;
    private long gpsAt = 0;
    private int aprsPermReq = 0;
    private int aprsPermPick = 0;
    private final Handler actHandler = new Handler();
    private final Runnable actTick = new Runnable() {
        public void run() {
            // 冻结打点：这个心跳 500ms 一次，如果隔了 20 秒以上才回来，
            // 说明进程被系统挂起过（MIUI 冻结 / CPU 深睡），记一笔并写日志
            long nowTick = android.os.SystemClock.elapsedRealtime();
            if (lastTickAt > 0) {
                long gap = nowTick - lastTickAt;
                if (gap > 20000 && HostCore.isRunning()) {
                    HostCore.noteFreeze(gap);
                    appendLog("检测到后台被系统挂起 " + Math.round(gap / 1000.0)
                            + " 秒（被冻结或 CPU 深睡），已自动恢复");
                }
            }
            lastTickAt = nowTick;
            if (rxOn && System.currentTimeMillis() - rxAt > 8000) setActivity(true, false);
            if (txOn && System.currentTimeMillis() - txAt > 8000) setActivity(false, false);
            redrawAct();
            if (tvStats != null) {
                String s = HostCore.statsLine();
                if (!s.equals(statsShown)) { statsShown = s; tvStats.setText(s); }
            }
            if (rcAt > 0) renderRecent();
            if (tvAprsState != null) {
                if (aprs != null && aprs.isRunning()) {
                    String st = aprs.isOnline() ? "APRS 已上传" : "APRS 连接中";
                    long ls = aprs.lastSendAt();
                    if (ls > 0) {
                        st += " · " + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                                .format(new java.util.Date(ls));
                    }
                    tvAprsState.setText(st);
                    tvAprsState.setVisibility(View.VISIBLE);
                } else if (tvAprsState.getVisibility() == View.VISIBLE) {
                    tvAprsState.setVisibility(View.GONE);
                }
            }
            actHandler.postDelayed(this, 500);
        }
    };

    private final List<String> deviceKeys = new ArrayList<String>();
    private DarkAdapter deviceAdapter;

    /** 统一指定颜色的下拉适配器，避免系统浅色主题下文字和深色背景糊在一起 */
    private class DarkAdapter extends ArrayAdapter<String> {
        private final int color;

        DarkAdapter(Context ctx, List<String> items, int color) {
            super(ctx, android.R.layout.simple_spinner_item, items);
            this.color = color;
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv = (TextView) super.getView(position, convertView, parent);
            tv.setTextColor(color);
            tv.setTextSize(14);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            return tv;
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
            tv.setTextColor(color);
            tv.setTextSize(14);
            tv.setBackgroundColor(Color.parseColor("#1E2630"));
            tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            return tv;
        }
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("com.bd7msl.mmdvmphone.USB_PERMISSION".equals(intent.getAction())) {
                boolean ok = intent.getBooleanExtra("permission", false);
                appendLog(ok ? "USB 授权成功" : "USB 授权被拒绝");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 首次安装后第一次打开：先过后台保活向导（安装完成那一刻系统不给界面，只能做到这一步）
        if (!KeepAlive.guideDone(this)) {
            setContentView(buildGuide(false));
            return;
        }
        enterMain();
    }

    /** 建主界面 + 初始化。首次从向导进来、从配置里看完向导回来，都走这里 */
    private void enterMain() {
        setContentView(buildUi());
        // API 33+ 通知是运行时权限：不申请的话前台服务通知根本不显示
        requestNotifPermission();

        HostCore.addSink(this);
        HostCore.loadStats(this);
        String h = HostCore.history();
        if (h.length() > 0) {
            logTextBuf.setLength(0);
            logTextBuf.append(h);
            tvLog.setText(h);
        }

        if (HostCore.isRunning()) {
            setStatus("运行中", "#66BB6A");
        }

        // 配置里开了 APRS 就自动开始上传
        actHandler.postDelayed(new Runnable() {
            public void run() { autoStartAprs(); }
        }, 5000);

        requestBtPermission();
        refreshDevices();
        redrawAct();
        renderRecent();
        ensureIds();
        actHandler.removeCallbacks(actTick);
        actHandler.post(actTick);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        String logText = tvLog == null ? "" : tvLog.getText().toString();
        if (tvLog != null && tvLog.getParent() instanceof ViewGroup) {
            ((ViewGroup) tvLog.getParent()).removeView(tvLog);
        }
        String statusText = tvStatus == null ? "" : tvStatus.getText().toString();
        int statusColor = tvStatus == null ? Color.parseColor("#FFB74D") : tvStatus.getCurrentTextColor();
        int modePos = spMode == null ? 0 : spMode.getSelectedItemPosition();
        String devKey = null;
        if (spDevice != null) {
            int p = spDevice.getSelectedItemPosition();
            if (p >= 0 && p < deviceKeys.size()) devKey = deviceKeys.get(p);
        }
        setContentView(buildUi());
        if (logText.length() > 0) {
            logTextBuf.setLength(0);
            logTextBuf.append(logText);
            tvLog.setText(logText);
        } else {
            String h = HostCore.history();
            if (h.length() > 0) {
                logTextBuf.setLength(0);
                logTextBuf.append(h);
                tvLog.setText(h);
            }
        }
        if (statusText.length() > 0) {
            tvStatus.setText(statusText);
            tvStatus.setTextColor(statusColor);
        }
        if (modePos > 0) spMode.setSelection(modePos);
        refreshDevices();
        redrawAct();
        renderRecent();
        if (devKey != null) {
            int i = deviceKeys.indexOf(devKey);
            if (i >= 0) spDevice.setSelection(i);
        }
    }

    // ---------- 后台保活向导 ----------

    /**
     * 首启向导 / 配置里重看。系统不允许应用自己改省电策略和自启动，
     * 所以这里只做三件事：把状态摆在眼前、给一个直达入口、回来后重新判断。
     */
    private View buildGuide(final boolean fromMain) {
        showingGuide = true;
        guideFromMain = fromMain;

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Color.parseColor("#12161C"));
        col.setPadding(dp(14), dp(18), dp(14), dp(16));

        TextView title = new TextView(this);
        title.setText("MMDVM 手机主机");
        title.setTextColor(Color.parseColor("#4FC3F7"));
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText(fromMain ? "后台保活 · 随时可改" : "首次打开 · 后台保活向导");
        sub.setTextColor(Color.parseColor("#8899AA"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(2), 0, dp(12));
        col.addView(sub);

        // 说明卡
        LinearLayout intro = new LinearLayout(this);
        intro.setOrientation(LinearLayout.VERTICAL);
        intro.setBackground(makeCardBg("#151B23", "#2B3644"));
        intro.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView introT = new TextView(this);
        introT.setText("先花两分钟做三件事，退到后台才不会被系统冻住");
        introT.setTextColor(Color.parseColor("#E3F2FD"));
        introT.setTextSize(14);
        introT.setTypeface(Typeface.DEFAULT_BOLD);
        intro.addView(introT);
        TextView introD = new TextView(this);
        introD.setText("MIUI 的冻结不看电池白名单，只认「省电策略 = 无限制」；"
                + "这几项系统不让应用自己改，只能由你点一下——点「去设置」跳过去，回来会重新判断。");
        introD.setTextColor(Color.parseColor("#8899AA"));
        introD.setTextSize(11);
        introD.setPadding(0, dp(4), 0, 0);
        intro.addView(introD);
        LinearLayout.LayoutParams lpIntro = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpIntro.bottomMargin = dp(10);
        intro.setLayoutParams(lpIntro);
        col.addView(intro);

        // 1. 省电策略
        int batt = KeepAlive.batteryUnrestricted(this) ? KeepAlive.STATE_ON : KeepAlive.STATE_OFF;
        col.addView(guideRow("1", "省电策略 → 无限制",
                "设置 › 应用 › MMDVM › 省电策略。系统不提供读取省电策略的接口，这里按「已忽略电池优化」判断",
                batt, "去设置", new View.OnClickListener() {
                    public void onClick(View v) { KeepAlive.openBatteryPage(MainActivity.this); }
                }));

        // 2. 自启动
        int auto = KeepAlive.autoStartState(this);
        col.addView(guideRow("2", "允许自启动",
                auto == KeepAlive.STATE_UNKNOWN
                        ? "自启动管理里打开 MMDVM（本机读不到这项状态，看实际有没有打开）"
                        : "自启动管理里打开 MMDVM",
                auto, "去设置", new View.OnClickListener() {
                    public void onClick(View v) { KeepAlive.openAutoStartPage(MainActivity.this); }
                }));

        // 3. 通知
        int notif = KeepAlive.notifEnabled(this) ? KeepAlive.STATE_ON : KeepAlive.STATE_OFF;
        col.addView(guideRow("3", "通知权限允许",
                "前台服务通知要能看见，否则系统会当成没在跑",
                notif, "去设置", new View.OnClickListener() {
                    public void onClick(View v) { KeepAlive.openNotifPage(MainActivity.this); }
                }));

        // 4. 任务卡锁（没有跳转入口）
        col.addView(guideRow("4", "最近任务卡下拉锁定",
                "系统不给跳转，进最近任务把本应用那张卡往下拉一下、点锁",
                KeepAlive.STATE_UNKNOWN, null, null));

        Button done = makeButton("我已完成，开始使用");
        done.setTextColor(Color.parseColor("#FFFFFF"));
        done.setBackground(makeCardBg("#2F81F7", "#2F81F7"));
        done.setTextSize(15);
        LinearLayout.LayoutParams lpDone = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lpDone.topMargin = dp(14);
        done.setLayoutParams(lpDone);
        done.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                KeepAlive.setGuideDone(MainActivity.this, true);
                enterMain();
            }
        });
        col.addView(done);

        TextView later = new TextView(this);
        later.setText(fromMain ? "返回主界面" : "稍后再说（不完成也能用，只是后台容易被冻）");
        later.setTextColor(Color.parseColor("#8899AA"));
        later.setTextSize(12);
        later.setGravity(Gravity.CENTER);
        later.setPadding(0, dp(12), 0, dp(6));
        later.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                KeepAlive.setGuideDone(MainActivity.this, true);
                enterMain();
            }
        });
        col.addView(later);

        TextView foot = new TextView(this);
        foot.setText("以后想重看：主界面「后台保活」那一行点一下；被系统冻过会记进运行统计和运行日志。");
        foot.setTextColor(Color.parseColor("#5C6B7A"));
        foot.setTextSize(11);
        foot.setPadding(0, dp(8), 0, 0);
        col.addView(foot);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#12161C"));
        sv.addView(col);
        return sv;
    }

    /** 向导里的一行：序号 + 标题 + 说明 + 状态 + 可选「去设置」 */
    private View guideRow(String idx, String name, String desc, int state,
                          String action, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeCardBg("#151B23", "#2B3644"));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText(idx + ". " + name);
        t.setTextColor(Color.parseColor("#E3F2FD"));
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(t);

        String chipText;
        String chipFill, chipStroke, chipColor;
        if (state == KeepAlive.STATE_ON) {
            chipText = "已完成"; chipFill = "#16261C"; chipStroke = "#2E5A3C"; chipColor = "#66BB6A";
        } else if (state == KeepAlive.STATE_OFF) {
            chipText = "未完成"; chipFill = "#2A1A1A"; chipStroke = "#5A2A2A"; chipColor = "#EF5350";
        } else {
            chipText = "手动"; chipFill = "#2A2418"; chipStroke = "#5A4A22"; chipColor = "#FFB74D";
        }
        TextView chip = new TextView(this);
        chip.setText(chipText);
        chip.setTextSize(11);
        chip.setTextColor(Color.parseColor(chipColor));
        chip.setBackground(makeCardBg(chipFill, chipStroke));
        chip.setPadding(dp(8), dp(2), dp(8), dp(2));
        head.addView(chip);
        card.addView(head);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(Color.parseColor("#8899AA"));
        d.setTextSize(11);
        d.setPadding(0, dp(4), 0, 0);
        card.addView(d);

        if (action != null && click != null) {
            Button go = makeButton(action + " ›");
            go.setTextSize(12);
            go.setTextColor(Color.parseColor("#4FC3F7"));
            go.setBackground(makeCardBg("#17222E", "#2C4257"));
            LinearLayout.LayoutParams lpGo = new LinearLayout.LayoutParams(dp(120), dp(34));
            lpGo.topMargin = dp(8);
            go.setLayoutParams(lpGo);
            go.setOnClickListener(click);
            card.addView(go);
        }
        return card;
    }

    /** 主界面那一行「后台保活 ✓ / ✗」 */
    private void refreshKeepAliveRow() {
        if (tvKeepAlive == null) return;
        boolean batt = KeepAlive.batteryUnrestricted(this);
        boolean notif = KeepAlive.notifEnabled(this);
        if (batt && notif) {
            tvKeepAlive.setText("后台保活 ✓ 省电已无限制、通知已开");
            tvKeepAlive.setTextColor(Color.parseColor("#66BB6A"));
        } else {
            String miss = !batt ? "省电策略未设「无限制」" : "通知未允许";
            tvKeepAlive.setText("后台保活 ✗ " + miss + "，点这里去设置");
            tvKeepAlive.setTextColor(Color.parseColor("#FFB74D"));
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout buildUi() {
        showingGuide = false;
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#12161C"));
        root.setPadding(dp(14), land ? dp(10) : dp(14), dp(14), dp(10));

        // 控件列（竖屏直接铺开，横屏放左边一列并可滚动）
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("MMDVM 手机主机");
        title.setTextColor(Color.parseColor("#4FC3F7"));
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机本地跑 MMDVMHost，蓝牙或 USB 接热点板，WiFi 连 DMR 网络");
        sub.setTextColor(Color.parseColor("#8899AA"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(2), 0, land ? dp(6) : dp(10));
        col.addView(sub);

        // 状态行：左边状态文字，右边「立即重试」（只在断链重连中出现）
        LinearLayout rowStatus = new LinearLayout(this);
        rowStatus.setOrientation(LinearLayout.HORIZONTAL);
        rowStatus.setGravity(Gravity.CENTER_VERTICAL);

        tvStatus = new TextView(this);
        tvStatus.setText("空闲");
        tvStatus.setTextColor(Color.parseColor("#FFB74D"));
        tvStatus.setTextSize(14);
        tvStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowStatus.addView(tvStatus);

        btnRetry = makeButton("立即重试");
        btnRetry.setTextSize(12);
        btnRetry.setVisibility(View.GONE);
        btnRetry.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                HostCore.retryNow();
                setStatus("正在重连…", "#FFB74D");
            }
        });
        rowStatus.addView(btnRetry);
        col.addView(rowStatus);

        // 今日运行记录：点一下看明细
        tvStats = new TextView(this);
        tvStats.setText(HostCore.statsLine());
        tvStats.setTextColor(Color.parseColor("#78909C"));
        tvStats.setTextSize(11);
        tvStats.setPadding(0, dp(1), 0, dp(6));
        tvStats.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openRunStats(); }
        });
        col.addView(tvStats);

        // 后台保活一行：绿=省电无限制 + 通知已开；黄=还差一项，点一下进向导
        tvKeepAlive = new TextView(this);
        tvKeepAlive.setTextSize(11);
        tvKeepAlive.setPadding(0, 0, 0, dp(6));
        tvKeepAlive.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setContentView(buildGuide(true)); }
        });
        col.addView(tvKeepAlive);
        refreshKeepAliveRow();

        // 连接方式
        LinearLayout rowMode = new LinearLayout(this);
        rowMode.setOrientation(LinearLayout.HORIZONTAL);
        rowMode.setGravity(Gravity.CENTER_VERTICAL);

        TextView lblMode = new TextView(this);
        lblMode.setText("连接方式");
        lblMode.setTextColor(Color.parseColor("#CFD8DC"));
        lblMode.setPadding(0, 0, dp(8), 0);
        rowMode.addView(lblMode);

        spMode = new Spinner(this);
        spMode.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        spMode.setBackgroundColor(Color.parseColor("#1E2630"));
        List<String> modes = new ArrayList<String>();
        modes.add("蓝牙串口 (SPP)");
        modes.add("USB OTG 串口");
        modes.add("不接硬件");
        ArrayAdapter<String> modeAdapter = new DarkAdapter(this, modes, Color.parseColor("#CFD8DC"));
        spMode.setAdapter(modeAdapter);
        spMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { refreshDevices(); }
            public void onNothingSelected(AdapterView<?> p) { }
        });
        rowMode.addView(spMode);
        col.addView(rowMode);

        // 设备
        LinearLayout rowDev = new LinearLayout(this);
        rowDev.setOrientation(LinearLayout.HORIZONTAL);
        rowDev.setGravity(Gravity.CENTER_VERTICAL);
        rowDev.setPadding(0, dp(6), 0, 0);

        spDevice = new Spinner(this);
        spDevice.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        spDevice.setBackgroundColor(Color.parseColor("#1E2630"));
        deviceAdapter = new DarkAdapter(this, new ArrayList<String>(), Color.parseColor("#CFD8DC"));
        spDevice.setAdapter(deviceAdapter);
        rowDev.addView(spDevice);

        Button btnAuto = makeButton("自动识别");
        btnAuto.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { autoDetect(); }
        });
        rowDev.addView(btnAuto);

        Button btnRefresh = makeButton("刷新");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshDevices(); }
        });
        rowDev.addView(btnRefresh);
        col.addView(rowDev);

        // 按钮
        LinearLayout rowBtn = new LinearLayout(this);
        rowBtn.setOrientation(LinearLayout.HORIZONTAL);
        rowBtn.setPadding(0, dp(10), 0, 0);

        btnStart = makeButton("启动主机");
        btnStart.setTextColor(Color.parseColor("#66BB6A"));
        btnStart.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnStart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doStart(); }
        });
        rowBtn.addView(btnStart);

        btnStop = makeButton("停止");
        btnStop.setTextColor(Color.parseColor("#EF5350"));
        btnStop.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, HostService.class);
                i.setAction(HostService.ACTION_STOP);
                startService(i);
            }
        });
        rowBtn.addView(btnStop);

        Button btnCfg = makeButton("配置");
        btnCfg.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        btnCfg.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openBasicConfig(); }
        });
        rowBtn.addView(btnCfg);
        col.addView(rowBtn);

        // 实时活动：接收 / 发射 两个状态块（与 PC 面板仪表盘一致）
        LinearLayout rowAct = new LinearLayout(this);
        rowAct.setOrientation(LinearLayout.HORIZONTAL);
        rowAct.setPadding(0, dp(8), 0, 0);

        tvRx = makeActChip();
        LinearLayout.LayoutParams lpRx = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpRx.rightMargin = dp(6);
        tvRx.setLayoutParams(lpRx);
        rowAct.addView(tvRx);

        tvTx = makeActChip();
        tvTx.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowAct.addView(tvTx);

        col.addView(rowAct);

        // 服务器 / 呼号库（对齐 PC 面板「服务器与数据」页）
        LinearLayout rowData = new LinearLayout(this);
        rowData.setOrientation(LinearLayout.HORIZONTAL);
        rowData.setPadding(0, dp(6), 0, 0);

        Button btnSrv = makeButton("BM 服务器");
        btnSrv.setTextSize(13);
        btnSrv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnSrv.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openServers(); }
        });
        rowData.addView(btnSrv);

        Button btnIds = makeButton("呼号库");
        btnIds.setTextSize(13);
        btnIds.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnIds.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openIds(); }
        });
        rowData.addView(btnIds);

        Button btnRepair = makeButton("重配蓝牙");
        btnRepair.setTextSize(13);
        btnRepair.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnRepair.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { confirmRepair(); }
        });
        rowData.addView(btnRepair);
        col.addView(rowData);

        // 工具行：日志进二级菜单
        LinearLayout rowLog = new LinearLayout(this);
        rowLog.setOrientation(LinearLayout.HORIZONTAL);
        rowLog.setPadding(0, dp(10), 0, 0);

        Button btnLog = makeButton("日志");
        btnLog.setTextSize(12);
        btnLog.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openLogDialog(); }
        });
        rowLog.addView(btnLog);

        Button btnAprs = makeButton("APRS");
        btnAprs.setTextSize(12);
        btnAprs.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnAprs.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAprs(); }
        });
        rowLog.addView(btnAprs);

        Button btnAbout = makeButton("关于");
        btnAbout.setTextSize(12);
        btnAbout.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnAbout.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAbout(); }
        });
        rowLog.addView(btnAbout);

        // APRS 状态（运行中才显示）
        tvAprsState = new TextView(this);
        tvAprsState.setTextSize(11);
        tvAprsState.setTextColor(Color.parseColor("#9CCC65"));
        tvAprsState.setPadding(dp(2), dp(4), dp(2), 0);
        tvAprsState.setVisibility(View.GONE);

        // 最近通联：左右两栏，左=上一条，右=最近
        LinearLayout cardCall = new LinearLayout(this);
        cardCall.setOrientation(LinearLayout.VERTICAL);
        cardCall.setBackground(makeCardBg("#151B23", "#2B3644"));
        cardCall.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lpCard = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpCard.topMargin = dp(land ? 8 : 10);
        cardCall.setLayoutParams(lpCard);

        TextView rcTitle = new TextView(this);
        rcTitle.setText("最近通联");
        rcTitle.setTextColor(Color.parseColor("#7C8B9A"));
        rcTitle.setTextSize(11);
        cardCall.addView(rcTitle);

        LinearLayout rcRow = new LinearLayout(this);
        rcRow.setOrientation(LinearLayout.HORIZONTAL);
        rcRow.setPadding(0, dp(4), 0, 0);

        // 左栏：上一条
        LinearLayout colPrev = new LinearLayout(this);
        colPrev.setOrientation(LinearLayout.VERTICAL);
        colPrev.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tagPrev = new TextView(this);
        tagPrev.setText("上一条");
        tagPrev.setTextColor(Color.parseColor("#607D8B"));
        tagPrev.setTextSize(10);
        colPrev.addView(tagPrev);

        tvRc2Call = new TextView(this);
        tvRc2Call.setText("—");
        tvRc2Call.setTextColor(Color.parseColor("#607D8B"));
        tvRc2Call.setTextSize(18);
        tvRc2Call.setTypeface(Typeface.DEFAULT_BOLD);
        tvRc2Call.setPadding(0, dp(2), 0, 0);
        colPrev.addView(tvRc2Call);

        tvRc2Id = new TextView(this);
        tvRc2Id.setText("ID —");
        tvRc2Id.setTextColor(Color.parseColor("#4FC3F7"));
        tvRc2Id.setTextSize(11);
        colPrev.addView(tvRc2Id);

        tvRc2Where = new TextView(this);
        tvRc2Where.setText("城市 —");
        tvRc2Where.setTextColor(Color.parseColor("#B0BEC5"));
        tvRc2Where.setTextSize(11);
        colPrev.addView(tvRc2Where);

        tvRc2Meta = new TextView(this);
        tvRc2Meta.setText("还没有上一条");
        tvRc2Meta.setTextColor(Color.parseColor("#607D8B"));
        tvRc2Meta.setTextSize(10);
        tvRc2Meta.setPadding(0, dp(3), 0, 0);
        colPrev.addView(tvRc2Meta);

        View rcDiv = new View(this);
        LinearLayout.LayoutParams lpDiv = new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT);
        lpDiv.setMargins(dp(10), dp(2), dp(12), dp(2));
        rcDiv.setLayoutParams(lpDiv);
        rcDiv.setBackgroundColor(Color.parseColor("#2B3644"));

        // 右栏：最近一条
        LinearLayout colNow = new LinearLayout(this);
        colNow.setOrientation(LinearLayout.VERTICAL);
        colNow.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tagNow = new TextView(this);
        tagNow.setText("最近");
        tagNow.setTextColor(Color.parseColor("#4FC3F7"));
        tagNow.setTextSize(10);
        colNow.addView(tagNow);

        tvRcCall = new TextView(this);
        tvRcCall.setText("—");
        tvRcCall.setTextColor(Color.parseColor("#E6EDF3"));
        tvRcCall.setTextSize(24);
        tvRcCall.setTypeface(Typeface.DEFAULT_BOLD);
        tvRcCall.setPadding(0, dp(2), 0, 0);
        colNow.addView(tvRcCall);

        tvRcId = new TextView(this);
        tvRcId.setText("DMR ID —");
        tvRcId.setTextColor(Color.parseColor("#4FC3F7"));
        tvRcId.setTextSize(12);
        colNow.addView(tvRcId);

        tvRcWhere = new TextView(this);
        tvRcWhere.setText("城市 —");
        tvRcWhere.setTextColor(Color.parseColor("#B0BEC5"));
        tvRcWhere.setTextSize(12);
        colNow.addView(tvRcWhere);

        tvRcPos = new TextView(this);
        tvRcPos.setText("位置 —");
        tvRcPos.setTextColor(Color.parseColor("#8FA3B0"));
        tvRcPos.setTextSize(11);
        colNow.addView(tvRcPos);

        tvRcMeta = new TextView(this);
        tvRcMeta.setText("等待接收…");
        tvRcMeta.setTextColor(Color.parseColor("#607D8B"));
        tvRcMeta.setTextSize(10);
        tvRcMeta.setPadding(0, dp(3), 0, 0);
        colNow.addView(tvRcMeta);

        rcRow.addView(colPrev);
        rcRow.addView(rcDiv);
        rcRow.addView(colNow);

        // 城市名可能很长（州/省一长串），限制两行免得把卡片撑高
        tvRcWhere.setMaxLines(2);
        tvRcWhere.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvRc2Where.setMaxLines(2);
        tvRc2Where.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvRcPos.setMaxLines(1);
        tvRcPos.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvRcMeta.setMaxLines(1);
        tvRcMeta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvRc2Meta.setMaxLines(2);

        cardCall.addView(rcRow);

        // 日志本体常驻在「运行日志」卡里，点「放大」再进二级菜单
        tvLog = new TextView(this);
        tvLog.setTextSize(11);
        tvLog.setTextColor(Color.parseColor("#9CCC65"));
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setPadding(dp(8), dp(8), dp(8), dp(8));
        tvLog.setMovementMethod(new ScrollingMovementMethod());

        LinearLayout cardLog = new LinearLayout(this);
        cardLog.setOrientation(LinearLayout.VERTICAL);
        cardLog.setBackground(makeCardBg("#151B23", "#2B3644"));
        cardLog.setPadding(dp(12), dp(6), dp(12), dp(8));
        LinearLayout.LayoutParams lpLogCard = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lpLogCard.topMargin = dp(10);
        cardLog.setLayoutParams(lpLogCard);
        cardLog.setMinimumHeight(dp(120));

        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView lgTitle = new TextView(this);
        lgTitle.setText("运行日志");
        lgTitle.setTextColor(Color.parseColor("#7C8B9A"));
        lgTitle.setTextSize(11);
        lgTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logHead.addView(lgTitle);

        Button btnBig = makeMiniButton("放大");
        btnBig.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openLogDialog(); }
        });
        logHead.addView(btnBig);

        Button btnCopy2 = makeMiniButton("复制");
        btnCopy2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("MMDVM log", tvLog.getText().toString()));
                setStatus("日志已复制到剪贴板", "#4FC3F7");
            }
        });
        logHead.addView(btnCopy2);

        Button btnClear2 = makeMiniButton("清屏");
        btnClear2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { tvLog.setText(""); }
        });
        logHead.addView(btnClear2);
        cardLog.addView(logHead);

        logHost = new android.widget.FrameLayout(this);
        logHost.setBackgroundColor(Color.parseColor("#0B0F14"));
        logHost.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        logHost.addView(tvLog, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        cardLog.addView(logHost);

        TextView tip = new TextView(this);
        tip.setText("提示：点「自动识别」会自动挑出 MMDVM 设备（蓝牙按名字匹配，USB 认 CH340/CP210x/FTDI 芯片）。蓝牙模式先在系统里配对热点板；USB 模式用 OTG 线接板子并允许授权。运行中可直接锁屏，通知栏可停止。");
        tip.setTextColor(Color.parseColor("#78909C"));
        tip.setTextSize(11);
        tip.setPadding(0, dp(8), 0, 0);

        if (land) {
            // 横屏：左边一列控件（放不下就自己滚动），右边给最近通联
            LinearLayout leftScrollBox = new LinearLayout(this);
            leftScrollBox.setOrientation(LinearLayout.VERTICAL);
            leftScrollBox.addView(col);
            leftScrollBox.addView(tip);

            ScrollView leftSv = new ScrollView(this);
            LinearLayout.LayoutParams lpLeft =
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.46f);
            lpLeft.rightMargin = dp(12);
            leftSv.setLayoutParams(lpLeft);
            leftSv.setFillViewport(true);
            leftSv.addView(leftScrollBox);
            root.addView(leftSv);

            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lpRight =
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.54f);
            right.setLayoutParams(lpRight);
            rowLog.setPadding(0, 0, 0, 0);
            right.addView(rowLog);
            right.addView(tvAprsState);
            right.addView(cardCall);
            right.addView(cardLog);
            root.addView(right);
        } else {
            root.addView(col);
            root.addView(rowLog);
            root.addView(tvAprsState);
            root.addView(cardCall);
            root.addView(cardLog);
            root.addView(tip);
        }

        return root;
    }

    private android.graphics.drawable.GradientDrawable makeCardBg(String fill, String stroke) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(Color.parseColor(fill));
        g.setCornerRadius(dp(10));
        if (stroke != null) {
            g.setStroke(dp(1), Color.parseColor(stroke));
        }
        return g;
    }

    /** 日志二级菜单：全屏弹窗里看日志、复制、清屏 */
    private void openLogDialog() {
        if (tvLog != null) {
            String h = logTextBuf.length() > 0 ? logTextBuf.toString() : HostCore.history();
            if (h.length() > 0) tvLog.setText(h);
        }
        if (tvLog.getParent() instanceof ViewGroup) {
            ((ViewGroup) tvLog.getParent()).removeView(tvLog);
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#0B0F14"));
        sv.addView(tvLog, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.62);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(8), 0, 0);

        Button btnCopy = makeButton("复制");
        btnCopy.setTextSize(12);
        btnCopy.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnCopy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("MMDVM log", tvLog.getText().toString()));
                setStatus("日志已复制到剪贴板", "#4FC3F7");
            }
        });
        bar.addView(btnCopy);

        Button btnClear = makeButton("清屏");
        btnClear.setTextSize(12);
        btnClear.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { tvLog.setText(""); }
        });
        bar.addView(btnClear);
        box.addView(bar);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("运行日志")
                .setView(box)
                .setPositiveButton("关闭", null)
                .create();
        // 关掉二级菜单后把日志放回常驻卡片
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                if (tvLog.getParent() instanceof ViewGroup) {
                    ((ViewGroup) tvLog.getParent()).removeView(tvLog);
                }
                if (logHost != null) {
                    logHost.addView(tvLog, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        });
        dlg.show();
    }

    /** 卡片标题栏上的小按钮 */
    private Button makeMiniButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(10);
        b.setTextColor(Color.parseColor("#CFD8DC"));
        b.setBackgroundColor(Color.parseColor("#1E2630"));
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
        lp.leftMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(Color.parseColor("#CFD8DC"));
        b.setBackgroundColor(Color.parseColor("#1E2630"));
        return b;
    }

    // ---------- 实时活动（接收 / 发射） ----------

    private TextView makeActChip() {
        TextView v = new TextView(this);
        v.setText("接收  空闲");
        v.setTextSize(12);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(8), dp(7), dp(8), dp(7));
        v.setTextColor(Color.parseColor("#78909C"));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(7));
        g.setColor(Color.parseColor("#1B2129"));
        v.setBackground(g);
        return v;
    }

    private void setActivity(boolean rx, boolean on) {
        if (rx) {
            rxOn = on;
            if (on) rxAt = System.currentTimeMillis();
        } else {
            txOn = on;
            if (on) txAt = System.currentTimeMillis();
        }
        redrawAct();
    }

    private void redrawAct() {
        if (tvRx == null || tvTx == null) return;
        long now = System.currentTimeMillis();
        paintChip(tvRx, "接收", rxOn, rxOn ? (now - rxAt) / 1000.0 : 0, true);
        paintChip(tvTx, "发射", txOn, txOn ? (now - txAt) / 1000.0 : 0, false);
    }

    private void paintChip(TextView v, String name, boolean on, double sec, boolean rx) {
        String accent = rx ? "#66BB6A" : "#EF5350";
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(7));
        if (on) {
            g.setColor(Color.parseColor(rx ? "#14321F" : "#3A1414"));
            g.setStroke(dp(1), Color.parseColor(accent));
        } else {
            g.setColor(Color.parseColor("#1B2129"));
        }
        v.setBackground(g);
        v.setTextColor(Color.parseColor(on ? accent : "#78909C"));
        v.setText(on ? (name + String.format("  %.1f 秒", sec)) : (name + "  空闲"));
    }

    /** 从主机日志判断收发：射频语音=接收，网络语音下发=发射 */
    private void trackActivity(String line) {
        if (line.indexOf("received RF voice header") >= 0) { setActivity(true, true); return; }
        if (line.indexOf("received network voice header") >= 0
                || line.indexOf("received network late entry") >= 0) { setActivity(false, true); return; }
        if (line.indexOf("network end of voice transmission") >= 0
                || line.indexOf("network watchdog has expired") >= 0) { setActivity(false, false); return; }
        if (line.indexOf("end of voice transmission") >= 0 && line.indexOf("RF") >= 0) { setActivity(true, false); }
    }

    // ---------- 最近通联（呼号 / ID / 城市 / 位置） ----------

    /** 从日志里抓最近一次通联的呼号、目标、GPS、别名 */
    private void trackCall(String line) {
        int iRf = line.indexOf("received RF voice header from ");
        int iNw = line.indexOf("received network voice header from ");
        int at = iRf >= 0 ? iRf : iNw;
        if (at >= 0) {
            String head = iRf >= 0 ? "received RF voice header from " : "received network voice header from ";
            String rest = line.substring(at + head.length()).trim();
            int to = rest.indexOf(" to ");
            // 新的一条进来前，把当前这条推到左栏「上一条」
            rc2Call = rcCall; rc2Gps = rcGps; rc2Target = rcTarget; rc2Src = rcSrc; rc2Alias = rcAlias; rc2At = rcAt;
            rcCall = to > 0 ? rest.substring(0, to).trim() : rest;
            rcTarget = to > 0 ? rest.substring(to + 4).trim() : "";
            rcSrc = iRf >= 0 ? "射频" : "网络";
            rcGps = "";
            rcAlias = "";
            rcAt = System.currentTimeMillis();
            renderRecent();
            if (aprs != null && aprs.isRunning()) aprsQso(rcCall, rcTarget, rcSrc);
            return;
        }
        if (line.indexOf("GPS position [") >= 0) {
            int a = line.indexOf("GPS position [");
            int b = line.indexOf(']', a);
            if (b > a) {
                rcGps = line.substring(a + "GPS position [".length(), b).trim();
                renderRecent();
            }
            return;
        }
        if (line.indexOf("DMR Talker Alias") >= 0) {
            int a = line.indexOf('\'');
            int b = line.lastIndexOf('\'');
            if (a >= 0 && b > a + 1) {
                rcAlias = line.substring(a + 1, b).trim();
                renderRecent();
                // header 里只有数字 ID 时，等别名收全了才发 APRS 通联包
                if (aprs != null && aprs.isRunning() && aliasComplete(line)) {
                    String first = firstToken(rcAlias);
                    if (isCallish(first)) aprsQso(first, rcTarget, rcSrc);
                }
            }
        }
    }

    private static String firstToken(String s) {
        String t = s == null ? "" : s.trim();
        int sp = t.indexOf(' ');
        return sp > 0 ? t.substring(0, sp) : t;
    }

    /**
     * Talker Alias 分片到达时判断是否收全。
     * 源码格式（DMRTA.cpp）：DMR Talker Alias (Data Format %u, Received %u/%u char): '%s'
     * 注意 '%s' 里面就是别名文本，文本本身可能含 " char" 或斜杠，
     * 所以只能在 "Received " 之后、" char)" 之前取两组数字，不能搜整行末尾。
     */
    private boolean aliasComplete(String line) {
        int ri = line.indexOf("Received ");
        if (ri < 0) return true;
        int slash = line.indexOf('/', ri);
        int ch = line.indexOf(" char", ri);
        if (slash < 0 || ch < 0 || ch < slash) return true;
        try {
            String a = line.substring(ri + 9, slash).trim();
            String b = line.substring(slash + 1, ch).trim();
            // 两组都必须是纯数字，否则说明切到的不是计数字段
            for (int i = 0; i < a.length(); i++)
                if (!Character.isDigit(a.charAt(i))) return true;
            for (int i = 0; i < b.length(); i++)
                if (!Character.isDigit(b.charAt(i))) return true;
            return Integer.parseInt(a) >= Integer.parseInt(b);
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean isCallish(String s) {
        if (s == null || s.length() < 3 || s.length() > 12) return false;
        boolean hasLetter = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) hasLetter = true;
            else if (!Character.isDigit(c) && c != '-') return false;
        }
        return hasLetter;
    }

    /** 通联包发送：数字 ID 先查呼号库换成呼号，查不到就等 Talker Alias */
    private void aprsQso(String call, String target, String src) {
        if (aprs == null || !aprs.isRunning()) return;
        String c = call == null ? "" : call.trim();
        if (isDigits(c)) {
            String cb = IdsLookup.pick(IdsLookup.find(c), 1);
            if (cb.length() == 0) return;
            c = cb;
        }
        aprs.qso(c, target, src);
    }

    private void renderRecent() {
        if (tvRcCall == null) return;
        renderSlot(tvRcCall, tvRcId, tvRcWhere, tvRcPos, tvRcMeta,
                rcCall, rcGps, rcTarget, rcSrc, rcAlias, rcAt, "等待接收…", 24, true);
        renderSlot(tvRc2Call, tvRc2Id, tvRc2Where, null, tvRc2Meta,
                rc2Call, rc2Gps, rc2Target, rc2Src, rc2Alias, rc2At, "还没有上一条", 18, false);
    }

    private void renderSlot(TextView vCall, TextView vId, TextView vWhere, TextView vPos, TextView vMeta,
                            String call, String gps, String target, String src, String alias, long at,
                            String emptyMeta, int callSp, boolean withPos) {
        if (vCall == null) return;
        String name = call == null ? "" : call;
        vCall.setText(name.length() > 0 ? name : "—");
        vCall.setTextColor(Color.parseColor(name.length() > 0 ? "#E6EDF3" : "#607D8B"));
        vCall.setTextSize(callSp);

        String[] f = name.length() > 0 ? IdsLookup.find(name) : null;
        String id = IdsLookup.pick(f, 0);
        if (id.length() == 0 && isDigits(name)) id = name;
        String callFromDb = IdsLookup.pick(f, 1);
        if (isDigits(name) && callFromDb.length() > 0) vCall.setText(callFromDb);
        vId.setText(id.length() > 0 ? ((withPos ? "DMR ID " : "ID ") + id) : (withPos ? "DMR ID —" : "ID —"));

        String where = IdsLookup.where(f);
        if (name.length() == 0) vWhere.setText("城市 —");
        else if (where.length() > 0) vWhere.setText(where);
        else if (IdsLookup.size() == 0) vWhere.setText("城市 —（先点「呼号库」）");
        else vWhere.setText("城市 —（库里没有）");

        String nm = IdsLookup.pick(f, 2);
        if (nm.length() == 0) nm = alias == null ? "" : alias;

        if (withPos && vPos != null) {
            StringBuilder pos = new StringBuilder();
            pos.append(gps != null && gps.length() > 0 ? ("位置 " + gps) : "位置 —");
            if (nm.length() > 0) pos.append("   ·   ").append(nm);
            vPos.setText(pos.toString());
        }

        StringBuilder meta = new StringBuilder();
        if (withPos) {
            if (target != null && target.length() > 0) meta.append(target).append(" · ");
            if (src != null && src.length() > 0) meta.append(src).append(" · ");
            meta.append(agoText(System.currentTimeMillis() - at));
        } else {
            // 左栏窄，用紧凑写法
            if (target != null && target.length() > 0) meta.append(target).append(" · ");
            meta.append(agoText(System.currentTimeMillis() - at));
            if (nm.length() > 0 && at > 0) meta.append(" · ").append(nm);
        }
        vMeta.setText(at == 0 ? emptyMeta : meta.toString());
    }

    private String agoText(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        if (s < 5) return "刚刚";
        if (s < 60) return s + " 秒前";
        long m = s / 60;
        if (m < 60) return m + " 分钟前";
        return (m / 60) + " 小时前";
    }

    private boolean isDigits(String s) {
        if (s == null || s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private void ensureIds() {
        if (idsLoading || IdsLookup.isLoaded()) return;
        idsLoading = true;
        new Thread(new Runnable() {
            public void run() {
                File f = new File(getFilesDir(), IdsLookup.FILE);
                // 安装包里不再塞 4.4 MB 的呼号库（占包体八成），首次用到时从发布页拉一次
                if (!f.exists() || f.length() < 1024) {
                    if (!unpackIdsAsset(f)) fetchIds(f);
                }
                IdsLookup.load(getFilesDir());
                runOnUiThread(new Runnable() {
                    public void run() {
                        idsLoading = false;
                        renderRecent();
                    }
                });
            }
        }).start();
    }

    /** 老版本安装包/assets 里还带 gz 时走这里；现在一般没有，返回 false 交给 fetchIds */
    private boolean unpackIdsAsset(File dst) {
        java.io.InputStream raw = null;
        try {
            raw = getAssets().open("ids-detail.dat.gz");
        } catch (Throwable noAsset) {
            return false;
        }
        return gunzipTo(raw, dst);
    }

    /** 从 GitHub 发布页拉 ids-detail.dat.gz（约 4.2 MB，只拉一次），失败就当没呼号库，不影响主机运行 */
    private void fetchIds(File dst) {
        if (idsFetchTried || !netOk()) return;
        idsFetchTried = true;
        HostCore.log("呼号库不在本地，开始下载（约 4.2 MB，仅首次）…");
        runOnUiThread(new Runnable() {
            public void run() { setStatus("正在下载呼号库…", "#FFB74D"); }
        });
        java.io.InputStream in = null;
        java.net.HttpURLConnection c = null;
        try {
            java.net.URL u = new java.net.URL(IDS_GZ_URL);
            c = (java.net.HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.connect();
            int code = c.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            in = new java.io.BufferedInputStream(c.getInputStream(), 1 << 16);
            boolean ok = gunzipTo(in, dst);
            HostCore.log(ok ? "呼号库下载完成：" + (dst.length() / 1024) + " KB"
                    : "呼号库解压失败");
            runOnUiThread(new Runnable() {
                public void run() { setStatus("空闲", "#FFB74D"); }
            });
        } catch (Throwable t) {
            HostCore.log("呼号库下载失败：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage())
                    + "（可以点「呼号库」页里的更新按钮重试）");
            runOnUiThread(new Runnable() {
                public void run() { setStatus("空闲", "#FFB74D"); }
            });
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            try { if (c != null) c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private boolean netOk() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) {
            return true;   // 判断不了就试一次，失败也不影响别的
        }
    }

    /** 把 gz 流解到 dst（先写 .tmp 再改名，断电不会留半个文件） */
    private boolean gunzipTo(java.io.InputStream raw, File dst) {
        java.io.InputStream is = null;
        java.io.OutputStream os = null;
        try {
            is = new java.util.zip.GZIPInputStream(
                    new java.io.BufferedInputStream(raw, 1 << 16), 1 << 16);
            File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
            os = new java.io.BufferedOutputStream(new java.io.FileOutputStream(tmp), 1 << 16);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            os.close();
            os = null;
            if (dst.exists()) dst.delete();
            return tmp.renameTo(dst) && dst.length() > 1024;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { if (is != null) is.close(); } catch (Throwable ignored) { }
            try { if (os != null) os.close(); } catch (Throwable ignored) { }
        }
    }

    // ---------- 权限 ----------

    private boolean hasBtPermission() {        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestBtPermission() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBtPermission()) {
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
            }, REQ_BT);
        }
    }

    /** API 33+ 的通知权限；用户拒绝不影响主机运行，只是看不到前台服务通知 */
    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT) {
            refreshDevices();
        }
    }

    // ---------- 设备列表 ----------

    private void refreshDevices() {
        if (deviceAdapter == null) return;

        // 用「地址」当锚点记住当前选中项，顺序变化后也能还原，避免界面显示 MMDVM 实际连到别的设备
        int oldPos = spDevice == null ? -1 : spDevice.getSelectedItemPosition();
        if (oldPos >= 0 && oldPos < deviceKeys.size()) keepDeviceKey = deviceKeys.get(oldPos);

        deviceAdapter.clear();
        deviceKeys.clear();

        int mode = spMode == null ? 0 : spMode.getSelectedItemPosition();

        if (mode == 0) {
            if (!hasBtPermission()) {
                deviceAdapter.add("（需要蓝牙权限）");
                requestBtPermission();
                return;
            }
            android.bluetooth.BluetoothAdapter adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) { deviceAdapter.add("（本机没有蓝牙）"); return; }
            if (!adapter.isEnabled()) { deviceAdapter.add("（蓝牙未打开）"); return; }
            Set<android.bluetooth.BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) { deviceAdapter.add("（没有已配对的设备）"); return; }

            // 系统返回的是无序集合，每次刷新顺序都可能变 → 自己排一次，保证列表稳定
            List<android.bluetooth.BluetoothDevice> list =
                    new ArrayList<android.bluetooth.BluetoothDevice>(bonded);
            Collections.sort(list, new Comparator<android.bluetooth.BluetoothDevice>() {
                public int compare(android.bluetooth.BluetoothDevice a, android.bluetooth.BluetoothDevice b) {
                    String na = devName(a), nb = devName(b);
                    boolean ma = na.toUpperCase().contains("MMDVM");
                    boolean mb = nb.toUpperCase().contains("MMDVM");
                    if (ma != mb) return ma ? -1 : 1;              // 热点板固定排第一
                    int c = na.compareToIgnoreCase(nb);
                    return c != 0 ? c : a.getAddress().compareTo(b.getAddress());
                }
            });
            for (android.bluetooth.BluetoothDevice d : list) {
                deviceAdapter.add(devName(d) + "  " + d.getAddress());
                deviceKeys.add(d.getAddress());
            }
        } else if (mode == 1) {
            List<UsbDevice> list = UsbCdc.candidates(this);
            if (list.isEmpty()) { deviceAdapter.add("（没找到 USB 串口设备，插上 OTG 再刷新）"); return; }
            for (UsbDevice d : list) {
                deviceAdapter.add(UsbCdc.describe(d));
                deviceKeys.add(d.getDeviceName());
            }
        } else {
            deviceAdapter.add("（不使用硬件）");
            deviceKeys.add("");
        }

        // 重排后把选中项还原回去：优先按地址找回，找不到就选第一项
        if (deviceKeys.size() > 0) {
            int pos = keepDeviceKey == null ? -1 : deviceKeys.indexOf(keepDeviceKey);
            if (pos < 0) pos = 0;
            spDevice.setSelection(pos);
        }
    }

    private static String devName(android.bluetooth.BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null || n.length() == 0 ? "未知设备" : n;
        } catch (Throwable t) {
            return "未知设备";
        }
    }

    // ---------- 自动识别 ----------

    private void autoDetect() {
        if (deviceAdapter == null) return;
        int mode = spMode == null ? 0 : spMode.getSelectedItemPosition();
        refreshDevices();

        if (mode == 0) {
            int best = -1;
            for (int i = 0; i < deviceAdapter.getCount() && i < deviceKeys.size(); i++) {
                String label = deviceAdapter.getItem(i);
                if (label == null) continue;
                if (label.toUpperCase().contains("MMDVM")) { best = i; break; }
            }
            if (best < 0 && deviceKeys.size() > 0) best = 0;
            if (best < 0) { appendLog("自动识别：没有找到已配对的蓝牙设备，先到系统蓝牙里配对热点板"); return; }
            spDevice.setSelection(best);
            setStatus("已识别：" + deviceAdapter.getItem(best), "#4FC3F7");
            appendLog("自动识别：选中蓝牙 " + deviceAdapter.getItem(best)
                    + (deviceKeys.get(best).isEmpty() ? "" : "  点「启动主机」开跑"));
        } else if (mode == 1) {
            List<UsbDevice> list = UsbCdc.candidates(this);
            if (list.isEmpty()) { appendLog("自动识别：没找到 USB 串口设备，插上 OTG 线再试"); return; }
            int best = -1;
            for (int i = 0; i < list.size(); i++) {
                int vid = list.get(i).getVendorId();
                // CH340 / CP210x / FTDI / PL2303 都是常见的热点板串口芯片
                if (vid == 0x1A86 || vid == 0x10C4 || vid == 0x0403 || vid == 0x067B) { best = i; break; }
            }
            if (best < 0) best = 0;
            String name = list.get(best).getProductName();
            spDevice.setSelection(best);
            setStatus("已识别：" + (name == null ? "USB 串口" : name), "#4FC3F7");
            appendLog("自动识别：选中 USB " + (name == null ? "" : name) + "  " + list.get(best).getDeviceName());
        } else {
            appendLog("自动识别：当前是「不接硬件」模式，不需要选设备");
        }
    }

    // ---------- 启动 ----------

    /** 出厂 ini 已去掉呼号与密码，首次使用必须先填自己的参数 */
    private boolean iniReady() {
        String cs = "", id = "", pw = "";
        try {
            java.io.File f = iniFile();
            if (f != null && f.exists()) {
                List<String> lines = new ArrayList<String>();
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) lines.add(line.trim());
                r.close();
                boolean inDmrNet = false;
                for (String s : lines) {
                    if (s.startsWith("[")) { inDmrNet = s.equalsIgnoreCase("[DMR Network]"); continue; }
                    if (s.startsWith("Callsign=") && cs.isEmpty()) cs = s.substring(9).trim();
                    if (s.startsWith("Id=") && id.isEmpty()) id = s.substring(3).trim();
                    if (inDmrNet && s.startsWith("Password=")) pw = s.substring(9).trim();
                }
            }
        } catch (Throwable ignored) { }

        boolean badCs = cs.length() == 0 || "N0CALL".equalsIgnoreCase(cs);
        boolean badId = id.length() == 0 || "0".equals(id) || "1234567".equals(id);
        boolean badPw = pw.length() == 0;
        if (!badCs && !badId && !badPw) return true;

        String miss = (badCs ? "呼号 " : "") + (badId ? "DMR ID " : "") + (badPw ? "服务器密码 " : "");
        setStatus("还没填自己的参数：" + miss, "#FFB74D");
        new AlertDialog.Builder(this)
                .setTitle("先填自己的参数")
                .setMessage("这个版本不再自带任何呼号、ID 和 Brandmeister 密码。\n\n缺少：" + miss
                        + "\n\n点「去配置」填写后保存，再点「启动主机」。")
                .setPositiveButton("去配置", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { editConfig(); }
                })
                .setNegativeButton("取消", null)
                .show();
        return false;
    }

    private void doStart() {
        if (HostCore.isRunning()) {
            appendLog("已经在运行了");
            return;
        }
        if (!iniReady()) return;
        loginHintShown = false;
        repairHintShown = false;
        int mode = spMode.getSelectedItemPosition();
        int idx = spDevice.getSelectedItemPosition();
        if (idx < 0 || idx >= deviceKeys.size()) {
            appendLog("请先选择设备");
            return;
        }
        String key = deviceKeys.get(idx);

        Intent i = new Intent(this, HostService.class);
        i.setAction(HostService.ACTION_START);
        if (mode == 0) {
            i.putExtra(HostService.EXTRA_MODE, HostCore.MODE_BT);
            i.putExtra(HostService.EXTRA_BT, key);
        } else if (mode == 1) {
            UsbDevice d = UsbCdc.findByName(this, key);
            if (d != null && !UsbCdc.hasPermission(this, d)) {
                UsbCdc.requestPermission(this, d);
                appendLog("已弹出 USB 授权，允许后再点一次启动");
                return;
            }
            i.putExtra(HostService.EXTRA_MODE, HostCore.MODE_USB);
            i.putExtra(HostService.EXTRA_USB, key);
        } else {
            i.putExtra(HostService.EXTRA_MODE, HostCore.MODE_NONE);
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    // ---------- BM 服务器列表（对齐 PC 面板的「服务器与数据」页） ----------

    private void refreshSrvList(List<BmServers.Entry> all, List<String> shown,
                                List<BmServers.Entry> shownRef, DarkAdapter ad,
                                String kw, boolean onlineOnly, TextView tvStat) {
        shown.clear();
        shownRef.clear();
        String k = kw == null ? "" : kw.trim().toLowerCase();
        for (BmServers.Entry e : all) {
            if (onlineOnly && !"在线".equals(e.state)) continue;
            if (k.length() > 0) {
                String hay = (e.id + " " + e.region + " " + e.host + " " + e.port).toLowerCase();
                if (!hay.contains(k)) continue;
            }
            shownRef.add(e);
            shown.add(e.label());
        }
        ad.notifyDataSetChanged();
    }

    private void openServers() {
        final List<BmServers.Entry> all = BmServers.load(this);
        final List<String> shown = new ArrayList<String>();
        final List<BmServers.Entry> shownRef = new ArrayList<BmServers.Entry>();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(12), dp(4));

        final EditText etFilter = new EditText(this);
        etFilter.setHint("筛选：中国 / 46 / master");
        etFilter.setSingleLine(true);
        etFilter.setTextSize(13);
        etFilter.setTextColor(Color.parseColor("#CFD8DC"));
        etFilter.setHintTextColor(Color.parseColor("#607D8B"));
        etFilter.setBackgroundColor(Color.parseColor("#0B0F14"));
        etFilter.setPadding(dp(8), dp(6), dp(8), dp(6));
        box.addView(etFilter);

        final CheckBox cbOnline = new CheckBox(this);
        cbOnline.setText("只看在线");
        cbOnline.setTextSize(13);
        cbOnline.setTextColor(Color.parseColor("#CFD8DC"));
        box.addView(cbOnline);

        final TextView tvStat = new TextView(this);
        tvStat.setTextSize(11);
        tvStat.setTextColor(Color.parseColor("#78909C"));
        tvStat.setText(DataTools.currentMaster(iniFile()) + "   共 " + all.size() + " 台");
        tvStat.setPadding(0, dp(2), 0, dp(4));
        box.addView(tvStat);

        final DarkAdapter ad = new DarkAdapter(this, shown, Color.parseColor("#CFD8DC"));

        final ListView lv = new ListView(this);
        lv.setAdapter(ad);
        lv.setBackgroundColor(Color.parseColor("#0B0F14"));
        int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.40);
        lv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        box.addView(lv);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, 0);

        final Button bCheck = makeButton("检测在线");
        bCheck.setTextSize(13);
        bCheck.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(bCheck);

        Button bReset = makeButton("恢复默认");
        bReset.setTextSize(13);
        bReset.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(bReset);
        box.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(4), 0, 0);

        Button bUpdate = makeButton("更新列表");
        bUpdate.setTextSize(13);
        bUpdate.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(bUpdate);

        Button bAdd = makeButton("添加服务器");
        bAdd.setTextSize(13);
        bAdd.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(bAdd);
        box.addView(row2);

        TextView tip = new TextView(this);
        tip.setText("点一行即把它填进 [DMR Network]。检测是对每台做一次 TCP 62031 探测（并发 8、1.5 秒超时）；"
                + "显示「主机可达」= 域名通但端口连不上，「超时/离线」多为网络或防火墙。探测失败不代表不能用，以日志 Logged into the master 为准。");
        tip.setTextSize(10);
        tip.setTextColor(Color.parseColor("#78909C"));
        tip.setPadding(0, dp(6), 0, 0);
        box.addView(tip);

        refreshSrvList(all, shown, shownRef, ad, "", false, tvStat);

        etFilter.addTextChangedListener(new android.text.TextWatcher() {
            public void afterTextChanged(android.text.Editable e) {
                refreshSrvList(all, shown, shownRef, ad, e.toString(), cbOnline.isChecked(), tvStat);
            }
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
        });

        cbOnline.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                refreshSrvList(all, shown, shownRef, ad, etFilter.getText().toString(), checked, tvStat);
            }
        });

        bCheck.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                bCheck.setEnabled(false);
                tvStat.setText("检测中…（并发 8，单台 1.5 秒超时）");
                new Thread(new Runnable() {
                    public void run() {
                        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
                        List<java.util.concurrent.Future<?>> fs = new ArrayList<java.util.concurrent.Future<?>>();
                        for (final BmServers.Entry e : all) {
                            fs.add(pool.submit(new Runnable() {
                                public void run() { e.state = DataTools.probe(e.host, e.port, 1500); }
                            }));
                        }
                        for (java.util.concurrent.Future<?> f : fs) {
                            try { f.get(); } catch (Throwable ignored) { }
                        }
                        pool.shutdown();
                        runOnUiThread(new Runnable() {
                            public void run() {
                                bCheck.setEnabled(true);
                                int online = 0;
                                for (BmServers.Entry e : all) if ("在线".equals(e.state)) online++;
                                tvStat.setText("检测完成：在线 " + online + " / " + all.size()
                                        + "    " + DataTools.currentMaster(iniFile()));
                                refreshSrvList(all, shown, shownRef, ad, etFilter.getText().toString(),
                                        cbOnline.isChecked(), tvStat);
                                appendLog("服务器检测完成：在线 " + online + " / " + all.size());
                            }
                        });
                    }
                }).start();
            }
        });

        bUpdate.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                bUpdate.setEnabled(false);
                tvStat.setText("正在从发布页拉取 servers.csv…");
                updateServerList(all, tvStat, etFilter, cbOnline, shown, shownRef, ad, new Runnable() {
                    public void run() { bUpdate.setEnabled(true); }
                });
            }
        });

        bAdd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                editServerDialog(null, all, tvStat, etFilter, cbOnline, shown, shownRef, ad);
            }
        });

        lv.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= shownRef.size()) return false;
                final BmServers.Entry e = shownRef.get(pos);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(e.id + " " + e.region + "   " + e.host + ":" + e.port)
                        .setItems(new String[] { "填入配置", "编辑这台", "删除这台" },
                                new android.content.DialogInterface.OnClickListener() {
                                    public void onClick(android.content.DialogInterface d, int which) {
                                        if (which == 1) {
                                            editServerDialog(e, all, tvStat, etFilter, cbOnline, shown, shownRef, ad);
                                        } else if (which == 2) {
                                            confirmDeleteServer(e, all, tvStat, etFilter, cbOnline, shown, shownRef, ad);
                                        }
                                    }
                                })
                        .show();
                return true;
            }
        });

        bReset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                all.clear();
                all.addAll(BmServers.defaults());
                BmServers.save(MainActivity.this, all);
                refreshSrvList(all, shown, shownRef, ad, etFilter.getText().toString(), cbOnline.isChecked(), tvStat);
                tvStat.setText("已恢复内置 " + all.size() + " 台    " + DataTools.currentMaster(iniFile()));
                appendLog("服务器列表已恢复默认（" + all.size() + " 台）");
            }
        });

        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= shownRef.size()) return;
                final BmServers.Entry e = shownRef.get(pos);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("填入配置")
                        .setMessage(e.id + " " + e.region + "\n" + e.host + ":" + e.port
                                + "\n\n把 MMDVM.ini 的 [DMR Network] 改成这台服务器？")
                        .setPositiveButton("填入", new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int w) {
                                ensureIni();
                                try {
                                    String s = DataTools.applyServer(iniFile(), e);
                                    tvStat.setText("已写入 " + s + "    " + DataTools.currentMaster(iniFile()));
                                    boolean running = HostCore.isRunning();
                                    appendLog("主服务器已改为 " + s + (running ? "，重启主机生效" : "，点「启动主机」生效"));
                                    setStatus("已切换：" + e.id + " " + e.region, "#4FC3F7");
                                } catch (Throwable t) {
                                    appendLog("写入配置失败：" + t.getMessage());
                                }
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Brandmeister 服务器")
                .setView(box)
                .setPositiveButton("关闭", null)
                .show();
        try {
            dlg.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.95),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        } catch (Throwable ignored) { }
    }

    // ---------- 服务器列表维护 ----------

    private void updateServerList(final List<BmServers.Entry> all, final TextView tvStat,
                                  final EditText etFilter, final CheckBox cbOnline,
                                  final List<String> shown, final List<BmServers.Entry> shownRef,
                                  final DarkAdapter ad, final Runnable done) {
        new Thread(new Runnable() {
            public void run() {
                String msg;
                try {
                    java.net.URL u = new java.net.URL(
                            "https://github.com/jjay436/mmdvm-bluetooth-console/releases/latest/download/servers.csv");
                    java.net.HttpURLConnection cn = (java.net.HttpURLConnection) u.openConnection();
                    cn.setConnectTimeout(8000);
                    cn.setReadTimeout(15000);
                    cn.setInstanceFollowRedirects(true);
                    cn.setRequestProperty("User-Agent", "MMDVMPhoneHost");
                    java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(cn.getInputStream(), "UTF-8"));
                    List<BmServers.Entry> remote = new ArrayList<BmServers.Entry>();
                    String line;
                    while ((line = r.readLine()) != null) {
                        line = line.trim();
                        if (line.length() == 0 || line.startsWith("#")) continue;
                        String[] p = line.split(",");
                        if (p.length < 4) continue;
                        if (p[0].trim().equalsIgnoreCase("id")) continue;
                        String host = p[3].trim();
                        if (host.length() == 0) continue;
                        int port = BmServers.BM_PORT;
                        try { port = Integer.parseInt(p[2].trim()); } catch (Throwable ignored) { }
                        remote.add(new BmServers.Entry(p[0].trim(), p[1].trim(), host, port));
                    }
                    r.close();
                    if (remote.isEmpty()) throw new Exception("发布页里的 servers.csv 是空的");
                    int added = 0, changed = 0;
                    for (BmServers.Entry n : remote) {
                        BmServers.Entry hit = null;
                        for (BmServers.Entry e : all) {
                            if (e.host.equalsIgnoreCase(n.host)) { hit = e; break; }
                        }
                        if (hit == null) {
                            all.add(n);
                            added++;
                        } else {
                            if (!hit.id.equals(n.id) || !hit.region.equals(n.region) || hit.port != n.port) changed++;
                            hit.id = n.id;
                            hit.region = n.region;
                            hit.port = n.port;
                        }
                    }
                    BmServers.save(MainActivity.this, all);
                    msg = "服务器列表已更新：新增 " + added + " 台，改动 " + changed + " 台，本地共 " + all.size() + " 台";
                } catch (Throwable t) {
                    msg = "更新失败：" + t.getMessage();
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    public void run() {
                        refreshSrvList(all, shown, shownRef, ad, etFilter.getText().toString(),
                                cbOnline.isChecked(), tvStat);
                        tvStat.setText(m);
                        appendLog(m);
                        if (done != null) done.run();
                    }
                });
            }
        }).start();
    }

    private EditText srvField(LinearLayout box, String hint, String value) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setSingleLine(true);
        et.setText(value == null ? "" : value);
        et.setTextSize(13);
        et.setTextColor(Color.parseColor("#CFD8DC"));
        et.setHintTextColor(Color.parseColor("#607D8B"));
        et.setBackgroundColor(Color.parseColor("#0B0F14"));
        et.setPadding(dp(8), dp(6), dp(8), dp(6));
        box.addView(et);
        return et;
    }

    private void editServerDialog(final BmServers.Entry target, final List<BmServers.Entry> all,
                                  final TextView tvStat, final EditText etFilter, final CheckBox cbOnline,
                                  final List<String> shown, final List<BmServers.Entry> shownRef,
                                  final DarkAdapter ad) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(8), dp(14), dp(4));

        final EditText etId = srvField(box, "编号（4 位，如 4602；自建可写 9999）", target == null ? "" : target.id);
        final EditText etRegion = srvField(box, "区域（如 中国）", target == null ? "" : target.region);
        final EditText etHost = srvField(box, "地址（如 4602.master.brandmeister.network）", target == null ? "" : target.host);
        final EditText etPort = srvField(box, "端口（默认 62031）", target == null ? "62031" : String.valueOf(target.port));

        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(target == null ? "添加服务器" : "编辑服务器")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null)
                .create();
        d.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            public void onShow(android.content.DialogInterface di) {
                ((AlertDialog) di).getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(new View.OnClickListener() {
                            public void onClick(View v) {
                                String id = etId.getText().toString().trim();
                                String region = etRegion.getText().toString().trim();
                                String host = etHost.getText().toString().trim();
                                String ps = etPort.getText().toString().trim();
                                if (id.length() == 0 || host.length() == 0) {
                                    Toast.makeText(MainActivity.this, "编号和地址不能为空", Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                int port;
                                try { port = Integer.parseInt(ps.length() == 0 ? "62031" : ps); }
                                catch (Throwable t) { port = -1; }
                                if (port < 1 || port > 65535) {
                                    Toast.makeText(MainActivity.this, "端口要写 1–65535", Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                if (region.length() == 0) region = "自建";
                                if (target == null) {
                                    all.add(new BmServers.Entry(id, region, host, port));
                                    appendLog("已添加服务器 " + id + " " + region + " " + host + ":" + port);
                                } else {
                                    target.id = id;
                                    target.region = region;
                                    target.host = host;
                                    target.port = port;
                                    appendLog("已修改服务器 " + id + " " + region + " " + host + ":" + port);
                                }
                                BmServers.save(MainActivity.this, all);
                                refreshSrvList(all, shown, shownRef, ad, etFilter.getText().toString(),
                                        cbOnline.isChecked(), tvStat);
                                tvStat.setText("已保存    " + DataTools.currentMaster(iniFile()));
                                d.dismiss();
                            }
                        });
            }
        });
        d.show();
    }

    private void confirmDeleteServer(final BmServers.Entry e, final List<BmServers.Entry> all,
                                     final TextView tvStat, final EditText etFilter, final CheckBox cbOnline,
                                     final List<String> shown, final List<BmServers.Entry> shownRef,
                                     final DarkAdapter ad) {
        new AlertDialog.Builder(this)
                .setTitle("删除这台服务器？")
                .setMessage(e.id + " " + e.region + "\n" + e.host + ":" + e.port
                        + "\n\n只从列表里删掉，不影响配置里当前使用的主服务器。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        all.remove(e);
                        BmServers.save(MainActivity.this, all);
                        appendLog("已删除服务器 " + e.id + " " + e.host);
                        refreshSrvList(all, shown, shownRef, ad, etFilter.getText().toString(),
                                cbOnline.isChecked(), tvStat);
                        tvStat.setText("已删除    " + DataTools.currentMaster(iniFile()) + "   共 " + all.size() + " 台");
                    }
                })
                .show();
    }

    // ---------- 呼号库 ----------

    private void openIds() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(6));

        final TextView tvInfo = new TextView(this);
        tvInfo.setTextSize(12);
        tvInfo.setTextColor(Color.parseColor("#CFD8DC"));
        tvInfo.setText(DataTools.idsInfo(getFilesDir()));
        box.addView(tvInfo);

        TextView tip = new TextView(this);
        tip.setText("城市/姓名来自预置呼号库（ids-detail.dat，约 32 万条，不再打进安装包，"
                + "首次用到时自动从发布页下载约 4.2 MB，日志里能看到进度；没有网络时只影响「城市」显示，主机照常运行）。\n"
                + "这页的「下载更新」是从 database.radioid.net/static/user.csv（约 17 MB）重新裁一份 DMRIds.dat 给 MMDVMHost 用，更新完要重启主机才生效。");
        tip.setTextSize(10);
        tip.setTextColor(Color.parseColor("#78909C"));
        tip.setPadding(0, dp(6), 0, dp(8));
        box.addView(tip);

        final Button bUp = makeButton("下载更新呼号库");
        bUp.setTextColor(Color.parseColor("#4FC3F7"));
        box.addView(bUp);

        bUp.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                bUp.setEnabled(false);
                tvInfo.setText("正在下载…");
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            final int n = DataTools.updateIds(getFilesDir(), new DataTools.Progress() {
                                public void onStatus(final String text) {
                                    runOnUiThread(new Runnable() {
                                        public void run() { tvInfo.setText(text); }
                                    });
                                }
                            });
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    bUp.setEnabled(true);
                                    tvInfo.setText("更新完成，共 " + n + " 条\n" + DataTools.idsInfo(getFilesDir()));
                                    appendLog("呼号库已更新：" + n + " 条" + (HostCore.isRunning() ? "（重启主机生效）" : ""));
                                    setStatus("呼号库已更新：" + n + " 条", "#4FC3F7");
                                }
                            });
                            final File dir = getFilesDir();
                            IdsLookup.reload(dir);
                            runOnUiThread(new Runnable() {
                                public void run() { renderRecent(); }
                            });
                        } catch (final Throwable t) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    bUp.setEnabled(true);
                                    tvInfo.setText("更新失败：" + t.getMessage() + "\n" + DataTools.idsInfo(getFilesDir()));
                                    appendLog("呼号库更新失败：" + t.getMessage());
                                }
                            });
                        }
                    }
                }).start();
            }
        });

        new AlertDialog.Builder(this)
                .setTitle("呼号库（DMRIds.dat）")
                .setView(box)
                .setPositiveButton("关闭", null)
                .show();
    }

    // ---------- 配置编辑 ----------

    private File iniFile() {
        return new File(getFilesDir(), "MMDVM.ini");
    }

    private void ensureIni() {
        File f = iniFile();
        if (f.exists()) {
            // v1.24：老用户的 ini 里 DisplayLevel=1，等于把 Debug 级日志也全打到 stdout 管道里。
            // 注意这不是「收不到 Talker Alias / GPS position」的根因：Log.cpp 的判定是
            // level >= DisplayLevel，level 1 时 LogMessage 本来就在 stdout 上；
            // 1 → 2 只是关掉 Debug、少刷屏。这里做一次性迁移。
            try {
                java.util.List<String> ls = readIniLines();
                if (upgradeDisplayLevel(ls)) {
                    StringBuilder sb = new StringBuilder();
                    for (String s : ls) sb.append(s).append('\n');
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                    fo.write(sb.toString().getBytes("UTF-8"));
                    fo.close();
                    appendLog("配置：DisplayLevel 1 → 2（关掉 Debug 级日志刷屏；Talker Alias / GPS 位置是 Message 级，不受影响）");
                }
            } catch (Throwable ignored) { }
            return;
        }
        try {
            InputStream in = getAssets().open("MMDVM.ini");
            FileOutputStream out = new FileOutputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
        } catch (Exception ignored) { }
    }

    /** [Log] 段的 DisplayLevel < 2 时改成 2；返回是否改动 */
    private boolean upgradeDisplayLevel(java.util.List<String> lines) {
        boolean inLog = false;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.startsWith("[")) {
                inLog = t.equalsIgnoreCase("[Log]");
                continue;
            }
            if (!inLog) continue;
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            if (!t.substring(0, eq).trim().equalsIgnoreCase("DisplayLevel")) continue;
            String v = t.substring(eq + 1).trim();
            int n;
            try { n = Integer.parseInt(v); } catch (Throwable x) { return false; }
            if (n >= 2 || n == 0) return false;   // 0=不输出，属于用户明确选择
            lines.set(i, "DisplayLevel=2");
            return true;
        }
        return false;
    }

    // ---------- 基本设置（小白用，不用碰 ini） ----------

    private java.util.List<String> readIniLines() {
        java.util.List<String> out = new ArrayList<String>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(iniFile()), "UTF-8"));
            String l;
            while ((l = r.readLine()) != null) out.add(l);
            r.close();
        } catch (Exception ignored) { }
        return out;
    }

    private String iniGet(java.util.List<String> lines, String sec, String key) {
        boolean in = false;
        for (String s : lines) {
            String t = s.trim();
            if (t.startsWith("[")) { in = t.equalsIgnoreCase("[" + sec + "]"); continue; }
            if (in && t.startsWith(key + "=")) return t.substring(key.length() + 1).trim();
        }
        return "";
    }

    private void iniSet(java.util.List<String> lines, String sec, String key, String val) {
        int hdr = -1, secEnd = -1;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (hdr < 0) {
                if (t.equalsIgnoreCase("[" + sec + "]")) hdr = i;
                continue;
            }
            if (t.startsWith("[")) { secEnd = i; break; }
            if (t.startsWith(key + "=")) { lines.set(i, key + "=" + val); return; }
        }
        if (hdr < 0) { lines.add("[" + sec + "]"); lines.add(key + "=" + val); return; }
        lines.add(secEnd < 0 ? lines.size() : secEnd, key + "=" + val);
    }

    private EditText formField(LinearLayout box, String label, String value, String hint, boolean password) {
        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(12);
        lb.setTextColor(Color.parseColor("#78909C"));
        lb.setPadding(0, dp(8), 0, dp(2));
        box.addView(lb);

        EditText et = new EditText(this);
        et.setText(value);
        et.setHint(hint);
        et.setSingleLine(true);
        et.setTextSize(14);
        et.setTextColor(Color.parseColor("#CFD8DC"));
        et.setHintTextColor(Color.parseColor("#546E7A"));
        et.setBackgroundColor(Color.parseColor("#0B0F14"));
        et.setPadding(dp(8), dp(6), dp(8), dp(6));
        if (password) et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(et);
        return et;
    }

    private String hzToMhz(String hz) {
        try {
            double v = Double.parseDouble(hz.trim());
            if (v > 10000) return String.format(java.util.Locale.US, "%.6f", v / 1000000.0);
        } catch (Exception ignored) { }
        return hz;
    }

    private String mhzToHz(String mhz) {
        try {
            double v = Double.parseDouble(mhz.trim());
            if (v > 0 && v < 10000) return String.valueOf(Math.round(v * 1000000.0));
        } catch (Exception ignored) { }
        return mhz.trim();
    }

    // ---------- APRS 上传 ----------

    private int toIntOr(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
    }

    private double toDoubleOr(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Throwable t) { return def; }
    }

    private boolean writeIni(java.util.List<String> ls) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String s : ls) sb.append(s).append('\n');
            FileOutputStream fo = new FileOutputStream(iniFile());
            fo.write(sb.toString().getBytes("UTF-8"));
            fo.close();
            return true;
        } catch (Exception e) {
            setStatus("保存失败：" + e.getMessage(), "#EF5350");
            return false;
        }
    }

    private boolean hasLocationPerm() {
        if (android.os.Build.VERSION.SDK_INT < 23) return true;
        try {
            return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void askLocationPerm() {
        if (android.os.Build.VERSION.SDK_INT < 23 || hasLocationPerm()) return;
        try {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 4211);
        } catch (Throwable ignored) { }
    }

    /** 取系统最近的定位；成功则写入 gpsLat/gpsLon */
    private boolean gpsFix() {
        try {
            if (!hasLocationPerm()) return false;
            android.location.LocationManager lm = (android.location.LocationManager)
                    getSystemService(LOCATION_SERVICE);
            if (lm == null) return false;
            android.location.Location best = null;
            String[] provs = new String[]{android.location.LocationManager.GPS_PROVIDER,
                    android.location.LocationManager.NETWORK_PROVIDER,
                    android.location.LocationManager.PASSIVE_PROVIDER};
            for (String p : provs) {
                android.location.Location l = null;
                try { l = lm.getLastKnownLocation(p); } catch (Throwable ignored) { }
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best == null) return false;
            gpsLat = best.getLatitude();
            gpsLon = best.getLongitude();
            gpsAt = best.getTime();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 从 ini 的 [APRS] 段加载到 aprs 对象 */
    private void applyAprsFromIni() {
        ensureIni();
        java.util.List<String> ls = readIniLines();
        if (aprs == null) {
            aprs = new AprsUploader(new AprsUploader.Listener() {
                public void onLog(final String line) {
                    runOnUiThread(new Runnable() {
                        public void run() { aprsAppend(line); }
                    });
                }

                public void onState(final boolean online, final String text) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            aprsAppend((online ? "● " : "○ ") + text);
                            if (tvAprsState != null) {
                                tvAprsState.setText("APRS " + text);
                                tvAprsState.setVisibility(View.VISIBLE);
                            }
                        }
                    });
                }

                /** GPS 模式：每个位置包发送前调用，重新读系统定位，而不是用启动时冻结的坐标 */
                public double[] locate() {
                    if (!gpsFix()) return null;
                    // 超过 30 分钟的旧定位当作废，宁可退回固定坐标也不上报一个早就过期的点
                    if (System.currentTimeMillis() - gpsAt > 30 * 60 * 1000L) return null;
                    return new double[]{gpsLat, gpsLon};
                }
            });
        }
        AprsUploader a = aprs;
        String h = iniGet(ls, "APRS", "Host");
        a.host = h.length() == 0 ? "rotate.aprs2.net" : h;
        a.port = toIntOr(iniGet(ls, "APRS", "Port"), 14580);
        String c = iniGet(ls, "APRS", "Call");
        if (c.length() == 0) {
            String base = iniGet(ls, "General", "Callsign");
            c = base.length() > 0 ? base + "-10" : "";
        }
        a.call = c;
        a.pass = iniGet(ls, "APRS", "Pass");
        a.lat = toDoubleOr(iniGet(ls, "APRS", "Lat"), 0);
        a.lon = toDoubleOr(iniGet(ls, "APRS", "Lon"), 0);
        String cm = iniGet(ls, "APRS", "Comment");
        a.comment = cm.length() == 0 ? "MMDVM DMR" : cm;
        a.intervalMin = toIntOr(iniGet(ls, "APRS", "Interval"), 10);
        a.useGps = "gps".equalsIgnoreCase(iniGet(ls, "APRS", "Source"));
        a.sendQso = !"0".equals(iniGet(ls, "APRS", "Qso"));
        String f = hzToMhz(iniGet(ls, "Info", "TXFrequency"));
        try {
            f = String.format(java.util.Locale.US, "%.3f", Double.parseDouble(f));
        } catch (Throwable ignored) { }
        a.freqMhz = f;
    }

    private void aprsAppend(String s) {
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date());
        aprsLogBuf.append(stamp).append("  ").append(s).append('\n');
        if (aprsLogBuf.length() > 6000) aprsLogBuf.delete(0, aprsLogBuf.length() - 6000);
        if (aprsLogView == null) return;
        aprsLogView.setText(aprsLogBuf.toString());
        final View par = (View) aprsLogView.getParent();
        if (par instanceof ScrollView) {
            par.post(new Runnable() {
                public void run() { ((ScrollView) par).fullScroll(View.FOCUS_DOWN); }
            });
        }
    }

    /** 按 ini 当前设置启动，GPS 取不到时回退固定坐标 */
    private void startAprsNow() {
        applyAprsFromIni();
        if (aprs.call == null || aprs.call.trim().length() < 3) {
            appendLog("APRS：呼号没填（例如 BG7ABC-10）");
            return;
        }
        if (aprs.useGps) {
            if (!hasLocationPerm()) {
                askLocationPerm();
                appendLog("APRS：使用 GPS 需要定位权限，已弹窗，允许后再点「开始上传」");
                return;
            }
            if (gpsFix()) {
                double la = gpsLat, lo = gpsLon;
                aprs.lat = la;
                aprs.lon = lo;
                appendLog(String.format(java.util.Locale.US,
                        "APRS：已取系统定位 %.4f, %.4f", la, lo));
            } else {
                appendLog("APRS：暂时取不到系统定位，本次改用配置里的固定坐标");
                aprs.useGps = false;
            }
        }
        if (aprs.lat == 0 && aprs.lon == 0) {
            appendLog("APRS：坐标是 0,0，先在页面里填纬度/经度");
            return;
        }
        aprs.start();
        appendLog("APRS：开始上传 " + aprs.call.trim() + " → " + aprs.host + ":" + aprs.port);
    }

    private void autoStartAprs() {
        try {
            ensureIni();
            String en = iniGet(readIniLines(), "APRS", "Enable");
            if (!"1".equals(en)) return;
            appendLog("APRS：已启用，正在连接 " + "rotate.aprs2.net");
            applyAprsFromIni();
            if (aprs == null || aprs.isRunning()) return;
            if (aprs.useGps && hasLocationPerm() && gpsFix()) {
                aprs.lat = gpsLat;
                aprs.lon = gpsLon;
            }
            if (aprs.lat == 0 && aprs.lon == 0) {
                appendLog("APRS：坐标还没填，跳过自动上传");
                return;
            }
            aprs.start();
            appendLog("APRS：按配置自动开始上传 " + aprs.call);
        } catch (Throwable t) {
            appendLog("APRS 自动启动失败：" + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    private void openAprs() {
        ensureIni();
        final java.util.List<String> lines = readIniLines();
        applyAprsFromIni();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(6), dp(14), dp(6));

        final CheckBox cbEnable = new CheckBox(this);
        cbEnable.setText("启用 APRS-IS 上传");
        cbEnable.setTextSize(13);
        cbEnable.setTextColor(Color.parseColor("#CFD8DC"));
        cbEnable.setChecked("1".equals(iniGet(lines, "APRS", "Enable")));
        box.addView(cbEnable);

        String h0 = iniGet(lines, "APRS", "Host");
        String p0 = iniGet(lines, "APRS", "Port");
        String c0 = iniGet(lines, "APRS", "Call");
        if (c0.length() == 0) {
            String base = iniGet(lines, "General", "Callsign");
            c0 = base.length() > 0 ? base + "-10" : "";
        }
        final EditText etHost = formField(box, "服务器", h0.length() == 0 ? "rotate.aprs2.net" : h0, "rotate.aprs2.net", false);
        final EditText etPort = formField(box, "端口", p0.length() == 0 ? "14580" : p0, "14580", false);
        final EditText etCall = formField(box, "呼号（建议加 -10）", c0, "例如 BG7ABC-10", false);
        final EditText etPass = formField(box, "Passcode", iniGet(lines, "APRS", "Pass"), "点下面「自动算」", false);

        Button btnPc = makeButton("自动算 Passcode");
        btnPc.setTextSize(12);
        btnPc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String cs = etCall.getText().toString().trim();
                if (cs.length() < 3) { setStatus("先填呼号", "#FFB74D"); return; }
                etPass.setText(String.valueOf(AprsUploader.passcodeOf(cs)));
            }
        });
        box.addView(btnPc);

        final EditText etLat = formField(box, "纬度（固定坐标用）", iniGet(lines, "APRS", "Lat"), "点「取 GPS」或手填", false);
        final EditText etLon = formField(box, "经度（固定坐标用）", iniGet(lines, "APRS", "Lon"), "点「取 GPS」或手填", false);
        final EditText etCm = formField(box, "备注 Comment", iniGet(lines, "APRS", "Comment"), "MMDVM DMR", false);
        String iv0 = iniGet(lines, "APRS", "Interval");
        final EditText etIv = formField(box, "上传间隔（分钟）", iv0.length() == 0 ? "10" : iv0, "10", false);

        TextView lbSrc = new TextView(this);
        lbSrc.setText("位置来源");
        lbSrc.setTextSize(12);
        lbSrc.setTextColor(Color.parseColor("#78909C"));
        lbSrc.setPadding(0, dp(8), 0, dp(2));
        box.addView(lbSrc);

        final Spinner spSrc = new Spinner(this);
        List<String> srcNames = new ArrayList<String>();
        srcNames.add("固定坐标（手填经纬度）");
        srcNames.add("系统定位（GPS）");
        DarkAdapter srcAd = new DarkAdapter(this, srcNames, Color.parseColor("#CFD8DC"));
        srcAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSrc.setAdapter(srcAd);
        spSrc.setBackgroundColor(Color.parseColor("#0B0F14"));
        spSrc.setSelection("gps".equalsIgnoreCase(iniGet(lines, "APRS", "Source")) ? 1 : 0);
        box.addView(spSrc);

        final CheckBox cbQso = new CheckBox(this);
        cbQso.setText("通联时也上传摘要（>RX 呼号 TG RF/NET）");
        cbQso.setTextSize(12);
        cbQso.setTextColor(Color.parseColor("#CFD8DC"));
        cbQso.setChecked(!"0".equals(iniGet(lines, "APRS", "Qso")));
        box.addView(cbQso);

        LinearLayout rowBtn = new LinearLayout(this);
        rowBtn.setOrientation(LinearLayout.HORIZONTAL);
        rowBtn.setPadding(0, dp(8), 0, 0);

        Button btnGps = makeButton("取 GPS");
        btnGps.setTextSize(12);
        btnGps.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnGps.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!hasLocationPerm()) { askLocationPerm(); return; }
                if (gpsFix()) {
                    etLat.setText(String.format(java.util.Locale.US, "%.4f", gpsLat));
                    etLon.setText(String.format(java.util.Locale.US, "%.4f", gpsLon));
                    setStatus("已取到定位", "#66BB6A");
                } else {
                    setStatus("暂时取不到定位（户外等一会儿再试）", "#FFB74D");
                }
            }
        });
        rowBtn.addView(btnGps);

        Button btnStartA = makeButton("开始上传");
        btnStartA.setTextSize(12);
        btnStartA.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowBtn.addView(btnStartA);

        Button btnStopA = makeButton("停止");
        btnStopA.setTextSize(12);
        btnStopA.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnStopA.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (aprs != null) aprs.stop();
                setStatus("APRS 已停止", "#FFB74D");
            }
        });
        rowBtn.addView(btnStopA);
        box.addView(rowBtn);

        TextView lbLog = new TextView(this);
        lbLog.setText("APRS 日志");
        lbLog.setTextSize(11);
        lbLog.setTextColor(Color.parseColor("#78909C"));
        lbLog.setPadding(0, dp(10), 0, dp(2));
        box.addView(lbLog);

        aprsLogView = new TextView(this);
        aprsLogView.setTextSize(10);
        aprsLogView.setTextColor(Color.parseColor("#9CCC65"));
        aprsLogView.setTypeface(android.graphics.Typeface.MONOSPACE);
        aprsLogView.setBackgroundColor(Color.parseColor("#0B0F14"));
        aprsLogView.setPadding(dp(6), dp(6), dp(6), dp(6));
        aprsLogView.setText(aprsLogBuf.toString());
        ScrollView logSv = new ScrollView(this);
        LinearLayout.LayoutParams lpLog = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(140));
        logSv.setLayoutParams(lpLog);
        logSv.addView(aprsLogView);
        box.addView(logSv);

        final ScrollView sv = new ScrollView(this);
        sv.addView(box);

        btnStartA.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                cbEnable.setChecked(true);            // 点了开始就是在用 APRS，勾选状态跟实际保持一致
                boolean saved = saveAprsForm(etHost, etPort, etCall, etPass, etLat, etLon, etCm, etIv, spSrc, cbQso, cbEnable);
                if (saved) startAprsNow();
                // 内容比屏幕高，日志区在下面，滚到底让人看得见结果
                sv.post(new Runnable() {
                    public void run() { sv.fullScroll(View.FOCUS_DOWN); }
                });
            }
        });

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("APRS-IS 上传")
                .setView(sv)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        boolean ok = saveAprsForm(etHost, etPort, etCall, etPass, etLat, etLon,
                                etCm, etIv, spSrc, cbQso, cbEnable);
                        if (ok) {
                            setStatus("APRS 设置已保存", "#66BB6A");
                            appendLog("APRS 设置已保存：" + etCall.getText().toString().trim()
                                    + " → " + etHost.getText().toString().trim()
                                    + ":" + etPort.getText().toString().trim());
                        }
                    }
                })
                .setNegativeButton("关闭", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        aprsLogView = null;
                        d.dismiss();
                    }
                })
                .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) { aprsLogView = null; }
        });
        dlg.show();
    }

    private boolean saveAprsForm(EditText etHost, EditText etPort, EditText etCall, EditText etPass,
                                EditText etLat, EditText etLon, EditText etCm, EditText etIv,
                                Spinner spSrc, CheckBox cbQso, CheckBox cbEnable) {
        String cs = etCall.getText().toString().trim().toUpperCase();
        if (cs.length() < 3) {
            setStatus("APRS 呼号填一下（例如 BG7ABC-10）", "#FFB74D");
            aprsAppend("✕ 呼号没填，例如 BG7ABC-10");
            return false;
        }
        String ps = etPass.getText().toString().trim();
        if (ps.length() == 0) ps = String.valueOf(AprsUploader.passcodeOf(cs));

        String cm = etCm.getText().toString().trim();
        if (cm.length() == 0) cm = "MMDVM DMR";
        double la = toDoubleOr(etLat.getText().toString(), 999);
        double lo = toDoubleOr(etLon.getText().toString(), 999);
        if (Math.abs(la) > 90 || Math.abs(lo) > 180) {
            setStatus("纬度/经度填一下（或点「取 GPS」）", "#FFB74D");
            aprsAppend("✕ 纬度/经度还是空的：点「取 GPS」或手填");
            return false;
        }

        java.util.List<String> out = readIniLines();
        iniSet(out, "APRS", "Enable", cbEnable.isChecked() ? "1" : "0");
        iniSet(out, "APRS", "Host", etHost.getText().toString().trim());
        iniSet(out, "APRS", "Port", etPort.getText().toString().trim());
        iniSet(out, "APRS", "Call", cs);
        iniSet(out, "APRS", "Pass", ps);
        iniSet(out, "APRS", "Lat", etLat.getText().toString().trim());
        iniSet(out, "APRS", "Lon", etLon.getText().toString().trim());
        iniSet(out, "APRS", "Comment", cm);
        iniSet(out, "APRS", "Interval", etIv.getText().toString().trim());
        iniSet(out, "APRS", "Source", spSrc.getSelectedItemPosition() == 1 ? "gps" : "fix");
        iniSet(out, "APRS", "Qso", cbQso.isChecked() ? "1" : "0");
        boolean ok = writeIni(out);
        if (ok) applyAprsFromIni();
        return ok;
    }

    // ---------- 关于 / 在线更新 ----------

    private static final String UPDATE_REPO = "jjay436/mmdvm-bluetooth-console";
    private static final String UPDATE_API = "https://api.github.com/repos/" + UPDATE_REPO + "/releases/latest";
    private static final String RELEASES_PAGE = "https://github.com/" + UPDATE_REPO + "/releases";
    // 爱发电主页：开通后把地址填进来（形如 https://afdian.com/a/xxxxxx）；留空则只显示赞赏码
    private static final String AFDIAN_URL = "";
    // 赞助商名单走远程文件，换人 / 加减都不用重新发版；拉不到就用打包里的 assets/sponsors.json
    private static final String SPONSORS_URL =
            "https://raw.githubusercontent.com/" + UPDATE_REPO + "/main/docs/sponsors.json";

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private void openAbout() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#0E1116"));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(12), dp(12), dp(6));
        box.setBackgroundColor(Color.parseColor("#0E1116"));
        sv.addView(box);

        // ---- 1. 版本 ----
        LinearLayout c1 = aboutCard(box, null);
        TextView tName = aboutTextView(c1, "MMDVM 手机主机", 16f, 0xFFECEFF1, dp(3));
        tName.setTypeface(Typeface.DEFAULT_BOLD);
        aboutTextView(c1, "v" + appVersion(), 13f, 0xFF4FC3F7, dp(6));
        aboutTextView(c1, "手机本地跑 MMDVMHost（20200630），蓝牙 SPP 或 USB OTG 接 MMDVM 热点板，WiFi 直连 Brandmeister，不需要电脑。", 11.5f, 0xFF8B98A8, 0);

        // ---- 2. 支持本项目 ----
        LinearLayout c2 = aboutCard(box, "支持本项目");
        aboutTextView(c2,
                "这个 App 是免费的：没有广告、没有统计 SDK、不追踪你。写它花了不少周末，觉得好用可以请我喝杯咖啡——"
                        + "功能一点不减，纯粹是鼓励。", 12f, 0xFFCFD8DC, dp(10));
        if (AFDIAN_URL.length() > 0) {
            aboutButton(c2, "爱发电  ·  月度赞助 / 单次", 0xFF0B0F14, 0xFFF5A524, 0, new View.OnClickListener() {
                public void onClick(View v) { openUrl(AFDIAN_URL); }
            });
            aboutButton(c2, "微信赞赏码  ·  扫一扫", 0xFFCFD8DC, 0x00161B22, 0xFF39424E, new View.OnClickListener() {
                public void onClick(View v) { showDonateQr(); }
            });
        } else {
            aboutButton(c2, "微信赞赏码  ·  扫码打赏", 0xFF0B0F14, 0xFFF5A524, 0, new View.OnClickListener() {
                public void onClick(View v) { showDonateQr(); }
            });
        }

        // ---- 3. 赞助商 ----
        LinearLayout c3 = aboutCard(box, "赞助商");
        final LinearLayout spRowBox = new LinearLayout(this);
        spRowBox.setOrientation(LinearLayout.VERTICAL);
        c3.addView(spRowBox);
        final TextView spHint = aboutTextView(c3,
                "还没有赞助商。这一格留给第一家——无线电相关的店铺、天线品牌、写频服务都行，"
                        + "位置很小，不影响任何功能，也不改任何推荐。", 11.5f, 0xFF8B98A8, 0);
        loadSponsors(spRowBox, spHint);

        // ---- 4. 版本与仓库 ----
        LinearLayout c4 = aboutCard(box, "版本与仓库");
        aboutTextView(c4, "当前版本 v" + appVersion() + "   ·   最新发布见 GitHub", 11.5f, 0xFF8B98A8, dp(10));
        aboutButton(c4, "检查更新", 0xFF0B0F14, 0xFF4FC3F7, 0, new View.OnClickListener() {
            public void onClick(View v) { checkUpdate(false); }
        });
        aboutButton(c4, "打开发布页", 0xFFCFD8DC, 0x00161B22, 0xFF39424E, new View.OnClickListener() {
            public void onClick(View v) { openUrl(RELEASES_PAGE); }
        });
        aboutButton(c4, "复制仓库地址", 0xFFCFD8DC, 0x00161B22, 0xFF39424E, new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("repo",
                            "https://github.com/" + UPDATE_REPO));
                    setStatus("仓库地址已复制", "#66BB6A");
                } catch (Throwable t) {
                    setStatus("复制失败：" + t.getMessage(), "#FFB74D");
                }
            }
        });

        final AlertDialog dlgAbout = new AlertDialog.Builder(this).setView(sv).create();
        aboutButton(box, "关闭", 0xFFCFD8DC, 0x00161B22, 0xFF39424E, new View.OnClickListener() {
            public void onClick(View v) { dlgAbout.dismiss(); }
        });
        dlgAbout.show();
    }

    private GradientDrawable aboutBg(int fill, int radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(1, stroke);
        return d;
    }

    private LinearLayout aboutCard(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(aboutBg(0xFF161B22, 14, 0xFF28303B));
        c.setPadding(dp(14), dp(13), dp(14), dp(13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        if (title != null) {
            TextView t = new TextView(this);
            t.setText(title);
            t.setTextSize(12f);
            t.setTextColor(0xFF8B98A8);
            t.setPadding(0, 0, 0, dp(8));
            c.addView(t);
        }
        parent.addView(c);
        return c;
    }

    private TextView aboutTextView(LinearLayout parent, String text, float sp, int color, int padBottom) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(dp(2), 1f);
        if (padBottom > 0) t.setPadding(0, 0, 0, padBottom);
        parent.addView(t);
        return t;
    }

    private Button aboutButton(LinearLayout parent, String text, int textColor, int fill, int stroke,
                               View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12.5f);
        b.setTextColor(textColor);
        b.setBackground(aboutBg(fill, 12, stroke));
        b.setMinHeight(dp(44));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        b.setLayoutParams(lp);
        parent.addView(b);
        return b;
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Throwable t) {
            setStatus("没有可用的浏览器", "#FFB74D");
        }
    }

    private void showDonateQr() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setBackgroundColor(Color.parseColor("#141A22"));
        box.setPadding(dp(16), dp(14), dp(16), dp(4));
        boolean ok = false;
        try {
            InputStream in = getAssets().open("qr_donate.png");
            android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeStream(in);
            in.close();
            if (bm != null) {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageBitmap(bm);
                iv.setAdjustViewBounds(true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(232), dp(232));
                lp.bottomMargin = dp(10);
                iv.setLayoutParams(lp);
                box.addView(iv);
                ok = true;
            }
        } catch (Throwable t) {
            ok = false;
        }
        if (!ok) aboutTextView(box, "赞赏码图没打进安装包，请联系作者", 11.5f, 0xFFFFB74D, dp(6));
        TextView tip = aboutTextView(box, "微信扫一扫，或长按图片识别；金额随意，五块十块都算。", 11.5f, 0xFFCFD8DC, 0);
        tip.setGravity(Gravity.CENTER);
        final AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
        aboutButton(box, "关闭", 0xFFCFD8DC, 0x00161B22, 0xFF39424E, new View.OnClickListener() {
            public void onClick(View v) { dlg.dismiss(); }
        });
        dlg.show();
    }

    // 赞助商：先拉远程 json，失败用包内默认（空），都不影响主界面
    private void loadSponsors(final LinearLayout rowBox, final TextView hint) {
        new Thread(new Runnable() {
            public void run() {
                org.json.JSONArray arr = null;
                try {
                    arr = new org.json.JSONObject(httpText(SPONSORS_URL)).optJSONArray("sponsors");
                } catch (Throwable ignored) { }
                if (arr == null || arr.length() == 0) {
                    arr = bundledSponsors();
                }
                final org.json.JSONArray fa = arr;
                runOnUiThread(new Runnable() {
                    public void run() { renderSponsors(rowBox, hint, fa); }
                });
            }
        }).start();
    }

    private org.json.JSONArray bundledSponsors() {
        try {
            InputStream in = getAssets().open("sponsors.json");
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return new org.json.JSONObject(sb.toString()).optJSONArray("sponsors");
        } catch (Throwable t) {
            return null;
        }
    }

    private void renderSponsors(LinearLayout rowBox, TextView hint, org.json.JSONArray arr) {
        if (arr == null || arr.length() == 0) return;
        final java.util.List<String> urls = new ArrayList<String>();
        for (int i = 0; i < arr.length() && urls.size() < 3; i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            final String name = o.optString("name", "").trim();
            if (name.length() == 0) continue;
            final String url = o.optString("url", "").trim();
            String desc = o.optString("desc", "").trim();
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(2), 0, dp(8));
            TextView tn = aboutTextView(row, name, 12.5f, 0xFFECEFF1, desc.length() > 0 ? dp(2) : 0);
            tn.setTypeface(Typeface.DEFAULT_BOLD);
            if (desc.length() > 0) aboutTextView(row, desc, 11f, 0xFF8B98A8, 0);
            final int idx = urls.size();
            if (url.length() > 0) {
                urls.add(url);
                row.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        if (idx < urls.size()) openUrl(urls.get(idx));
                    }
                });
            }
            rowBox.addView(row);
        }
        if (rowBox.getChildCount() > 0) hint.setVisibility(View.GONE);
    }

    private String httpText(String url) throws Exception {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "MMDVMPhoneHost");
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            InputStream in = c.getInputStream();
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            in.close();
            return sb.toString();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void checkUpdate(final boolean silent) {
        setStatus("正在检查更新…", "#4FC3F7");
        new Thread(new Runnable() {
            public void run() {
                try {
                    String tagS = null, bodyS = "", urlS = null, nameS = null;
                    try {
                        org.json.JSONObject rel = httpJson(UPDATE_API);
                        tagS = rel.optString("tag_name", "");
                        if (tagS.length() == 0) throw new Exception("发布页没有版本号");
                        bodyS = rel.optString("body", "");
                        org.json.JSONArray arr = rel.optJSONArray("assets");
                        for (int i = 0; arr != null && i < arr.length(); i++) {
                            org.json.JSONObject a = arr.getJSONObject(i);
                            String n = a.optString("name", "");
                            if (n.toLowerCase().endsWith(".apk")) {
                                urlS = a.optString("browser_download_url", "");
                                nameS = n;
                                break;
                            }
                        }
                    } catch (Throwable apiErr) {
                        appendLog("更新接口不可用（" + apiErr.getMessage() + "），改用发布页跳转");
                        tagS = latestTagByRedirect();
                        String v = tagS;
                        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
                        nameS = "MMDVMPhoneHost-v" + v + ".apk";
                        urlS = "https://github.com/" + UPDATE_REPO + "/releases/download/" + tagS + "/" + nameS;
                        bodyS = "（更新接口暂时限流，已从发布页读取版本号，更新说明见发布页）";
                    }
                    final String tag = tagS;
                    String latest = tag;
                    if (latest.startsWith("v") || latest.startsWith("V")) latest = latest.substring(1);

                    if (!isNewer(latest, appVersion())) {
                        runOnUiThread(new Runnable() {
                            public void run() {
                                setStatus("已是最新版本 v" + appVersion(), "#66BB6A");
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("检查更新")
                                        .setMessage("当前版本 v" + appVersion() + "，更新服务器上也是这个版本，不用更新。")
                                        .setPositiveButton("好", null)
                                        .show();
                            }
                        });
                        return;
                    }

                    String body = bodyS;
                    String url = urlS, name = nameS;
                    if (url == null || url.length() == 0) throw new Exception("这个版本没带 APK");

                    final String fTag = tag, fBody = body, fUrl = url, fName = name;
                    runOnUiThread(new Runnable() {
                        public void run() { showUpdateDialog(fTag, fBody, fUrl, fName); }
                    });
                } catch (final Throwable e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            setStatus("检查更新失败：" + e.getMessage(), "#EF5350");
                            if (!silent) {
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("检查更新失败")
                                        .setMessage("连不上更新服务器：\n" + e.getMessage() +
                                                "\n\n可以点「打开发布页」手动下载。")
                                        .setPositiveButton("好", null)
                                        .show();
                            }
                        }
                    });
                }
            }
        }).start();
    }

    private void showUpdateDialog(String tag, String body, final String url, final String name) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前版本：v").append(appVersion()).append("\n");
        sb.append("最新版本：").append(tag).append("\n\n");
        if (body != null && body.length() > 0) {
            String b = body.replace("\r", "");
            if (b.length() > 900) b = b.substring(0, 900) + "…";
            sb.append(b);
        }
        sb.append("\n\n点「下载更新」后自动下载到系统「下载」目录并弹出安装；如果提示禁止安装，选允许即可。安装包 ").append(name);

        new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + tag)
                .setMessage(sb.toString())
                .setPositiveButton("下载更新", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { downloadApk(url, name); }
                })
                .setNegativeButton("以后再说", null)
                .show();
    }

    private void downloadApk(String url, String name) {
        try {
            final android.app.DownloadManager dm =
                    (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request r =
                    new android.app.DownloadManager.Request(android.net.Uri.parse(url));
            r.setTitle("MMDVM 手机主机 " + name);
            r.setDescription("正在下载更新，完成后自动弹出安装");
            r.setMimeType("application/vnd.android.package-archive");
            r.setNotificationVisibility(
                    android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name);
            final long id = dm.enqueue(r);
            setStatus("正在下载更新 " + name + " …", "#4FC3F7");
            appendLog("开始下载更新：" + name);

            new Thread(new Runnable() {
                public void run() {
                    android.app.DownloadManager.Query q = new android.app.DownloadManager.Query().setFilterById(id);
                    for (int i = 0; i < 600; i++) {
                        try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
                        android.database.Cursor c = dm.query(q);
                        if (c == null) continue;
                        try {
                            if (!c.moveToFirst()) continue;
                            int st = c.getInt(c.getColumnIndex(android.app.DownloadManager.COLUMN_STATUS));
                            if (st == android.app.DownloadManager.STATUS_SUCCESSFUL) {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        setStatus("更新已下载，正在打开安装…", "#66BB6A");
                                        appendLog("更新下载完成，调用系统安装器");
                                        installApk(dm, id);
                                    }
                                });
                                return;
                            }
                            if (st == android.app.DownloadManager.STATUS_FAILED) {
                                final int reason = c.getInt(c.getColumnIndex(android.app.DownloadManager.COLUMN_REASON));
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        setStatus("更新下载失败（" + reason + "）", "#EF5350");
                                        appendLog("更新下载失败，reason=" + reason);
                                    }
                                });
                                return;
                            }
                        } finally { c.close(); }
                    }
                }
            }).start();
        } catch (Throwable t) {
            setStatus("下载更新失败：" + t.getMessage(), "#EF5350");
            appendLog("下载更新失败：" + t);
        }
    }

    private void installApk(android.app.DownloadManager dm, long id) {
        android.net.Uri uri = null;
        try { uri = dm.getUriForDownloadedFile(id); } catch (Throwable ignored) { }
        if (uri == null) {
            setStatus("已下载到「下载」目录，请手动点安装", "#FFB74D");
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Throwable t) {
            setStatus("已下载到「下载」目录，请手动点安装", "#FFB74D");
            appendLog("调起安装器失败：" + t);
        }
    }

    private String latestTagByRedirect() throws Exception {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(RELEASES_PAGE + "/latest").openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "MMDVMPhoneHost");
            c.getResponseCode();
            String u = c.getURL().toString();
            int i = u.indexOf("/tag/");
            if (i < 0) throw new Exception("发布页跳转里没有版本号");
            return u.substring(i + 5).replace("/", "").trim();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private org.json.JSONObject httpJson(String url) throws Exception {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "MMDVMPhoneHost");
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            if (code >= 400) throw new Exception("HTTP " + code);
            return new org.json.JSONObject(sb.toString());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static boolean isNewer(String latest, String cur) {
        String[] a = latest.split("[^0-9]");
        String[] b = cur.split("[^0-9]");
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = 0, y = 0;
            try { if (i < a.length && a[i].length() > 0) x = Integer.parseInt(a[i]); } catch (Throwable ignored) { }
            try { if (i < b.length && b[i].length() > 0) y = Integer.parseInt(b[i]); } catch (Throwable ignored) { }
            if (x != y) return x > y;
        }
        return false;
    }

    private void openBasicConfig() {
        ensureIni();
        final java.util.List<String> lines = readIniLines();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));

        final android.content.SharedPreferences cfg = getSharedPreferences("cfg", MODE_PRIVATE);
        String idBase = cfg.getString("dmr_base", "");
        if (idBase.length() == 0) idBase = iniGet(lines, "General", "Id");
        final EditText etCs = formField(box, "呼号 Callsign", iniGet(lines, "General", "Callsign"), "例如 BG7ABC", false);
        final EditText etId = formField(box, "DMR ID（不带后缀）", idBase, "7 位数字，例如 4600123", false);

        TextView idTip = new TextView(this);
        idTip.setText("照抄 Brandmeister 自助页里的 DMR ID，位数必须完全一致：多一位或少一位都会登录失败（日志里表现为 Login to the master has failed）。后缀不用填在这里，下面单独选。");
        idTip.setTextSize(11);
        idTip.setTextColor(Color.parseColor("#78909C"));
        idTip.setPadding(0, 0, 0, dp(8));
        box.addView(idTip);

        // BM 账户后缀：同一呼号多台中转台同时在线时靠它区分（BM 允许在 ID 后加两位）
        TextView lbSuf = new TextView(this);
        lbSuf.setText("BM 账户后缀");
        lbSuf.setTextSize(12);
        lbSuf.setTextColor(Color.parseColor("#78909C"));
        lbSuf.setPadding(0, dp(6), 0, dp(2));
        box.addView(lbSuf);

        final java.util.List<String> sufNames = new ArrayList<String>();
        sufNames.add("00 · 不用后缀（只此一台）");
        for (int i = 1; i <= 9; i++) sufNames.add(String.format("%02d", i));
        String curSuf = cfg.getString("bm_suffix", "00");
        int sufSel = 0;
        try { sufSel = Integer.parseInt(curSuf); } catch (Throwable ignored) { sufSel = 0; }
        if (sufSel < 0 || sufSel > 99) sufSel = 0;

        final Spinner spSuf = new Spinner(this);
        ArrayAdapter<String> sufAd = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, sufNames) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(Color.parseColor("#CFD8DC"));
                tv.setTextSize(13);
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setTextColor(Color.parseColor("#CFD8DC"));
                tv.setTextSize(13);
                tv.setBackgroundColor(Color.parseColor("#141A22"));
                tv.setPadding(dp(10), dp(10), dp(10), dp(10));
                return tv;
            }
        };
        sufAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSuf.setAdapter(sufAd);
        spSuf.setBackgroundColor(Color.parseColor("#0B0F14"));
        spSuf.setSelection(sufSel);
        box.addView(spSuf);

        final TextView sufTip = new TextView(this);
        sufTip.setTextSize(11);
        sufTip.setTextColor(Color.parseColor("#78909C"));
        sufTip.setPadding(0, dp(2), 0, dp(8));
        box.addView(sufTip);

        final Runnable updSuf = new Runnable() {
            public void run() {
                int p = spSuf.getSelectedItemPosition();
                if (p <= 0) {
                    sufTip.setText("写入 ini：Id = DMR ID（不加后缀）");
                } else {
                    sufTip.setText("写入 ini：Id = DMR ID + " + String.format("%02d", p)
                            + "。第二台中转台选 01、第三台选 02……；每台后缀不同，BM 才允许同一呼号同时在线。10 以上的后缀点「高级」直接改 ini 的 Id。");
                }
            }
        };
        updSuf.run();
        spSuf.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long i) { updSuf.run(); }
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        final EditText etPw = formField(box, "主服务器密码", iniGet(lines, "DMR Network", "Password"), "Brandmeister 自助页里设的那个", true);

        // 主服务器：下拉选（列表来自 servers.csv / 内置 28 台）
        final java.util.List<BmServers.Entry> srv = BmServers.load(this);
        final java.util.List<String> srvNames = new ArrayList<String>();
        String curAddr = iniGet(lines, "DMR Network", "Address");
        String curPort = iniGet(lines, "DMR Network", "Port");
        int sel = -1;
        for (int i = 0; i < srv.size(); i++) {
            BmServers.Entry e = srv.get(i);
            srvNames.add(e.id + " · " + e.region + " · " + e.host);
            if (sel < 0 && e.host.equalsIgnoreCase(curAddr)) sel = i;
        }
        if (sel < 0) {
            int p = 62031;
            try { p = Integer.parseInt(curPort.trim()); } catch (Throwable ignored) { }
            srv.add(0, new BmServers.Entry("当前", "配置里", curAddr.length() == 0 ? "4602.master.brandmeister.network" : curAddr, p));
            srvNames.add(0, "当前 · " + (curAddr.length() == 0 ? "（未设置）" : curAddr));
            sel = 0;
        }

        TextView lbSrv = new TextView(this);
        lbSrv.setText("主服务器（下拉选）");
        lbSrv.setTextSize(12);
        lbSrv.setTextColor(Color.parseColor("#78909C"));
        lbSrv.setPadding(0, dp(8), 0, dp(2));
        box.addView(lbSrv);

        final Spinner spSrv = new Spinner(this);
        ArrayAdapter<String> srvAd = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, srvNames) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(Color.parseColor("#CFD8DC"));
                tv.setTextSize(13);
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setTextColor(Color.parseColor("#CFD8DC"));
                tv.setTextSize(13);
                tv.setBackgroundColor(Color.parseColor("#141A22"));
                tv.setPadding(dp(10), dp(10), dp(10), dp(10));
                return tv;
            }
        };
        srvAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSrv.setAdapter(srvAd);
        spSrv.setBackgroundColor(Color.parseColor("#0B0F14"));
        spSrv.setSelection(sel);
        box.addView(spSrv);

        final EditText etNetPort = formField(box, "服务器端口", curPort.length() == 0 ? "62031" : curPort, "62031", false);

        spSrv.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long i) {
                if (position >= 0 && position < srv.size()) {
                    etNetPort.setText(String.valueOf(srv.get(position).port));
                }
            }

            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        final EditText etTx = formField(box, "发射频率 MHz", hzToMhz(iniGet(lines, "Info", "TXFrequency")), "434.300000", false);
        final EditText etRx = formField(box, "接收频率 MHz", hzToMhz(iniGet(lines, "Info", "RXFrequency")), "434.350000", false);

        TextView tip = new TextView(this);
        tip.setText("保存后点「启动主机」生效。想改别的参数，点下方「高级」直接编辑 ini。");
        tip.setTextSize(11);
        tip.setTextColor(Color.parseColor("#78909C"));
        tip.setPadding(0, dp(10), 0, 0);
        box.addView(tip);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("基本设置")
                .setView(sv)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String cs = etCs.getText().toString().trim().toUpperCase();
                        String id = etId.getText().toString().trim();
                        String pw = etPw.getText().toString().trim();
                        if (cs.length() < 3) { setStatus("呼号填一下（例如 BG7ABC）", "#FFB74D"); return; }
                        if (id.length() < 5 || id.length() > 10 || !isDigits(id)) {
                            setStatus("DMR ID 只能填数字，5–10 位，照抄 Brandmeister 自助页", "#FFB74D");
                            return;
                        }
                        if (pw.length() == 0) { setStatus("主服务器密码填一下，没有就先去 Brandmeister 自助页设置", "#FFB74D"); return; }
                        if (id.length() > 7) {
                            setStatus("DMR ID 本体只填 7 位（后缀在下面选），现在是 " + id.length() + " 位", "#FFB74D");
                            return;
                        }
                        int sufPos = spSuf.getSelectedItemPosition();
                        String suf = sufPos <= 0 ? "" : String.format("%02d", sufPos);
                        String fullId = id + suf;

                        String srvHost = "";
                        int srvIdx = spSrv.getSelectedItemPosition();
                        if (srvIdx >= 0 && srvIdx < srv.size()) srvHost = srv.get(srvIdx).host;
                        if (srvHost.length() == 0) { setStatus("先选一个主服务器", "#FFB74D"); return; }

                        java.util.List<String> out = new ArrayList<String>(lines);
                        iniSet(out, "General", "Callsign", cs);
                        iniSet(out, "General", "Id", fullId);
                        iniSet(out, "DMR Network", "Password", pw);
                        iniSet(out, "DMR Network", "Address", srvHost);
                        iniSet(out, "DMR Network", "Port", etNetPort.getText().toString().trim());
                        iniSet(out, "Info", "TXFrequency", mhzToHz(etTx.getText().toString()));
                        iniSet(out, "Info", "RXFrequency", mhzToHz(etRx.getText().toString()));
                        // 屏幕上的呼号也跟着走
                        iniSet(out, "Nextion", "Callsign", cs);

                        try {
                            StringBuilder sb = new StringBuilder();
                            for (String s : out) sb.append(s).append('\n');
                            FileOutputStream fo = new FileOutputStream(iniFile());
                            fo.write(sb.toString().getBytes("UTF-8"));
                            fo.close();
                            setStatus("已保存：呼号 " + cs + " / ID " + fullId, "#66BB6A");
                            appendLog("基本设置已保存：呼号 " + cs + "，DMR ID " + fullId
                                    + (suf.length() == 0 ? "（无后缀）" : "（后缀 " + suf + "）")
                                    + "，服务器 "
                                    + srvHost + ":" + etNetPort.getText().toString().trim());
                            cfg.edit().putString("dmr_base", id).putString("bm_suffix", suf.length() == 0 ? "00" : suf).apply();
                            appendLog("重启主机后生效（先点「停止」再「启动主机」）");
                        } catch (Exception e) {
                            setStatus("保存失败：" + e.getMessage(), "#EF5350");
                        }
                    }
                })
                .setNeutralButton("高级", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { editConfig(); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void editConfig() {
        ensureIni();
        final EditText et = new EditText(this);
        et.setTextSize(11);
        et.setTypeface(Typeface.MONOSPACE);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTextColor(Color.parseColor("#CFD8DC"));
        et.setBackgroundColor(Color.parseColor("#0B0F14"));
        et.setPadding(dp(10), dp(10), dp(10), dp(10));

        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(iniFile()), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            et.setText(sb.toString());
        } catch (Exception e) {
            et.setText("");
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(et);

        new AlertDialog.Builder(this)
                .setTitle("MMDVM.ini（改完点保存，重启主机生效）")
                .setView(sv)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            FileOutputStream out = new FileOutputStream(iniFile());
                            out.write(et.getText().toString().getBytes("UTF-8"));
                            out.close();
                            appendLog("配置已保存");
                        } catch (Exception e) {
                            appendLog("保存失败：" + e.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 蓝牙重配 ----------

    /** 蓝牙 -1（socket closed）多半是配对记录失效，这里做一键解绑 + 重新配对 */
    private void confirmRepair() {
        int mode = spMode == null ? 0 : spMode.getSelectedItemPosition();
        if (mode != 0) {
            setStatus("重配蓝牙只用于「蓝牙串口」模式", "#FFB74D");
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("重配蓝牙？")
                .setMessage("会先解绑当前蓝牙配对，再重新发起配对（系统弹窗点允许即可）。\n\n只有在反复连不上、日志提示配对失效时才需要。")
                .setNegativeButton("取消", null)
                .setPositiveButton("重配", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { repairBluetooth(); }
                })
                .show();
    }

    private void repairBluetooth() {
        int mode = spMode == null ? 0 : spMode.getSelectedItemPosition();
        if (mode != 0) {
            setStatus("重配蓝牙只用于「蓝牙串口」模式", "#FFB74D");
            return;
        }
        int idx = spDevice == null ? -1 : spDevice.getSelectedItemPosition();
        if (idx < 0 || idx >= deviceKeys.size()) {
            setStatus("先在下面选一个已配对的蓝牙设备", "#FFB74D");
            return;
        }
        final String addr = deviceKeys.get(idx);
        final String name = deviceAdapter == null ? addr : String.valueOf(deviceAdapter.getItem(idx));

        new AlertDialog.Builder(this)
                .setTitle("重配蓝牙")
                .setMessage(name + "  " + addr + "\n\n"
                        + "手机里这条配对记录失效时，连接会被板子直接关掉（日志 read ret: -1），"
                        + "清掉旧配对再配一次就能恢复。\n\n"
                        + "点「自动重配」：App 尝试解绑并重新发起配对，系统会弹配对框，输入板子的 PIN（一般为 1234 或 0000）。\n"
                        + "若系统不允许自动解绑，会跳转到蓝牙设置，点该设备 →「清除」→ 返回这里点「刷新」，再点设备重新配对。")
                .setPositiveButton("自动重配", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doRepair(addr); }
                })
                .setNeutralButton("打开蓝牙设置", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { openBtSettings(); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doRepair(final String addr) {
        setStatus("正在解绑…", "#4FC3F7");
        new Thread(new Runnable() {
            public void run() {
                final String r = HostCore.repairBond(addr);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if ("ok".equals(r)) {
                            setStatus("已解绑并重新发起配对", "#4FC3F7");
                            appendLog("已解绑 " + addr + " 并重新发起配对，请在系统弹窗输入 PIN（1234 / 0000）");
                            appendLog("配对完成后点「刷新」，确认设备回到列表，再点「启动主机」");
                        } else {
                            setStatus("系统不允许自动解绑，请在设置里手动清除", "#FFB74D");
                            appendLog("自动解绑失败：" + r);
                            openBtSettings();
                        }
                    }
                });
            }
        }).start();
    }

    private void openBtSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (Throwable t) {
            setStatus("打不开蓝牙设置：" + t.getMessage(), "#EF5350");
        }
    }

    // ---------- HostCore.Sink ----------

    @Override
    public void onLog(final String line) {
        // 日志是每秒十几行的高频流，逐行 runOnUiThread 会把主线程消息队列灌满，
        // 主线程一忙就会跟桥接线程抢 CPU，间接造成丢帧。这里攒一批，一次投递。
        final boolean hintRepair = line.indexOf("read failed") >= 0;
        final boolean hintModemOk = line.indexOf("MMDVM protocol version") >= 0;
        final boolean hintLogin = line.indexOf("Login to the master has failed") >= 0;
        final boolean hintLoginOk = line.indexOf("Logged into the master successfully") >= 0;
        boolean needPost;
        synchronized (logQueue) {
            logQueue.add(line);
            needPost = !logPostPending;
            if (needPost) logPostPending = true;
        }
        if (!needPost) return;
        runOnUiThread(new Runnable() {
            public void run() {
                java.util.ArrayList<String> batch;
                synchronized (logQueue) {
                    batch = new java.util.ArrayList<String>(logQueue);
                    logQueue.clear();
                    logPostPending = false;
                }
                for (int i = 0; i < batch.size(); i++) appendLog(batch.get(i));
                if (hintModemOk && repairHintShown) {
                    // 板子重新握手成功，蓝牙那条黄条就不再成立
                    repairHintShown = false;
                    setStatus("设备已连接", "#66BB6A");
                }
                if (hintRepair && !repairHintShown) {
                    repairHintShown = true;
                    setStatus("蓝牙被板子直接断开，配对可能失效 → 点「重配蓝牙」", "#FFB74D");
                    appendLog("提示：这是配对记录失效的典型现象，点上面「重配蓝牙」清掉重配一次即可");
                }
                if (hintLoginOk) {
                    // MMDVMHost 登录失败会自己重试，成功后必须把红条撤掉，否则界面一直停在“被拒”
                    loginHintShown = false;
                    setStatus("已登录主服务器", "#66BB6A");
                }
                if (hintLogin) {
                    setStatus("BM 登录被拒：检查 DMR ID 和密码", "#EF5350");
                    if (!loginHintShown) {
                        loginHintShown = true;
                        appendLog("提示：Brandmeister 拒绝了认证。先看「配置」里的 DMR ID 位数对不对"
                                + "（多一位、少一位都会失败），再核对主服务器密码（Brandmeister 自助页里的那个）。");
                    }
                }
            }
        });
    }

    @Override
    public void onStatus(final String text, final boolean isRunning) {
        runOnUiThread(new Runnable() {
            public void run() { setStatus(text, isRunning ? "#66BB6A" : "#FFB74D"); }
        });
    }

    private void appendLog(String line) {
        trackActivity(line);
        trackCall(line);
        if (line.indexOf("voice header") >= 0) ensureIds();
        logTextBuf.insert(0, line + "\n");
        if (logTextBuf.length() > 30000) logTextBuf.setLength(30000);
        if (!logFlushPending && tvLog != null) {
            logFlushPending = true;
            tvLog.postDelayed(logFlushRun, 250);
        }
    }

    private void setStatus(String text, String color) {
        tvStatus.setText(text);
        tvStatus.setTextColor(Color.parseColor(color));
        // 只有「断链重连中」这种可催的情形才给「立即重试」
        if (btnRetry != null) {
            boolean canRetry = text != null && text.startsWith("断链重连中");
            btnRetry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
        }
    }

    /** 今日运行记录明细 */
    private void openRunStats() {
        HostCore.Stats s = HostCore.statsSnapshot();
        long min = s.onlineMs / 60000L;
        String on = min < 60 ? (min + " 分钟") : ((min / 60) + " 小时 " + (min % 60) + " 分");
        StringBuilder sb = new StringBuilder();
        sb.append("日期：").append(s.day).append("\n");
        sb.append("重连次数：").append(s.retries).append(" 次\n");
        sb.append("最长断链：").append(String.format(java.util.Locale.US, "%.1f", s.longestDropMs / 1000.0)).append(" 秒\n");
        sb.append("原生崩溃：").append(s.crashes).append(" 次\n");
        sb.append("今日在线：").append(on).append("\n");
        if (s.lastReason != null && s.lastReason.length() > 0)
            sb.append("最近一次原因：").append(s.lastReason);
        new android.app.AlertDialog.Builder(this)
                .setTitle("今日运行记录")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null)
                .setNeutralButton("清空", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { HostCore.resetStats(MainActivity.this); }
                })
                .show();
    }

    // ---------- 生命周期 ----------

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter("com.bd7msl.mmdvmphone.USB_PERMISSION");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, f);
        }
        // 从首次向导 / 系统设置页返回：重画向导让状态变成最新的，否则刷新保活那一行
        if (showingGuide) setContentView(buildGuide(guideFromMain));
        else refreshKeepAliveRow();
    }

    @Override
    protected void onPause() {
        try { unregisterReceiver(usbReceiver); } catch (Throwable ignored) { }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        actHandler.removeCallbacks(actTick);
        if (aprs != null) aprs.stop();
        HostCore.removeSink(this);
        super.onDestroy();
    }
}