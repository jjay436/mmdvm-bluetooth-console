package com.bd7msl.mmdvmphone;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.HashMap;

/**
 * 呼号库详情查询：呼号 / DMR ID → 姓名、城市、州、国家。
 * 数据来源是 DataTools.updateIds 生成的 ids-detail.dat（id|call|first|city|state|country）。
 * 只保留一份行数据，用两个索引表指向行号，避免 30 万条各自建对象。
 */
public final class IdsLookup {

    public static final String FILE = "ids-detail.dat";

    private static String[] rows = new String[0];
    private static final HashMap<String, Integer> byCall = new HashMap<String, Integer>();
    private static final HashMap<String, Integer> byId = new HashMap<String, Integer>();
    private static boolean loaded = false;
    /** 已经尝试过加载（不管成功与否）。避免文件缺失时每次语音头都去读一遍 16 MB */
    private static boolean tried = false;

    private IdsLookup() { }

    public static synchronized boolean isLoaded() {
        return loaded;
    }

    public static synchronized int size() {
        return rows.length;
    }

    /** 载入 ids-detail.dat，重复调用只做一次 */
    public static synchronized void load(File dir) {
        if (tried) return;
        tried = true;
        File f = new File(dir, FILE);
        if (!f.exists()) return;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"), 1 << 16);
            String line;
            java.util.ArrayList<String> tmp = new java.util.ArrayList<String>(400000);
            while ((line = r.readLine()) != null) {
                if (line.length() < 3) continue;
                int p1 = line.indexOf('|');
                if (p1 <= 0) continue;
                int i = tmp.size();
                tmp.add(line);
                String id = line.substring(0, p1);
                byId.put(id, i);
                int p2 = line.indexOf('|', p1 + 1);
                String call = p2 > 0 ? line.substring(p1 + 1, p2) : line.substring(p1 + 1);
                if (call.length() > 0) byCall.put(call.toUpperCase(), i);
            }
            rows = tmp.toArray(new String[tmp.size()]);
            loaded = true;
        } catch (Throwable t) {
            // 文件损坏时保持 loaded=false，用户可以点「呼号库」重新下载
            loaded = false;
        } finally {
            try { if (r != null) r.close(); } catch (Throwable ignored) { }
        }
    }

    /** 库更新后重新载入 */
    public static synchronized void reload(File dir) {
        rows = new String[0];
        byCall.clear();
        byId.clear();
        loaded = false;
        tried = false;
        load(dir);
    }

    public static synchronized String[] find(String key) {
        if (key == null) return null;
        String k = key.trim();
        if (k.length() == 0) return null;
        Integer i = byCall.get(k.toUpperCase());
        if (i == null) i = byId.get(k);
        if (i == null || i < 0 || i >= rows.length) return null;
        return rows[i].split("\\|", -1);
    }

    /** 组合出「城市, 州, 国家」 */
    public static String where(String[] f) {
        if (f == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 3; i <= 5; i++) {
            if (i < f.length && f[i].length() > 0) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(f[i]);
            }
        }
        return sb.toString();
    }

    public static String pick(String[] f, int idx) {
        if (f == null || idx >= f.length) return "";
        return f[idx];
    }
}