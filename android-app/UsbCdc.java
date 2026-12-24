package com.bd7msl.mmdvmphone;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * 极简 CDC-ACM 串口驱动（只覆盖 MMDVM 板子常用的那一种）
 * 用批量端点收发，开流前先发 SET_LINE_CODING / SET_CONTROL_LINE_STATE。
 *
 * v1.24 修：
 *  - 候选设备按 CDC 接口类过滤。原来只判断「有没有批量收发端点」，
 *    手机插的 U 盘、鼠标、别的串口设备都会被列出来，选中后 claimInterface 失败，
 *    用户看到的是「授权成功但没有数据」
 *  - 开流前把 DTR/RTS 拉高（SET_CONTROL_LINE_STATE = 0x03），
 *    CP2102/CH340/STM32 VCP 这类桥不拉 DTR 就不开始出数据
 *  - SET_LINE_CODING 失败不再静默吞掉，写进日志由上层判断
 */
public final class UsbCdc {

    private final UsbDeviceConnection conn;
    private final UsbInterface itf;
    /** CDC 通信控制接口（class 0x02）；没有时为 null，退回用数据接口 */
    private final UsbInterface ctrlItf;
    private final UsbEndpoint epIn;
    private final UsbEndpoint epOut;
    private final int baud;
    private String lastError = "";

    /** CDC 通信控制接口类 */
    private static final int USB_CLASS_CDC = 0x02;
    /** CDC 数据接口类 */
    private static final int USB_CLASS_CDC_DATA = 0x0A;
    /** 常见的 USB-串口桥芯片厂商 VID（MMDVM_HS / 部分板子的直连 VCP） */
    private static final int[] KNOWN_VID = {
            0x0483, // STMicroelectronics (MMDVM_HS 常见)
            0x1EAF, // Leaflabs (maple / MMDVM)
            0x2341, // Arduino
            0x239A, // Adafruit
            0x10C4, // Silicon Labs CP210x
            0x1A86, // QinHeng CH340/CH9102
            0x067B, // Prolific PL2303
            0x0403, // FTDI
    };

    private UsbCdc(UsbDeviceConnection c, UsbInterface i, UsbInterface ctrl,
                   UsbEndpoint in, UsbEndpoint out, int baud) {
        this.conn = c; this.itf = i; this.ctrlItf = ctrl;
        this.epIn = in; this.epOut = out; this.baud = baud;
    }

    /** 控制请求要发到的接口编号：优先 CDC 通信控制接口 */
    private int ctrlIndex() {
        return ctrlItf != null ? ctrlItf.getId() : itf.getId();
    }

    public String lastError() { return lastError; }

