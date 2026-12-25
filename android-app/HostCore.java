package com.bd7msl.mmdvmphone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 主机核心：把 MMDVMHost 二进制跑起来，并让它的虚拟串口通向蓝牙/USB 上的 MMDVM 板子。
 *
 * 数据通路：  MMDVMHost ⇄ /dev/pts/N (pty) ⇄ 本类桥接线程 ⇄ 蓝牙 SPP 或 USB CDC
 */
public final class HostCore {

    public static final String MODE_BT  = "bt";
    public static final String MODE_USB = "usb";
    public static final String MODE_NONE = "none";

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int HIST_MAX = 40000;

    public interface Sink {
        void onLog(String line);
        void onStatus(String text, boolean isRunning);
    }

    private static final List<Sink> sinks = new ArrayList<Sink>();
    private static final StringBuilder hist = new StringBuilder();

    public static volatile boolean running = false;
    private static volatile boolean starting = false;
    private static volatile boolean stopping = false;

    private static Process proc;
    private static int ptyFd = -1;
    private static InputStream linkIn;
    private static OutputStream linkOut;
    private static BluetoothSocket btSock;
    private static UsbCdc usb;
    private static Thread tLog, tUp, tDown;
    private static File workDir;
    /** 桥接期间持一把 PARTIAL_WAKE_LOCK：CPU 睡下去 pty 读线程就停摆，板子那头会先掉线 */
    private static android.os.PowerManager.WakeLock wakeLock;

    // ---------- 断链 / 崩溃自动重连 ----------
    /** 用户点过「启动主机」就一直为 true，直到点「停止」（或服务被销毁） */
    private static volatile boolean autoRetry = false;
    /** 同一时刻只允许挂一个重连任务，防止桥接线程和日志线程各排一次 */
    private static volatile boolean retryScheduled = false;
    private static volatile int retryCount = 0;
    private static volatile long sessionStartMs = 0;
    /** 重连要复用同一组启动参数 */
    private static volatile Context lastCtx;
    private static volatile String lastMode, lastBt, lastUsb;
    private static final int RETRY_DELAY_MAX_S = 60;

    // ---------- 运行统计（「今日运行记录」用，落 SharedPreferences 跨进程/重启保留） ----------
    public static final class Stats {
        public int retries;
        public int crashes;
        public long longestDropMs;
        public long onlineMs;
        /** 被系统冻结（后台挂起）的次数与累计时长 */
        public int freezes;
        public long frozenMs;
        public String lastReason = "";
        public String day = "";
    }

    private static final Stats st = new Stats();
    private static volatile boolean statsLoaded = false;
    private static long onlineStartMs = 0;
    private static long dropStartMs = 0;
    /** 用户点「立即重试」：让正在退避的那一轮别等了 */
    private static volatile boolean skipWait = false;

    private HostCore() { }

    // ---------- 日志与状态 ----------

    public static void addSink(Sink s) {
        synchronized (sinks) {
            if (!sinks.contains(s)) sinks.add(s);
        }
    }

    public static void removeSink(Sink s) {
        synchronized (sinks) {
            sinks.remove(s);
        }
    }

    public static String history() {
        synchronized (hist) {
            return hist.toString();
        }
    }

    public static void log(String line) {
        Log.i("MMDVM", line);
        synchronized (hist) {
            hist.append(line).append('\n');
            if (hist.length() > HIST_MAX) hist.delete(0, hist.length() - HIST_MAX);
        }
        List<Sink> copy;
        synchronized (sinks) {
            copy = new ArrayList<Sink>(sinks);
        }
        for (Sink s : copy) {
            try { s.onLog(line); } catch (Throwable ignored) { }
        }
    }

    private static void status(String text, boolean isRunning) {
        running = isRunning;
        List<Sink> copy;
        synchronized (sinks) {
            copy = new ArrayList<Sink>(sinks);
        }
        for (Sink s : copy) {
            try { s.onStatus(text, isRunning); } catch (Throwable ignored) { }
        }
    }

    // ---------- 启动 / 停止 ----------

    public static boolean isRunning() { return running || starting; }

