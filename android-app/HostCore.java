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

    public static void start(final Context context, final String mode, final String btAddr, final String usbName) {
        if (running || starting) {
            log("已经在运行了");
            return;
        }
        starting = true;
        stopping = false;
        final Context ctx = context.getApplicationContext();

        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    workDir = ctx.getFilesDir();
                    logEnv(ctx);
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
                } catch (Throwable e) {
                    log("启动失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
                    status("启动失败", false);
                    cleanup();
                } finally {
                    starting = false;
                }
            }
        }, "host-start");
        t.start();
    }

    public static void stop() {
        if (!running && !starting && proc == null) {
            return;
        }
        log("正在停止…");
        stopping = true;
        status("正在停止…", false);

        try { if (proc != null) proc.destroy(); } catch (Throwable ignored) { }
        proc = null;

        // 顺序很重要：先把 fd 置 -1 再关，避免桥接线程拿到一个已经被复用/关闭的 fd 编号，
        // 读到别的设备或抛 EBADF 后一直重试
        closeLink();
        // 先把 fd 置 -1 再关：桥接线程每轮都从 ptyFd 重新取，
        // 置 -1 之后它们读到非法 fd 立即返回 -1 退出，不会再用到关闭后可能被复用的编号
        ptyFd = -1;
        try { PtyMux.closeMaster(); } catch (Throwable ignored) { }

        joinQuietly(tUp);
        joinQuietly(tDown);
        joinQuietly(tLog);
        // join 超时（线程卡在 JNI 里）不能再让它跑第二轮：桥接线程都看 stopping 标志
        tUp = null; tDown = null; tLog = null;

        status("已停止", false);
        log("已停止");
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
        try { if (proc != null) proc.destroy(); } catch (Throwable ignored) { }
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
            lastErr = new Exception(label + " → " + e.getMessage());
            log(label + " 失败：" + e.getMessage());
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
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        log(line);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (!stopping) {
                        int code = -999;
                        try { code = p.waitFor(); } catch (Throwable ignored) { }
                        log("MMDVMHost 进程已退出，exitCode=" + code
                                + (code == 0 ? "" : "（非 0：常见为配置/串口/权限问题，上面几行就是原因）"));
                        status("已停止", false);
                        cleanup();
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
                }
            }
        }, "bridge-down");

        tUp.start();
        tDown.start();
    }
}