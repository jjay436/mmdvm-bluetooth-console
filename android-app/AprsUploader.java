package com.bd7msl.mmdvmphone;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;

/**
 * APRS-IS 上传：位置包、状态包、通联摘要包。
 * 与 PC 面板的 AprsClient 协议完全一致。
 *
 * v1.24 修正：
 *  - 版本号不再硬编码（登录串里用 BuildConfig 的 versionName），避免和 build.ps1 脱钩
 *  - 状态包只在登录成功后和每小时的心跳里发，不再跟着每个位置包重复发
 *    （APRS-IS 对同一台站的同类报文有节流，重发多了会被服务器罚）
 *  - 查线时明确提示「机器人在线」语义：位置包 + 状态包是两条独立报文
 *  - stop() 先落 running/gen 让旧线程失效，再趁连接还在补发 >offline，最后才关 socket
 *  - GPS 模式下每次位置包重新取定位（调用方通过位置源回调提供）
 */
public class AprsUploader {

    /** 登录串里的软件标识版本，取自 APK 的 versionName，不再手工维护 */
    public static final String VER = appVersion();

    public interface Listener {
        void onLog(String line);

        void onState(boolean online, String text);

        /** 返回 {lat, lon}，取不到返回 null。只在 useGps=true 时位置包发送前调用 */
        double[] locate();
    }

    public String host = "rotate.aprs2.net";
    public int port = 14580;
    public String call = "";
    public String pass = "";
    public double lat = 0;
    public double lon = 0;
    public String comment = "MMDVM DMR";
    public String freqMhz = "";
    public int intervalMin = 10;
    public boolean useGps = false;
    public boolean sendQso = true;

    private Listener listener;
    private volatile Socket sock;
    private volatile OutputStreamWriter out;
    private Thread rxThread;
    private Thread txThread;
    private volatile boolean running;
    private volatile boolean online;
    private volatile long lastSendAt;
    private volatile long lastPosAt;
    private volatile long lastStatusAt;
    private String lastQsoCall = "";
    private long lastQsoAt;

    /** 每次 start/stop 递增，旧线程看见代数变了立刻退出，避免停止后马上启动出现两条连接 */
    private volatile int gen;
    private volatile boolean txAlive;
    private final Object qsoLock = new Object();
    /** 通联包统一排队发，避免每次呼叫都 new 一个线程 */
    private final java.util.concurrent.ExecutorService qsoExec =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private static String appVersion() {
        try {
            // 反射读 BuildConfig，避免这份源码在没有 R/BuildConfig 的纯 javac 构建下编译失败
            Class<?> c = Class.forName("com.bd7msl.mmdvmphone.BuildConfig");
            Object v = c.getField("VERSION_NAME").get(null);
            String s = String.valueOf(v);
            if (s != null && s.length() > 0 && !s.equals("null")) return s;
        } catch (Throwable ignored) { }
        return "1.24";
    }

