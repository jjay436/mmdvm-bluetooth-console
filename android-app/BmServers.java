package com.bd7msl.mmdvmphone;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/** Brandmeister 主服务器列表：内置 28 条，可存 servers.csv 手改，和 PC 面板同一套规则 */
public final class BmServers {

    public static final int BM_PORT = 62031;

    public static class Entry {
        public String id;
        public String region;
        public String host;
        public int port = BM_PORT;
        /** 探测结果：空 / 在线 / 主机可达 / 超时 / 离线 */
        public String state = "";

        public Entry(String id, String region, String host, int port) {
            this.id = id;
            this.region = region;
            this.host = host;
            this.port = port;
        }

        public String label() {
            return id + "  " + region + "   " + host + ":" + port
                    + (state.length() == 0 ? "" : "   [" + state + "]");
        }
    }

    private BmServers() { }

    public static List<Entry> defaults() {
        List<Entry> list = new ArrayList<Entry>();
        add(list, 4602, "中国");
        add(list, 4501, "韩国");
        add(list, 5151, "菲律宾");
        add(list, 5021, "马来西亚");
        add(list, 5051, "澳大利亚");
        add(list, 3102, "美国");
        add(list, 3103, "美国");
        add(list, 3104, "美国");
        add(list, 2341, "英国");
        add(list, 2621, "德国");
        add(list, 2622, "德国");
        add(list, 2041, "荷兰");
        add(list, 2081, "法国");
        add(list, 2082, "法国");
        add(list, 2141, "西班牙");
        add(list, 2222, "意大利");
        add(list, 2282, "瑞士");
        add(list, 2302, "捷克");
        add(list, 2402, "瑞典");
        add(list, 2421, "挪威");
        add(list, 2441, "芬兰");
        add(list, 2501, "俄罗斯");
        add(list, 2502, "俄罗斯");
        add(list, 2503, "俄罗斯");
        add(list, 2602, "波兰");
        add(list, 2681, "葡萄牙");
        add(list, 2682, "葡萄牙");
        add(list, 2721, "爱尔兰");
        return list;
    }

    private static void add(List<Entry> list, int id, String region) {
        list.add(new Entry(String.valueOf(id), region, id + ".master.brandmeister.network", BM_PORT));
    }

    public static File file(Context ctx) {
        return new File(ctx.getFilesDir(), "servers.csv");
    }

    public static List<Entry> load(Context ctx) {
        List<Entry> list = new ArrayList<Entry>();
        File f = file(ctx);
        if (f.exists()) {
            try {
                BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (line.length() == 0 || line.startsWith("#")) continue;
                    String[] p = line.split(",");
                    if (p.length < 4) continue;
                    if (p[0].trim().equalsIgnoreCase("id")) continue;
                    String host = p[3].trim();
                    if (host.length() == 0) continue;
                    int port = BM_PORT;
                    try { port = Integer.parseInt(p[2].trim()); } catch (Throwable ignored) { }
                    list.add(new Entry(p[0].trim(), p[1].trim(), host, port));
                }
                r.close();
            } catch (Throwable ignored) { }
        }
        if (list.isEmpty()) {
            list = defaults();
            save(ctx, list);
        }
        return list;
    }

    public static void save(Context ctx, List<Entry> list) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("id,region,port,host\n");
            for (Entry e : list) {
                sb.append(e.id).append(',').append(e.region).append(',')
                        .append(e.port).append(',').append(e.host).append('\n');
            }
            FileOutputStream out = new FileOutputStream(file(ctx));
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) { }
    }
}