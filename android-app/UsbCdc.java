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
 */
public final class UsbCdc {

    private final UsbDeviceConnection conn;
    private final UsbInterface itf;
    private final UsbEndpoint epIn;
    private final UsbEndpoint epOut;
    private final int baud;

    private UsbCdc(UsbDeviceConnection c, UsbInterface i, UsbEndpoint in, UsbEndpoint out, int baud) {
        this.conn = c; this.itf = i; this.epIn = in; this.epOut = out; this.baud = baud;
    }

    public static List<UsbDevice> candidates(Context ctx) {
        List<UsbDevice> out = new ArrayList<UsbDevice>();
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) return out;
        HashMap<String, UsbDevice> map = um.getDeviceList();
        for (UsbDevice d : map.values()) {
            if (findPorts(d) != null) out.add(d);
        }
        return out;
    }

    private static Object[] findPorts(UsbDevice d) {
        // 优先挑带批量收发端点的接口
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
                return new Object[]{itf, in, out};
            }
        }
        return null;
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
        return um.getDeviceList().get(name);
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

        try { c.claimInterface(itf, true); } catch (Exception ignored) { }

        // 115200 8N1
        byte[] line = new byte[]{
                (byte) (baud & 0xFF), (byte) ((baud >> 8) & 0xFF),
                (byte) ((baud >> 16) & 0xFF), (byte) ((baud >> 24) & 0xFF),
                0x00, 0x00, 0x08
        };
        c.controlTransfer(0x21, 0x20, 0, itf.getId(), line, line.length, 500);
        c.controlTransfer(0x21, 0x22, 0x03, itf.getId(), null, 0, 500);

        return new UsbCdc(c, itf, in, out, baud);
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
        try { conn.releaseInterface(itf); } catch (Exception ignored) { }
        try { conn.close(); } catch (Exception ignored) { }
    }
}