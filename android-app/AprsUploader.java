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
 */
public class AprsUploader {

    /** 登录串里的版本标识，发版时跟 build.ps1 一起改 */
    public static final String VER = "1.23";

    public interface Listener {
        void onLog(String line);

        void onState(boolean online, String text);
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
    private String lastQsoCall = "";
    private long lastQsoAt;

    /** 每次 start/stop 递增，旧线程看见代数变了立刻退出，避免停止后马上启动出现两条连接 */
    private volatile int gen;
    private volatile boolean txAlive;
    private final Object qsoLock = new Object();
    /** 通联包统一排队发，避免每次呼叫都 new 一个线程 */
    private final java.util.concurrent.ExecutorService qsoExec =
            java.util.concurrent.Executors.newSingleThreadExecutor();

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

    public String positionPacket() {
        String cm = comment == null ? "" : comment.trim();
        String fq = freqMhz == null ? "" : freqMhz.trim();
        String body = cm;
        if (fq.length() > 0) body = body.length() > 0 ? body + " " + fq + "MHz" : fq + "MHz";
        return myCall() + ">APRS,TCPIP*:!" + coords(lat, lon) + "&" + body;
    }

    public String statusPacket() {
        String cm = comment == null ? "" : comment.trim();
        return myCall() + ">APRS,TCPIP*:>" + (cm.length() > 0 ? cm + " " : "") + "online";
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
        running = false;
        gen++;                 // 让在跑的收发线程立刻失效
        online = false;
        Thread t = txThread;
        txThread = null;
        if (t != null) t.interrupt();
        rxThread = null;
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
                    if (out != null && (lastPosAt == 0 || System.currentTimeMillis() - lastPosAt > iv)) {
                        send(positionPacket());
                        send(statusPacket());
                        lastPosAt = System.currentTimeMillis();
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