    public AprsUploader(Listener l) {
        this.listener = l;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isOnline() {
        return online;
    }

    public long lastSendAt() {
        return lastSendAt;
    }

    /** 标准 APRS passcode 算法 */
    public static int passcodeOf(String cs) {
        String c = cs == null ? "" : cs.trim().toUpperCase(Locale.US);
        int dash = c.indexOf('-');
        if (dash > 0) c = c.substring(0, dash);
        int hash = 0x73e2;
        for (int i = 0; i < c.length(); i += 2) {
            hash ^= (c.charAt(i) << 8);
            if (i + 1 < c.length()) hash ^= c.charAt(i + 1);
        }
        return hash & 0x7fff;
    }

    /** DDMM.mmN/DDDMM.mmE */
    public static String coords(double la, double lo) {
        String ns = la >= 0 ? "N" : "S";
        String ew = lo >= 0 ? "E" : "W";
        double ala = Math.abs(la);
        double alo = Math.abs(lo);
        int dLa = (int) ala;
        double mLa = (ala - dLa) * 60.0;
        int dLo = (int) alo;
        double mLo = (alo - dLo) * 60.0;
        return String.format(Locale.US, "%02d%05.2f%s/%03d%05.2f%s", dLa, mLa, ns, dLo, mLo, ew);
    }

    /** 位置包；lat/lon 由调用方决定（GPS 模式每次重新取） */
    public String positionPacket(double la, double lo) {
        String cm = comment == null ? "" : comment.trim();
        String fq = freqMhz == null ? "" : freqMhz.trim();
        String body = cm;
        if (fq.length() > 0) body = body.length() > 0 ? body + " " + fq + "MHz" : fq + "MHz";
        // coords() 的格式串里已经带了符号表字符（第 8 位的 '/'）和经度，
        // 这里再补一个 '/' 会让纬度字段整体错位一格，所有 APRS 解码器都会丢弃这个包
        return myCall() + ">APRS,TCPIP*:!" + coords(la, lo) + "&" + body;
    }

    /** 位置包；fixed 坐标版本 */
    public String positionPacket() {
        return positionPacket(lat, lon);
    }

    public String statusPacket() {
        String cm = comment == null ? "" : comment.trim();
        return myCall() + ">APRS,TCPIP*:>" + (cm.length() > 0 ? cm + " " : "") + "online";
    }

    /** 停止时的下线状态：不发的话 APRS-IS 上会一直显示该台站在线 */
    public String offlinePacket() {
        return myCall() + ">APRS,TCPIP*:>offline";
    }

    /** 通联摘要：同一呼号 60 秒内只发一次 */
    public void qso(String target, String talkgroup, String src) {
        if (!running || !sendQso) return;
        String t = target == null ? "" : target.trim().toUpperCase(Locale.US);
        if (t.length() == 0) return;
        long now = System.currentTimeMillis();
        synchronized (qsoLock) {
            if (t.equals(lastQsoCall) && now - lastQsoAt < 60000L) return;
            lastQsoCall = t;
            lastQsoAt = now;
        }
        String tg = talkgroup == null ? "" : talkgroup.trim();
        String net = (src != null && src.indexOf("网络") >= 0) ? "NET" : "RF";
        final String pkt = myCall() + ">APRS,TCPIP*:>RX " + t + (tg.length() > 0 ? " " + tg : "") + " " + net;
        // 通联回调来自界面线程，网络写必须排队到后台，否则抛 NetworkOnMainThreadException
        qsoExec.execute(new Runnable() {
            public void run() { send(pkt); }
        });
    }

    private String myCall() {
        return call == null ? "" : call.trim().toUpperCase(Locale.US);
    }

    public void start() {
        if (running) return;
        if (myCall().length() < 3) {
            log("× 呼号没填，先填 BD7MSL-10 这种");
            return;
        }
        running = true;
        online = false;
        lastSendAt = 0;
        lastPosAt = 0;
        lastStatusAt = 0;
        txAlive = false;
        gen++;
        final int myGen = gen;
        rxThread = new Thread(new Runnable() {
            public void run() {
                rxLoop(myGen);
            }
        }, "aprs-rx");
        rxThread.start();
    }

    public void stop() {
        // 顺序：先落 running 与 gen（在跑的收发线程立刻失效），
        // 再趁连接还在补发一包 >offline，最后才关 socket
        running = false;
        gen++;
        online = false;
        Thread t = txThread;
        txThread = null;
        if (t != null) t.interrupt();
        rxThread = null;
        // 这一包不经过 send()：running 已经是 false，这里直接写最后一个状态
        try {
            OutputStreamWriter o = out;
            if (o != null && sock != null && sock.isConnected()) {
                o.write(offlinePacket() + "\r\n");
                o.flush();
            }
        } catch (Throwable ignored) { }
        closeQuietly();
        if (listener != null) listener.onState(false, "已停止");
        log("■ 已停止上传");
    }

    private void closeQuietly() {
        OutputStreamWriter o = out;
        out = null;
        if (o != null) {
            try {
                o.close();
            } catch (Exception ignored) {
            }
        }
        Socket s = sock;
        sock = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void log(String s) {
        if (listener != null) listener.onLog(s);
    }

    private void rxLoop(final int myGen) {
        while (running && myGen == gen) {
            try {
                log("→ 连接 " + host + ":" + port);
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, port), 15000);
                if (!running || myGen != gen) { try { s.close(); } catch (Exception ignored) { } break; }
                s.setKeepAlive(true);
                sock = s;
                OutputStreamWriter ow = new OutputStreamWriter(s.getOutputStream(), "ISO-8859-1");
                out = ow;
                // 不带 filter：别人台站的包我们一律丢弃，白占流量
                send("user " + myCall() + " pass " + (pass == null ? "" : pass.trim())
                        + " vers MMDVMPhone " + VER);
                BufferedReader r = new BufferedReader(
                        new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
                String l;
                while (running && myGen == gen && (l = r.readLine()) != null) {
                    if (l.startsWith("# logresp")) {
                        boolean ok = l.indexOf("verified") >= 0 && l.indexOf("unverified") < 0;
                        online = ok;
                        log(l);
                        if (listener != null) {
                            listener.onState(ok, ok ? "已登录（verified）" : "已登录（unverified，check passcode）");
                        }
                        if (ok) startTx(myGen);
                    } else if (l.startsWith("# aprsc")) {
                        // 服务器定时问候，不写日志，免得把有用信息挤掉
                    } else if (l.startsWith("#")) {
                        log(l);
                    }
                }
            } catch (Exception e) {
                if (running && myGen == gen) log("× 连接异常：" + e.getMessage());
            }
            online = false;
            if (listener != null && running && myGen == gen) listener.onState(false, "连接断开");
            closeQuietly();
            if (!running || myGen != gen) break;
            log("  15 秒后重连…");
            try {
                Thread.sleep(15000);
            } catch (InterruptedException ignored) {
            }
        }
    }

    private void startTx(final int myGen) {
        if (txAlive) return;
        txAlive = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ignored) {
                }
                while (running && myGen == gen) {
                    long iv = Math.max(1, intervalMin) * 60000L;
                    long now = System.currentTimeMillis();
                    if (lastPosAt == 0 || now - lastPosAt > iv) {
                        sendPosition();
                        lastPosAt = System.currentTimeMillis();
                    }
                    // 状态包：登录后发一次，之后每小时一条心跳。
                    // 跟着位置包一起发的话，10 分钟一条 >online，APRS-IS 会当成刷屏。
                    if (lastStatusAt == 0 || now - lastStatusAt > 3600000L) {
                        send(statusPacket());
                        lastStatusAt = now;
                    }
                    try {
                        Thread.sleep(15000);
                    } catch (InterruptedException ignored) {
                    }
                }
                txAlive = false;
            }
        }, "aprs-tx");
        txThread = t;
        t.start();
    }

    /** GPS 模式每次重新取定位；取不到就退回固定坐标并写一行日志 */
    private void sendPosition() {
        if (!useGps) {
            sendFixedOrSkip();
            return;
        }
        double[] p = null;
        try {
            if (listener != null) p = listener.locate();
        } catch (Throwable ignored) { }
        if (p != null && Math.abs(p[0]) > 0.0001 && Math.abs(p[1]) > 0.0001) {
            send(positionPacket(p[0], p[1]));
            return;
        }
        log("定位暂不可用，本次用固定坐标发送");
        sendFixedOrSkip();
    }

    /** 固定坐标也没填（0,0）就不发位置包，免得在几内亚湾冒出一个台站 */
    private void sendFixedOrSkip() {
        if (Math.abs(lat) < 0.0001 && Math.abs(lon) < 0.0001) {
            log("× 没有可用坐标（[APRS] Lat/Lon 未填），本次不发位置包");
            return;
        }
        send(positionPacket(lat, lon));
    }

    private synchronized boolean send(String line) {
        if (line == null) return false;
        OutputStreamWriter o = out;
        if (o == null) return false;
        try {
            o.write(line + "\r\n");
            o.flush();
            lastSendAt = System.currentTimeMillis();
            if (line.startsWith("user ")) log("> " + myCall() + " pass **** 登录中…");
            else log("> " + line);
            return true;
        } catch (Throwable e) {
            String cls = e.getClass().getSimpleName();
            log("× 发送失败：" + cls + " " + e.getMessage());
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String[] parts = sw.toString().split("\n");
                for (int i = 0; i < parts.length && i < 4; i++) log("   " + parts[i].trim());
            } catch (Throwable ignored) { }
            return false;
        }
    }
}