    /**
     * 连接期间持一把 PARTIAL_WAKE_LOCK（只保 CPU，不亮屏）。
     * 不持的话：屏幕一灭 CPU 进 suspend，pty 读线程停摆，板子那头等到超时就断链，
     * 解冻后才知道断了——这就是「最长断链 700 多秒」那类记录的直接来源。
     */
    private static void acquireWake(Context ctx) {
        try {
            if (wakeLock != null && wakeLock.isHeld()) return;
            android.os.PowerManager pm =
                    (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mmdvm:host");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
            log("已持 CPU 唤醒锁（后台桥接期间不睡）");
        } catch (Throwable e) {
            log("持唤醒锁失败：" + brief(e));
        }
    }

    private static void releaseWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
                log("已释放 CPU 唤醒锁");
            }
        } catch (Throwable ignored) { }
        wakeLock = null;
    }

    /** 启动参数已记住、正在等下一次重连（界面可以据此显示「重连中」） */
    public static boolean isRetrying() { return autoRetry && retryScheduled; }

    public static int retryCount() { return retryCount; }

    /** 「立即重试」：正在退避等待时跳过剩下的秒数，马上重连一次 */
    public static void retryNow() {
        if (!autoRetry || !retryScheduled) return;
        skipWait = true;
        log("点「立即重试」，跳过剩余等待");
    }

    // ---------- 运行统计（首页「今日运行记录」） ----------

    private static String today() {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /** 启动或进界面时调用；跨天自动清零 */
    public static synchronized void loadStats(Context ctx) {
        if (ctx == null) return;
        android.content.SharedPreferences p = ctx.getSharedPreferences("runstats", Context.MODE_PRIVATE);
        st.retries = p.getInt("retries", 0);
        st.crashes = p.getInt("crashes", 0);
        st.longestDropMs = p.getLong("longest", 0);
        st.onlineMs = p.getLong("online", 0);
        st.freezes = p.getInt("freezes", 0);
        st.frozenMs = p.getLong("frozen", 0);
        st.lastReason = p.getString("reason", "");
        st.day = p.getString("day", "");
        if (!today().equals(st.day)) {
            st.retries = 0; st.crashes = 0; st.longestDropMs = 0; st.onlineMs = 0;
            st.freezes = 0; st.frozenMs = 0;
            st.lastReason = ""; st.day = today();
        }
        statsLoaded = true;
        saveStats(ctx);
    }

    /** 统计清零（不动正在跑的会话，只把累计值归零） */
    public static synchronized void resetStats(Context ctx) {
        st.retries = 0;
        st.crashes = 0;
        st.longestDropMs = 0;
        st.onlineMs = 0;
        st.freezes = 0;
        st.frozenMs = 0;
        st.lastReason = "";
        st.day = today();
        saveStats(ctx);
    }

    /** 界面发现的「主线程被系统挂起」：只记账 + 写日志，不参与重连逻辑 */
    public static synchronized void noteFreeze(long ms) {
        if (ms <= 0) return;
        st.freezes++;
        st.frozenMs += ms;
        saveStats();
    }

    private static long onlineTodayMs() {        long ms = st.onlineMs;
        if (onlineStartMs > 0) ms += System.currentTimeMillis() - onlineStartMs;
        return ms;
    }

    /** 给界面用的快照（含当前这一段还没结算的在线时长） */
    public static Stats statsSnapshot() {
        Stats s = new Stats();
        synchronized (HostCore.class) {
            s.retries = st.retries;
            s.crashes = st.crashes;
            s.longestDropMs = st.longestDropMs;
            s.onlineMs = onlineTodayMs();
            s.freezes = st.freezes;
            s.frozenMs = st.frozenMs;
            s.lastReason = st.lastReason;
            s.day = st.day;
        }
        return s;
    }

    /** 一行摘要：今日 重连 3 次 · 最长断链 41 秒 · 崩溃 0 次 · 在线 6 小时 12 分 */
    public static String statsLine() {
        Stats s = statsSnapshot();
        long min = s.onlineMs / 60000L;
        String on;
        if (min < 60) on = min + " 分钟";
        else on = (min / 60) + " 小时 " + (min % 60) + " 分";
        StringBuilder sb = new StringBuilder("今日 ");
        if (s.retries == 0) sb.append("无断链");
        else sb.append("重连 ").append(s.retries).append(" 次");
        sb.append(" · 最长断链 ").append(Math.round(s.longestDropMs / 1000.0)).append(" 秒");
        sb.append(" · 崩溃 ").append(s.crashes).append(" 次");
        if (s.freezes > 0) {
            sb.append(" · 被冻结 ").append(s.freezes).append(" 次 ")
              .append(Math.round(s.frozenMs / 1000.0)).append(" 秒");
        }
        sb.append(" · 在线 ").append(on);
        return sb.toString();
    }

    private static void saveStats() {
        saveStats(lastCtx);
    }

    private static synchronized void saveStats(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences("runstats", Context.MODE_PRIVATE).edit()
                    .putInt("retries", st.retries)
                    .putInt("crashes", st.crashes)
                    .putLong("longest", st.longestDropMs)
                    .putLong("online", st.onlineMs)
                    .putInt("freezes", st.freezes)
                    .putLong("frozen", st.frozenMs)
                    .putString("reason", st.lastReason)
                    .putString("day", st.day)
                    .apply();
        } catch (Throwable ignored) { }
    }

    /** 把原因压成几个字，状态条只放得下这个 */
    private static String shortWhy(String why) {
        if (why == null) return "原因未知";
        if (why.indexOf("板子无应答") >= 0) return "板子无应答";
        if (why.indexOf("蓝牙未打开") >= 0) return "蓝牙未打开";
        if (why.indexOf("蓝牙") >= 0) return "蓝牙链路断开";
        if (why.indexOf("USB") >= 0) return "USB 链路断开";
        if (why.indexOf("硬件链路") >= 0) return "硬件链路断开";
        if (why.indexOf("exitCode=139") >= 0 || why.indexOf("exitCode=11") >= 0) return "Host 崩溃";
        if (why.indexOf("启动失败") >= 0) return "连不上设备";
        if (why.indexOf("exitCode") >= 0) return "Host 退出";
        return why.length() > 12 ? why.substring(0, 12) : why;
    }

    public static void start(final Context context, final String mode, final String btAddr, final String usbName) {
        if (running || starting) {
            log("已经在运行了");
            return;
        }
        starting = true;
        stopping = false;
        autoRetry = true;
        lastCtx = context.getApplicationContext();
        if (!statsLoaded) loadStats(lastCtx);
        lastMode = mode;
        lastBt = btAddr;
        lastUsb = usbName;
        final Context ctx = context.getApplicationContext();

        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    workDir = ctx.getFilesDir();
                    logEnv(ctx);
                    acquireWake(ctx);
                    status("正在连接硬件…", false);

                    // 1. 先连硬件，连不上就不启动 Host
                    if (MODE_BT.equals(mode)) {
                        log("打开蓝牙 SPP：" + btAddr);
                        btSock = connectSpp(btAddr);
                        linkIn = btSock.getInputStream();
                        linkOut = btSock.getOutputStream();
                    } else if (MODE_USB.equals(mode)) {
                        UsbDevice d = UsbCdc.findByName(ctx, usbName);
                        if (d == null) throw new Exception("找不到 USB 设备 " + usbName);
                        usb = UsbCdc.open(ctx, d, 115200);
                        log("USB 串口已打开（115200 8N1）：" + UsbCdc.describe(d));
                        if (usb.lastError().length() > 0)
                            log("  注意：线路参数设置未全部成功（" + usb.lastError()
                                    + "），如果板子没反应，先检查 OTG 线和板子的 USB 模式");
                    } else {
                        log("未接硬件：Host 会启动，但射频侧不会有数据");
                    }

                    // 2. 建虚拟串口
                    int fd;
                    try {
                        fd = PtyMux.openMaster();
                    } catch (Throwable e) {
                        throw new Exception("原生库 ptymux 加载失败（" + e.getClass().getSimpleName()
                                + " " + e.getMessage() + "），本机 ABI=" + abis()
                                + "，此安装包只带 arm64-v8a", e);
                    }
                    ptyFd = fd;
                    if (ptyFd < 0) throw new Exception("创建虚拟串口失败：" + PtyMux.lastError());
                    // 主设备必须设成非阻塞：readMaster 是阻塞 read()，stop() 时关 fd 也唤不醒
                    // 已经卡在 read 里的桥接线程，join 会白等 1.2 秒、下一轮启动就可能叠出第二条连接
                    PtyMux.setNonBlocking(ptyFd, true);
                    String slave = PtyMux.slaveName();
                    log("虚拟串口 = " + slave);

                    // 3. 生成运行时配置
                    File ini = prepareIni(ctx, slave);
                    log("配置文件 = " + ini.getAbsolutePath());

                    // 4. 启动 MMDVMHost
                    File exe = ensureExecutable(ctx);
                    log("Host 可执行文件 = " + exe.getAbsolutePath());
                    // 上一轮如果 Host 卡在原生循环里没退干净，会占着虚拟串口并空转吃 CPU，
                    // 起新的之前先清一遍
                    killStrayHosts();

                    // 这份源码的 main 只认位置参数（配置文件路径），没有 -c 选项
                    ProcessBuilder pb = new ProcessBuilder(exe.getAbsolutePath(), ini.getAbsolutePath());
                    pb.directory(workDir);
                    pb.redirectErrorStream(true);
                    pb.environment().put("LD_LIBRARY_PATH", exe.getParent());
                    try {
                        proc = pb.start();
                    } catch (java.io.IOException first) {
                        log("直跑失败：" + first.getMessage() + "，改为复制到私有目录再试");
                        File alt = copyOut(ctx);
                        ProcessBuilder pb2 = new ProcessBuilder(alt.getAbsolutePath(), ini.getAbsolutePath());
                        pb2.directory(workDir);
                        pb2.redirectErrorStream(true);
                        proc = pb2.start();
                    }
                    log("MMDVMHost 已启动  pid=" + pidOf(proc));

                    // 5. 起线程
                    // 用户在「正在连接」阶段点了停止：这时 host 已经拉起，必须回滚，
                    // 否则会留下一个没人桥接的 MMDVMHost 进程，界面却显示「运行中」
                    if (stopping) {
                        log("启动过程中被停止，已回滚");
                        cleanup();
                        status("已停止", false);
                        return;
                    }
                    startLogPump();
                    startBridge();

                    status("运行中", true);
                    sessionStartMs = System.currentTimeMillis();
                    // 这一段算作在线；顺便结算上一次「从断链到恢复」用了多久
                    onlineStartMs = sessionStartMs;
                    if (dropStartMs > 0) {
                        long drop = onlineStartMs - dropStartMs;
                        if (drop > st.longestDropMs) st.longestDropMs = drop;
                        dropStartMs = 0;
                        saveStats();
                    }
                } catch (Throwable e) {
                    boolean userStopped = stopping;
                    String why = brief(e);
                    log("启动失败：" + why);
                    status("启动失败", false);
                    cleanup();
                    // 硬件还没连上（板子没开、跑远了、配对掉了）也属于可重试情形，
                    // 用户没点停止就一直往后重试，别让界面停在「启动失败」等人来点
                    if (!userStopped) scheduleRetry("启动失败：" + why);
                } finally {
                    starting = false;
                }
            }
        }, "host-start");
        t.start();
    }

    public static void stop() {
        // 用户明确点停止：把自动重连一起关掉，否则会在后台无限重试
        boolean wasRetrying = retryScheduled;
        autoRetry = false;
        retryScheduled = false;
        retryCount = 0;
        sessionStartMs = 0;
        if (!running && !starting && proc == null) {
            // 只在「等重连」的间隙点停止时补一句，否则界面会一直停在「断链重连中」
            if (wasRetrying) {
                status("已停止", false);
                log("已停止（已取消自动重连）");
            }
            return;
        }
        log("正在停止…");
        stopping = true;
        status("正在停止…", false);
        teardown();
        status("已停止", false);
        log("已停止");
        // 用户明确停止：唤醒锁一起放掉，免得后台白耗电
        releaseWake();
    }

    /** 只做拆机（杀 Host、关链路、收线程），不动 autoRetry；重连时也走这里 */
    private static void teardown() {
        stopping = true;
        // 结算这一段的在线时长（重连时也走这里，不会漏算）
        if (onlineStartMs > 0) {
            st.onlineMs += System.currentTimeMillis() - onlineStartMs;
            onlineStartMs = 0;
            saveStats();
        }
        try { killHost(proc); } catch (Throwable ignored) { }
        proc = null;

        // 顺序很重要：先把 fd 置 -1 再关，避免桥接线程拿到一个已经被复用/关闭的 fd 编号，
        // 读到别的设备或抛 EBADF 后一直重试
        closeLink();
        ptyFd = -1;
        try { PtyMux.closeMaster(); } catch (Throwable ignored) { }

        joinQuietly(tUp);
        joinQuietly(tDown);
        joinQuietly(tLog);
        // join 超时（线程卡在 JNI 里）不能再让它跑第二轮：桥接线程都看 stopping 标志
        tUp = null; tDown = null; tLog = null;
        running = false;
        // 断链期间不持锁：等下一次重连时再拿，免得连着退避几轮白耗电
        releaseWake();
    }

    /** 异常转一行文字：message 为空时只用类型名，别把 "null" 打到界面上 */
    private static String brief(Throwable e) {
        if (e == null) return "未知错误";
        String m = e.getMessage();
        String cls = e.getClass().getSimpleName();
        if (m == null || m.trim().length() == 0) return cls;
        return m.startsWith(cls) ? m : cls + "：" + m;
    }

    /**
     * 链路断开或 Host 崩溃后自动重连：5→10→20→40→60 秒退避（上一轮跑够 2 分钟就重置），
     * 界面与通知栏显示第几次重连。用户点「停止」即取消。
     */
    private static void scheduleRetry(final String why) {
        scheduleRetry(why, 5);
    }

    /** firstDelay：第 1 次退避秒数。板子无应答主动重启走 2 秒，因为链路大概率还活着 */
    private static void scheduleRetry(final String why, int firstDelay) {
        synchronized (HostCore.class) {
            if (!autoRetry || retryScheduled) return;
            retryScheduled = true;
        }
        if (sessionStartMs > 0 && System.currentTimeMillis() - sessionStartMs > 120000L) {
            retryCount = 0;
        }
        retryCount++;
        int delay = firstDelay;
        for (int i = 1; i < retryCount && delay < RETRY_DELAY_MAX_S; i++) delay *= 2;
        if (delay > RETRY_DELAY_MAX_S) delay = RETRY_DELAY_MAX_S;

        final int d = delay;
        final int n = retryCount;
        // 统计：今天第几次重连、这次断链从什么时候开始、最近一次原因
        synchronized (HostCore.class) {
            st.retries++;
            st.lastReason = why == null ? "" : why;
            if (dropStartMs == 0) dropStartMs = System.currentTimeMillis();
            saveStats();
        }
        log("自动重连：第 " + n + " 次，原因=" + why + "，" + d + " 秒后重试（点「停止」可取消）");
        status("断链重连中 · " + shortWhy(why) + "（第 " + n + " 次，" + d + " 秒后）", false);

        new Thread(new Runnable() {
            public void run() {
                // 先把残局收干净再等：板子已经断了，没必要让 Host 空转
                try { teardown(); } catch (Throwable ignored) { }
                // 分段等，用户点「立即重试」可以不等到点
                long end = System.currentTimeMillis() + d * 1000L;
                while (System.currentTimeMillis() < end) {
                    if (skipWait) break;
                    try { Thread.sleep(200L); } catch (InterruptedException ignored) { }
                }
                skipWait = false;
                if (!autoRetry) { retryScheduled = false; return; }
                Context c = lastCtx;
                String m = lastMode, b = lastBt, u = lastUsb;
                retryScheduled = false;
                if (c == null || m == null) return;
                start(c, m, b, u);
            }
        }, "host-retry").start();
    }

    private static void joinQuietly(Thread t) {
        if (t == null) return;
        try { t.join(1200); } catch (InterruptedException ignored) { }
    }

    private static void closeLink() {
        try { if (btSock != null) btSock.close(); } catch (Throwable ignored) { }
        btSock = null;
        try { if (usb != null) usb.close(); } catch (Throwable ignored) { }
        usb = null;
        linkIn = null;
        linkOut = null;
    }

    private static void cleanup() {
        stopping = true;
        try { killHost(proc); } catch (Throwable ignored) { }
        proc = null;
        try { PtyMux.closeMaster(); } catch (Throwable ignored) { }
        ptyFd = -1;
        closeLink();
        running = false;
    }

    // ---------- 蓝牙 ----------

    private static BluetoothSocket connectSpp(String addr) throws Exception {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) throw new Exception("本机没有蓝牙适配器");
        // 蓝牙开关关着的时候四个通道都会抛 InvocationTargetException，
        // 那句话对用户没意义，直接说清楚
        if (!adapter.isEnabled()) throw new Exception("蓝牙未打开");
        BluetoothDevice dev = adapter.getRemoteDevice(addr);

        Exception last = null;
        String[] labels = {"标准通道", "标准通道-不加密", "反射通道1", "反射通道1-不加密"};
        boolean[] insecure = {false, true, false, true};
        int[] chans = {0, 0, 1, 1};

        for (int attempt = 1; attempt <= 3; attempt++) {
            try { adapter.cancelDiscovery(); } catch (Throwable ignored) { }

            for (int k = 0; k < labels.length; k++) {
                Object o = tryConnect(dev, insecure[k], chans[k], labels[k]);
                if (o instanceof BluetoothSocket) {
                    log("蓝牙链路已建立（第 " + attempt + " 次尝试，走 " + lastOkLabel + "）");
                    return (BluetoothSocket) o;
                }
            }
            if (lastErr != null) last = lastErr;
            if (attempt < 3) Thread.sleep(1500);
        }
        throw last == null ? new Exception("蓝牙连接失败") : last;
    }

    /** 一键重配：解绑 + 重新发起配对。返回 "ok" 或失败原因文字 */
    static String repairBond(String addr) {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return "本机没有蓝牙适配器";
            BluetoothDevice dev = adapter.getRemoteDevice(addr);
            try { adapter.cancelDiscovery(); } catch (Throwable ignored) { }

            java.lang.reflect.Method rm = dev.getClass().getMethod("removeBond");
            Object r = rm.invoke(dev);
            boolean removed = (r instanceof Boolean) && ((Boolean) r).booleanValue();
            log("removeBond(" + addr + ") = " + removed);
            if (!removed) return "系统拒绝解绑（removeBond 返回 false）";

            Thread.sleep(2000);
            boolean bonding = dev.createBond();
            log("createBond(" + addr + ") = " + bonding);
            if (!bonding) return "解绑成功，但重新发起配对失败，请在系统蓝牙里手动点该设备配对";
            return "ok";
        } catch (Throwable t) {
            log("repairBond 失败：" + t.getClass().getSimpleName() + " " + t.getMessage());
            String m = t.getMessage();
            return t.getClass().getSimpleName() + (m == null ? "" : "：" + m);
        }
    }

    /** 依次尝试各种建链方式；成功返回 socket，失败返回 null 并把异常记到 lastErr */
    private static Exception lastErr = null;
    private static String lastOkLabel = "";

    private static Object tryConnect(BluetoothDevice dev, boolean insecure, int channel, String label) {
        BluetoothSocket sock = null;
        try {
            if (channel == 0) {
                sock = insecure
                        ? dev.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                        : dev.createRfcommSocketToServiceRecord(SPP_UUID);
            } else {
                java.lang.reflect.Method m = dev.getClass()
                        .getMethod(insecure ? "createInsecureRfcommSocket" : "createRfcommSocket", int.class);
                sock = (BluetoothSocket) m.invoke(dev, Integer.valueOf(channel));
            }
            sock.connect();
            lastOkLabel = label;
            return sock;
        } catch (Exception e) {
            String em = e.getMessage();
            if (em == null || em.trim().length() == 0) em = e.getClass().getSimpleName();
            lastErr = new Exception(label + "：" + em);
            log(label + " 失败：" + em);
            try { if (sock != null) sock.close(); } catch (Throwable ignored) { }
            return null;
        }
    }

    // ---------- 配置文件 ----------

    private static File prepareIni(Context ctx, String slavePath) throws Exception {
        File userIni = new File(workDir, "MMDVM.ini");
        if (!userIni.exists()) {
            copyAsset(ctx, "MMDVM.ini", userIni);
            log("已释放默认配置 MMDVM.ini");
        }

        List<String> lines = new ArrayList<String>();
        BufferedReader r = new BufferedReader(new InputStreamReader(
                new java.io.FileInputStream(userIni), "UTF-8"));
        String line;
        while ((line = r.readLine()) != null) lines.add(line);
        r.close();

        boolean inModem = false;
        boolean wrotePort = false;
        for (int i = 0; i < lines.size(); i++) {
            String s = lines.get(i);
            String t = s.trim();
            if (t.startsWith("[")) {
                inModem = t.equalsIgnoreCase("[Modem]");
                continue;
            }
            if (inModem) {
                String key = t;
                int eq = key.indexOf('=');
                if (eq > 0) key = key.substring(0, eq).trim();
                if (key.equalsIgnoreCase("Port")) {
                    lines.set(i, "Port=" + slavePath);
                    wrotePort = true;
                } else if (key.equalsIgnoreCase("Protocol")) {
                    lines.set(i, "Protocol=uart");
                }
            }
        }
        if (!wrotePort) {
            // 不能用 lines.indexOf("[Modem]")：大小写或行尾空格不一致就找不到，
            // 会在文件末尾追加第二个 [Modem] 段，端口配置反而失效
            int idx = -1;
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (t.length() > 2 && t.charAt(0) == '[' && t.charAt(t.length() - 1) == ']'
                        && t.substring(1, t.length() - 1).trim().equalsIgnoreCase("Modem")) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) {
                lines.add("[Modem]");
                idx = lines.size() - 1;
            }
            lines.add(idx + 1, "Port=" + slavePath);
            lines.add(idx + 2, "Protocol=uart");
        }

        File runIni = new File(workDir, "MMDVM.run.ini");
        FileOutputStream fos = new FileOutputStream(runIni);
        StringBuilder sb = new StringBuilder();
        // 安卓是 Linux，统一用 LF 换行，避免 \r 混进配置值
        for (String s : lines) sb.append(s).append('\n');
        fos.write(sb.toString().getBytes("UTF-8"));
        fos.close();
        return runIni;
    }

    // ---------- 可执行文件 ----------

    /** 环境自检信息，出问题时这几行能直接定位 */
    private static void logEnv(Context ctx) {
        String abi = abis();
        log("手机：" + Build.MANUFACTURER + " " + Build.MODEL
                + "  Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "  ABI=" + abi);
        File libDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        File host = new File(libDir, "libmmdvmhost.so");
        log("nativeLibraryDir=" + libDir.getAbsolutePath()
                + "  存在=" + host.exists() + "  可执行=" + host.canExecute()
                + "  大小=" + (host.exists() ? host.length() : 0));
    }

    private static String abis() {
        try {
            StringBuilder sb = new StringBuilder();
            for (String s : Build.SUPPORTED_ABIS) {
                if (sb.length() > 0) sb.append('/');
                sb.append(s);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "未知";
        }
    }

    private static String pidOf(Process p) {
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return String.valueOf(f.getInt(p));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 读一个 /proc 下的文本文件（cmdline 用 NUL 分隔，这里换成空格） */
    private static String readProcText(File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n).replace('\0', ' ').trim();
        } catch (Throwable t) {
            return "";
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 杀掉本 App 名下残留的 Host 进程。
     * 父进程被系统冻结/杀掉、或 proc.destroy() 只发了 SIGTERM 而 Host 卡在原生循环里时，
     * 这些孤儿会一直留着：占着虚拟串口、还 100% 吃 CPU（实测见过 96.5% 空转）。
     * 同 uid 的进程可以直接 sendSignal(9)。
     */
    private static void killStrayHosts() {
        File[] ds = new File("/proc").listFiles();
        if (ds == null) return;
        int self = android.os.Process.myPid();
        for (File d : ds) {
            String name = d.getName();
            if (name.length() == 0 || !Character.isDigit(name.charAt(0))) continue;
            int pid;
            try { pid = Integer.parseInt(name); } catch (Throwable t) { continue; }
            if (pid == self) continue;
            String cmd = readProcText(new File(d, "cmdline")).toLowerCase();
            if (cmd.length() == 0) continue;
            if (cmd.indexOf("mmdvmhost") < 0 && cmd.indexOf("libmmdvmhost.so") < 0) continue;
            try {
                android.os.Process.sendSignal(pid, 9);
                log("清理残留 Host 进程 pid=" + pid);
            } catch (Throwable ignored) { }
        }
    }

    /** 杀掉一个 Host：先 SIGTERM，200ms 后还在就 SIGKILL（destroy() 对卡在原生循环的进程不可靠） */
    private static void killHost(Process p) {
        if (p == null) return;
        String pid = pidOf(p);
        try { p.destroy(); } catch (Throwable ignored) { }
        try {
            int v = Integer.parseInt(pid);
            Thread.sleep(200L);
            if (p.isAlive()) {
                android.os.Process.sendSignal(v, 9);
                log("Host 没理 SIGTERM，已强制结束 pid=" + v);
            }
        } catch (Throwable ignored) { }
    }

    /** 首选 lib 目录直接执行（Android 10+ 对私有目录的 exec 有 SELinux 限制），失败再复制 */
    private static File ensureExecutable(Context ctx) throws Exception {
        File srcBin = new File(ctx.getApplicationInfo().nativeLibraryDir, "libmmdvmhost.so");
        if (!srcBin.exists()) throw new Exception("找不到 MMDVMHost：" + srcBin.getAbsolutePath());
        if (!srcBin.canExecute()) {
            try { srcBin.setExecutable(true, false); } catch (Throwable ignored) { }
        }
        return srcBin;
    }

    /** 复制一份到私有目录并赋权（lib 目录直跑被拦时的退路） */
    private static File copyOut(Context ctx) throws Exception {
        File srcBin = new File(ctx.getApplicationInfo().nativeLibraryDir, "libmmdvmhost.so");
        File dst = new File(workDir, "mmdvmhost");
        InputStream in = new java.io.FileInputStream(srcBin);
        FileOutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
        dst.setReadable(true, true);
        dst.setExecutable(true, false);
        if (!dst.canExecute()) throw new Exception("无法给 MMDVMHost 赋执行权限：" + dst.getAbsolutePath());
        return dst;
    }

    private static void copyAsset(Context ctx, String name, File dst) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        FileOutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
    }

    // ---------- 桥接线程 ----------

    private static void startLogPump() {
        final Process p = proc;
        tLog = new Thread(new Runnable() {
            public void run() {
                // 主动重启时用这个覆盖退出原因，界面文字才说得清楚
                String whyOverride = null;
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        log(line);
                        // 板子无应答时 MMDVMHost 会先打这句，再自己重开串口；
                        // 而它的重开循环第二次必然空指针崩溃（SerialModem.cpp open() 里 m_serial 被置 NULL）。
                        // 所以这里抢在它前面把 Host 杀掉重启，把 12 秒（崩+退避）压到 2 秒。
                        if (!stopping && line.indexOf("No reply from the modem for some time") >= 0) {
                            if (!stopping) {
                                log("板子无应答：主动重启 Host（不等它 7 秒后空指针崩溃）");
                                whyOverride = "板子无应答（主动重启）";
                                try { p.destroy(); } catch (Throwable ignored) { }
                            }
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (!stopping) {
                        int code = -999;
                        try { code = p.waitFor(); } catch (Throwable ignored) { }
                        // 139/11 = SIGSEGV：这就是「必崩」那条路径真的崩了，统计里要留痕
                        if (code == 139 || code == 11 || code == -11) {
                            synchronized (HostCore.class) { st.crashes++; saveStats(); }
                        }
                        if (whyOverride == null) {
                            log("MMDVMHost 进程已退出，exitCode=" + code
                                    + (code == 0 ? "" : "（非 0：常见为配置/串口/权限问题，上面几行就是原因）"));
                        }
                        if (autoRetry) {
                            scheduleRetry(whyOverride != null ? whyOverride
                                    : "MMDVMHost 退出 exitCode=" + code,
                                    whyOverride != null ? 2 : 5);
                        } else {
                            status("已停止", false);
                            cleanup();
                        }
                    }
                }
            }
        }, "host-log");
        tLog.start();
    }

    private static void startBridge() {
        tUp = new Thread(new Runnable() {
            public void run() {
                // 话音帧是实时流，抬高优先级避免被 UI/网络线程抢占后成批补发
                try {
                    android.os.Process.setThreadPriority(
                            android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
                } catch (Throwable ignored) { }
                byte[] buf = new byte[4096];
                int usbFails = 0;
                try {
                    while (!stopping) {
                        int n;
                        if (usb != null) {
                            n = usb.read(buf, 200);
                            if (n < 0) {
                                // bulkTransfer 出错会一路返回 -1；不加以节制就是死循环把核跑满
                                usbFails++;
                                if (usbFails > 200) throw new Exception("USB 读取连续失败，设备可能已拔出");
                                Thread.sleep(20);
                                continue;
                            }
                            usbFails = 0;
                            if (n == 0) continue;   // 超时，正常情况
                        } else if (linkIn != null) {
                            n = linkIn.read(buf);
                            if (n <= 0) break;
                        } else {
                            Thread.sleep(200);
                            continue;
                        }
                        int off = 0;
                        while (off < n && !stopping) {
                            int fd = ptyFd;
                            if (fd < 0) break;   // stop() 已经把主设备关了
                            int w = PtyMux.writeMaster(fd, buf, off, n - off);
                            if (w > 0) off += w;
                            else if (w == -2) {
                                // 非阻塞 fd 写满（对端没读）时不能死循环空转，让出 1ms
                                Thread.sleep(1);
                            }
                            else break;
                        }
                    }
                } catch (Throwable e) {
                    if (!stopping) log("硬件→Host 桥接结束：" + e.getMessage());
                } finally {
                    // 板子那头把 SPP 断了（read 返回 -1 / socket closed）也走这里：
                    // 不重连的话界面会一直停在「运行中」，实际早就收不到了
                    if (!stopping) scheduleRetry("硬件链路读结束");
                }
            }
        }, "bridge-up");

        tDown = new Thread(new Runnable() {
            public void run() {
                try {
                    android.os.Process.setThreadPriority(
                            android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
                } catch (Throwable ignored) { }
                byte[] buf = new byte[4096];
                int idle = 0;
                try {
                    while (!stopping) {
                        int fd = ptyFd;
                        if (fd < 0) break;   // stop() 已经把主设备关了
                        int n = PtyMux.readMaster(fd, buf);
                        if (n > 0) {
                            idle = 0;
                            if (usb != null) usb.write(buf, n);
                            else if (linkOut != null) { linkOut.write(buf, 0, n); linkOut.flush(); }
                        } else if (n == 0) {
                            idle = 0;
                            Thread.sleep(50);
                        } else if (n == -2) {
                            // 非阻塞 fd 没数据（EAGAIN）。有流量时 2ms 一轮（4.8kbps 语音远够），
                            // 连续空转就退到 15ms，免得 URGENT_AUDIO 线程 200 次/秒常驻唤醒
                            if (idle < 3) { idle++; Thread.sleep(2); }
                            else Thread.sleep(15);
                        } else {
                            break;
                        }
                    }
                } catch (Throwable e) {
                    if (!stopping) log("Host→硬件桥接结束：" + e.getMessage());
                } finally {
                    if (!stopping) scheduleRetry("硬件链路写结束");
                }
            }
        }, "bridge-down");

        tUp.start();
        tDown.start();
    }
}