    public static List<UsbDevice> candidates(Context ctx) {
        List<UsbDevice> out = new ArrayList<UsbDevice>();
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) return out;
        HashMap<String, UsbDevice> map = um.getDeviceList();
        for (UsbDevice d : map.values()) {
            if (isCdcDevice(d) && findPorts(d) != null) out.add(d);
        }
        return out;
    }

    /** CDC 类设备，或已知 USB-串口芯片。两者都不是就不当串口候选 */
    static boolean isCdcDevice(UsbDevice d) {
        if (d == null) return false;
        if (isKnownVid(d.getVendorId())) return true;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            int cls = d.getInterface(i).getInterfaceClass();
            if (cls == USB_CLASS_CDC || cls == USB_CLASS_CDC_DATA) return true;
        }
        return false;
    }

    private static boolean isKnownVid(int vid) {
        for (int v : KNOWN_VID) if (v == vid) return true;
        return false;
    }

    /**
     * 找一对批量收发端点。优先数据接口（class 0x0A）或带名称的串口，
     * 找不到才退回任意接口（有些定制板把端点直接放在 vendor 接口里）。
     */
    private static Object[] findPorts(UsbDevice d) {
        Object[] fallback = null;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface itf = d.getInterface(i);
            UsbEndpoint in = null, out = null;
            for (int e = 0; e < itf.getEndpointCount(); e++) {
                UsbEndpoint ep = itf.getEndpoint(e);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && in == null) in = ep;
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && out == null) out = ep;
            }
            if (in != null && out != null) {
                Object[] cand = new Object[]{itf, in, out};
                if (itf.getInterfaceClass() == USB_CLASS_CDC_DATA) return cand;
                if (fallback == null) fallback = cand;
            }
        }
        return fallback;
    }

    public static boolean hasPermission(Context ctx, UsbDevice d) {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        return um != null && um.hasPermission(d);
    }

    public static void requestPermission(Context ctx, UsbDevice d) {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) return;
        Intent i = new Intent("com.bd7msl.mmdvmphone.USB_PERMISSION");
        i.setPackage(ctx.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE);
        um.requestPermission(d, pi);
    }

    public static UsbDevice findByName(Context ctx, String name) {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) return null;
        UsbDevice d = um.getDeviceList().get(name);
        if (d != null) return d;
        // OTA/拔插后设备名可能变（同 VID/PID 换 instance），按 VID:PID 再找一次
        for (UsbDevice x : um.getDeviceList().values()) {
            if (describe(x).equals(name)) return x;
        }
        return null;
    }

    /** 下拉里显示的名字：名字 + 可选厂商名，方便多设备时区分 */
    public static String describe(UsbDevice d) {
        String n = d.getProductName();
        if (n == null || n.trim().length() == 0) n = d.getDeviceName();
        return String.format(java.util.Locale.US, "%s  (%04X:%04X)", n, d.getVendorId(), d.getProductId());
    }

    public static UsbCdc open(Context ctx, UsbDevice d, int baud) throws Exception {
        Object[] p = findPorts(d);
        if (p == null) throw new Exception("该设备没有可用的批量收发端点");

        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) throw new Exception("USB 服务不可用");
        if (!um.hasPermission(d)) throw new Exception("没有 USB 权限");

        UsbDeviceConnection c = um.openDevice(d);
        if (c == null) throw new Exception("openDevice 失败");

        UsbInterface itf = (UsbInterface) p[0];
        UsbEndpoint in = (UsbEndpoint) p[1];
        UsbEndpoint out = (UsbEndpoint) p[2];

        if (!c.claimInterface(itf, true)) {
            c.close();
            throw new Exception("claimInterface 失败（接口 " + itf.getId() + " 被系统占用了？）");
        }

        // CDC 的 SET_LINE_CODING / SET_CONTROL_LINE_STATE 必须发往「通信控制接口」(class 0x02)；
        // 发到数据接口 (0x0A) 上大多数桥片直接 STALL，DTR 也就一直没拉起来。
        UsbInterface ctrl = ctrlInterface(d, itf);
        if (ctrl != null) {
            try { c.claimInterface(ctrl, true); } catch (Throwable ignored) { }
        }

        UsbCdc r = new UsbCdc(c, itf, ctrl, in, out, baud);
        r.configure();
        return r;
    }

    /** 找 CDC 通信控制接口（class 0x02，排除数据接口自己） */
    private static UsbInterface ctrlInterface(UsbDevice d, UsbInterface data) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface itf = d.getInterface(i);
            if (itf.getId() == data.getId()) continue;
            if (itf.getInterfaceClass() == USB_CLASS_CDC) return itf;
        }
        return null;
    }

    /** CDC 的线路参数设置；非标准设备（厂商自定义）失败也只是记一笔，不阻断 */
    private void configure() {
        String err = "";
        int idx = ctrlIndex();
        // 115200 8N1
        byte[] line = new byte[]{
                (byte) (baud & 0xFF), (byte) ((baud >> 8) & 0xFF),
                (byte) ((baud >> 16) & 0xFF), (byte) ((baud >> 24) & 0xFF),
                0x00, 0x00, 0x08
        };
        try {
            int n = conn.controlTransfer(0x21, 0x20, 0, idx, line, line.length, 500);
            if (n < 0) err += "set_line_coding 失败;";
        } catch (Exception e) {
            err += "set_line_coding " + e.getMessage() + ";";
        }
        // DTR + RTS 拉高：CP2102 / CH340 / STM32 VCP 不拉 DTR 就收不到数据
        try {
            int n = conn.controlTransfer(0x21, 0x22, 0x03, idx, null, 0, 500);
            if (n < 0) err += "set_control_line_state 失败;";
        } catch (Exception e) {
            err += "set_control_line_state " + e.getMessage() + ";";
        }
        lastError = err;
    }

    /** 超时读，返回字节数，0 表示超时 */
    public int read(byte[] buf, int timeout) {
        try {
            return conn.bulkTransfer(epIn, buf, buf.length, timeout);
        } catch (Exception e) {
            return -1;
        }
    }

    public int write(byte[] buf, int len) {
        try {
            return conn.bulkTransfer(epOut, buf, len, 1000);
        } catch (Exception e) {
            return -1;
        }
    }

    public void close() {
        try { conn.controlTransfer(0x21, 0x22, 0x00, ctrlIndex(), null, 0, 200); } catch (Exception ignored) { }
        if (ctrlItf != null) {
            try { conn.releaseInterface(ctrlItf); } catch (Exception ignored) { }
        }
        try { conn.releaseInterface(itf); } catch (Exception ignored) { }
        try { conn.close(); } catch (Exception ignored) { }
    }
}