package com.bd7msl.mmdvmphone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * MMDVM 手机主机 —— 在手机上直接运行 MMDVMHost，
 * 通过蓝牙 SPP 或 USB OTG 接 MMDVM 热点板。
 */
public class MainActivity extends Activity implements HostCore.Sink {

    private static final int REQ_BT = 1001;

    private TextView tvStatus;
    private TextView tvLog;
    private Spinner spMode;
    private Spinner spDevice;
    private Button btnStart;
    private Button btnStop;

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
        setContentView(buildUi());

        HostCore.addSink(this);
        String h = HostCore.history();
        if (h.length() > 0) tvLog.setText(h);

        if (HostCore.isRunning()) {
            setStatus("运行中", "#66BB6A");
        }

        requestBtPermission();
        refreshDevices();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#12161C"));
        root.setPadding(dp(14), dp(14), dp(14), dp(10));

        TextView title = new TextView(this);
        title.setText("MMDVM 手机主机");
        title.setTextColor(Color.parseColor("#4FC3F7"));
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机本地跑 MMDVMHost，蓝牙或 USB 接热点板，WiFi 连 DMR 网络");
        sub.setTextColor(Color.parseColor("#8899AA"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(2), 0, dp(10));
        root.addView(sub);

        tvStatus = new TextView(this);
        tvStatus.setText("空闲");
        tvStatus.setTextColor(Color.parseColor("#FFB74D"));
        tvStatus.setTextSize(14);
        tvStatus.setPadding(0, 0, 0, dp(8));
        root.addView(tvStatus);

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
        root.addView(rowMode);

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
        root.addView(rowDev);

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
            public void onClick(View v) { editConfig(); }
        });
        rowBtn.addView(btnCfg);
        root.addView(rowBtn);

        // 日志工具行
        LinearLayout rowLog = new LinearLayout(this);
        rowLog.setOrientation(LinearLayout.HORIZONTAL);
        rowLog.setPadding(0, dp(10), 0, 0);

        Button btnCopy = makeButton("复制日志");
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
        rowLog.addView(btnCopy);

        Button btnClear = makeButton("清屏");
        btnClear.setTextSize(12);
        btnClear.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f));
        btnClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { tvLog.setText(""); }
        });
        rowLog.addView(btnClear);
        root.addView(rowLog);

        // 日志
        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams lpSv = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lpSv.topMargin = dp(10);
        sv.setLayoutParams(lpSv);
        sv.setBackgroundColor(Color.parseColor("#0B0F14"));

        tvLog = new TextView(this);
        tvLog.setTextSize(11);
        tvLog.setTextColor(Color.parseColor("#9CCC65"));
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setPadding(dp(8), dp(8), dp(8), dp(8));
        tvLog.setMovementMethod(new ScrollingMovementMethod());
        sv.addView(tvLog);
        root.addView(sv);

        TextView tip = new TextView(this);
        tip.setText("提示：点「自动识别」会自动挑出 MMDVM 设备（蓝牙按名字匹配，USB 认 CH340/CP210x/FTDI 芯片）。蓝牙模式先在系统里配对热点板；USB 模式用 OTG 线接板子并允许授权。运行中可直接锁屏，通知栏可停止。");
        tip.setTextColor(Color.parseColor("#78909C"));
        tip.setTextSize(11);
        tip.setPadding(0, dp(8), 0, 0);
        root.addView(tip);

        return root;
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

    // ---------- 权限 ----------

    private boolean hasBtPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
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
            for (android.bluetooth.BluetoothDevice d : bonded) {
                String name;
                try { name = d.getName(); } catch (Throwable t) { name = "未知设备"; }
                deviceAdapter.add((name == null ? "未知设备" : name) + "  " + d.getAddress());
                deviceKeys.add(d.getAddress());
            }
        } else if (mode == 1) {
            List<UsbDevice> list = UsbCdc.candidates(this);
            if (list.isEmpty()) { deviceAdapter.add("（没找到 USB 串口设备，插上 OTG 再刷新）"); return; }
            for (UsbDevice d : list) {
                deviceAdapter.add(d.getProductName() + "  " + d.getDeviceName());
                deviceKeys.add(d.getDeviceName());
            }
        } else {
            deviceAdapter.add("（不使用硬件）");
            deviceKeys.add("");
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

    private void doStart() {
        if (HostCore.isRunning()) {
            appendLog("已经在运行了");
            return;
        }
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

    // ---------- 配置编辑 ----------

    private File iniFile() {
        return new File(getFilesDir(), "MMDVM.ini");
    }

    private void ensureIni() {
        File f = iniFile();
        if (f.exists()) return;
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

    // ---------- HostCore.Sink ----------

    @Override
    public void onLog(final String line) {
        runOnUiThread(new Runnable() {
            public void run() { appendLog(line); }
        });
    }

    @Override
    public void onStatus(final String text, final boolean isRunning) {
        runOnUiThread(new Runnable() {
            public void run() { setStatus(text, isRunning ? "#66BB6A" : "#FFB74D"); }
        });
    }

    private void appendLog(String line) {
        String t = tvLog.getText().toString();
        t = line + "\n" + t;
        if (t.length() > 30000) t = t.substring(0, 30000);
        tvLog.setText(t);
    }

    private void setStatus(String text, String color) {
        tvStatus.setText(text);
        tvStatus.setTextColor(Color.parseColor(color));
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
    }

    @Override
    protected void onPause() {
        try { unregisterReceiver(usbReceiver); } catch (Throwable ignored) { }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        HostCore.removeSink(this);
        super.onDestroy();
    }
}