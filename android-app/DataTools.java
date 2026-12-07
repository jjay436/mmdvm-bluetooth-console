package com.bd7msl.mmdvmphone;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** 服务器探测、呼号库下载、ini 改写 */
public final class DataTools {

    public static final String IDS_URL = "https://database.radioid.net/static/user.csv";

    public interface Progress {
        void onStatus(String text);
    }

    private DataTools() { }

    /** 返回：在线 / 主机可达 / 超时 / 离线 */
    public static String probe(String host, int port, int timeoutMs) {
        InetAddress addr;
        try {
            addr = InetAddress.getByName(host);
        } catch (Throwable t) {
            return "离线";
        }
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(addr, port), timeoutMs);
            return "在线";
        } catch (SocketTimeoutException te) {
            return "超时";
        } catch (IOException ioe) {
            // 域名通了但端口连不上：拒绝、路由不可达等
            return "主机可达";
        } catch (Throwable t) {
            return "主机可达";
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    /** 下载 database.radioid.net 的 user.csv，裁剪成 MMDVMHost 用的 DMRIds.dat */
    public static int updateIds(File dir, Progress p) throws Exception {
        if (p != null) p.onStatus("正在连接 database.radioid.net…");
        HttpURLConnection c = (HttpURLConnection) new URL(IDS_URL).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(90000);
        c.setRequestProperty("User-Agent", "MMDVMPhone/1.0");
        int code = c.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);

        File tmp = new File(dir, "DMRIds.dat.tmp");
        File tmpDetail = new File(dir, IdsLookup.FILE + ".tmp");
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"), 1 << 16);
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8"), 1 << 16);
        BufferedWriter wd = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmpDetail), "UTF-8"), 1 << 16);
        int count = 0;
        try {
            String line;
            boolean first = true;
            while ((line = r.readLine()) != null) {
                if (first) {
                    first = false;
                    if (line.startsWith("RADIO_ID")) continue;
                }
                String[] q = splitCsv(line);
                if (q.length < 2 || q[0].length() == 0 || q[1].length() == 0) continue;
                w.write(q[0]);
                w.write(',');
                w.write(q[1]);
                w.write(',');
                w.write(q.length > 2 ? q[2] : "");
                w.write('\n');

                // 详情表给界面用：id|call|first|city|state|country
                wd.write(q[0]);
                wd.write('|');
                wd.write(q[1]);
                for (int k = 2; k <= 6; k++) {
                    wd.write('|');
                    if (k < q.length) wd.write(q[k].replace('|', '/'));
                }
                wd.write('\n');

                count++;
                if (p != null && count % 20000 == 0) p.onStatus("已写入 " + count + " 条…");
            }
        } finally {
            try { w.close(); } catch (Throwable ignored) { }
            try { wd.close(); } catch (Throwable ignored) { }
            try { r.close(); } catch (Throwable ignored) { }
            c.disconnect();
        }

        if (count <= 0) {
            tmp.delete();
            tmpDetail.delete();
            throw new Exception("没有解析到有效数据");
        }

        File dst = new File(dir, "DMRIds.dat");
        if (dst.exists() && !dst.delete()) throw new Exception("旧 DMRIds.dat 删不掉");
        if (!tmp.renameTo(dst)) throw new Exception("重命名 DMRIds.dat 失败");

        File dstDetail = new File(dir, IdsLookup.FILE);
        if (dstDetail.exists()) dstDetail.delete();
        tmpDetail.renameTo(dstDetail);
        return count;
    }

    /** 呼号库现状：条数 / 大小 / 时间 */
    public static String idsInfo(File dir) {
        File f = new File(dir, "DMRIds.dat");
        if (!f.exists()) return "呼号库：未下载（日志会出现 Cannot open ID lookup file）";
        int lines = 0;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"), 1 << 16);
            while (r.readLine() != null) lines++;
            r.close();
        } catch (Throwable ignored) { }
        return "呼号库：" + lines + " 条，"
                + (f.length() / 1024 / 1024) + " MB，"
                + android.text.format.DateFormat.format("MM-dd HH:mm", f.lastModified());
    }

    /** 当前配置里的 DMR 主服务器 */
    public static String currentMaster(File ini) {
        String host = null, port = null;
        try {
            List<String> lines = readLines(ini);
            boolean in = false;
            for (String raw : lines) {
                String t = raw.trim();
                if (t.startsWith("[")) { in = t.equalsIgnoreCase("[DMR Network]"); continue; }
                if (!in) continue;
                int eq = t.indexOf('=');
                if (eq <= 0) continue;
                String k = t.substring(0, eq).trim();
                if (k.equalsIgnoreCase("Address")) host = t.substring(eq + 1).trim();
                if (k.equalsIgnoreCase("Port")) port = t.substring(eq + 1).trim();
            }
        } catch (Throwable ignored) { }
        if (host == null) return "当前主服务器：（配置里没写）";
        return "当前主服务器：" + host + ":" + (port == null ? BmServers.BM_PORT : port);
    }

    /** 把选中的服务器写进 [DMR Network] */
    public static String applyServer(File ini, BmServers.Entry e) throws Exception {
        List<String> lines = readLines(ini);
        boolean in = false;
        boolean wroteAddr = false, wrotePort = false;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.startsWith("[")) { in = t.equalsIgnoreCase("[DMR Network]"); continue; }
            if (!in) continue;
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).trim();
            if (k.equalsIgnoreCase("Address")) { lines.set(i, "Address=" + e.host); wroteAddr = true; }
            else if (k.equalsIgnoreCase("Port")) { lines.set(i, "Port=" + e.port); wrotePort = true; }
        }
        if (!wroteAddr || !wrotePort) {
            int idx = -1;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).trim().equalsIgnoreCase("[DMR Network]")) { idx = i; break; }
            }
            if (idx < 0) {
                lines.add("[DMR Network]");
                idx = lines.size() - 1;
            }
            if (!wroteAddr) lines.add(idx + 1, "Address=" + e.host);
            if (!wrotePort) lines.add(idx + 2, "Port=" + e.port);
        }

        StringBuilder sb = new StringBuilder();
        for (String s : lines) sb.append(s).append('\n');
        // 先写临时文件再替换：写到一半被杀进程，原 ini 还是完好的
        File tmp = new File(ini.getParentFile(), ini.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(sb.toString().getBytes("UTF-8"));
            out.getFD().sync();
        } finally {
            out.close();
        }
        if (!tmp.renameTo(ini)) {
            if (ini.exists() && !ini.delete()) throw new Exception("旧配置删不掉");
            if (!tmp.renameTo(ini)) throw new Exception("保存配置失败");
        }
        return e.host + ":" + e.port;
    }

    /** 带引号感知的 CSV 拆分：名字里含逗号（"SMITH, JOHN"）时不会把列拆错 */
    static String[] splitCsv(String line) {
        List<String> out = new ArrayList<String>();
        StringBuilder sb = new StringBuilder();
        boolean quote = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quote) {
                if (ch == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') { sb.append('"'); i++; }
                    else quote = false;
                } else sb.append(ch);
            } else {
                if (ch == '"') quote = true;
                else if (ch == ',') { out.add(sb.toString()); sb.setLength(0); }
                else sb.append(ch);
            }
        }
        out.add(sb.toString());
        return out.toArray(new String[out.size()]);
    }

    private static List<String> readLines(File f) throws Exception {
        List<String> lines = new ArrayList<String>();
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        String line;
        while ((line = r.readLine()) != null) lines.add(line);
        r.close();
        return lines;
    }
}