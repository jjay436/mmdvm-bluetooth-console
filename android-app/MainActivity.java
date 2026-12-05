package com.bd7msl.bt2tcp;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * MMDVM 蓝牙桥：把蓝牙 SPP 串口桥接为本地 TCP，
 * BlueDV / DroidStar 用 127.0.0.1:<端口> 连接即可。
 */
public class MainActivity extends Activity {

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int REQ_BT = 1001;

    private TextView tvStatus;
    private TextView tvLog;
    private Spinner spDevice;
    private EditText etPort;

    private final ArrayList<BluetoothDevice> devices = new ArrayList<BluetoothDevice>();
    private ArrayAdapter<String> deviceAdapter;

    private volatile boolean running = false;
    private BluetoothSocket btSocket;
    private ServerSocket serverSocket;
    private Thread bridgeThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        requestBtPermission();
        fillDevices();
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
        title.setText("MMDVM 蓝牙桥");
        title.setTextColor(Color.parseColor("#4FC3F7"));
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("蓝牙串口转本地 TCP，让 BlueDV / DroidStar 通过蓝牙连热点板");
        sub.setTextColor(Color.parseColor("#8899AA"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(2), 0, dp(10));
        root.addView(sub);

        tvStatus = new TextView(this);
        tvStatus.setText("未连接");
        tvStatus.setTextColor(Color.parseColor("#FFB74D"));
        tvStatus.setTextSize(14);
        tvStatus.setPadding(0, 0, 0, dp(8));
        root.addView(tvStatus);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        spDevice = new Spinner(this);
        spDevice.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        deviceAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<String>());
        spDevice.setAdapter(deviceAdapter);
        row1.addView(spDevice);

        Button btnRefresh = makeButton("刷新");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                fillDevices();
            }
        });
        row1.addView(btnRefresh);
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.setPadding(0, dp(8), 0, dp(8));

        TextView lbl = new TextView(this);
        lbl.setText("本地端口");
        lbl.setTextColor(Color.parseColor("#CFD8DC"));
        lbl.setPadding(0, 0, dp(8), 0);
        row2.addView(lbl);

        etPort = new EditText(this);
        etPort.setText("2000");
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPort.setTextColor(Color.WHITE);
        etPort.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(etPort);
        root.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);

        Button btnStart = makeButton("启动桥接");
        btnStart.setTextColor(Color.parseColor("#66BB6A"));
        btnStart.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnStart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startBridge();
            }
        });
        row3.addView(btnStart);

        Button btnStop = makeButton("停止");
        btnStop.setTextColor(Color.parseColor("#EF5350"));
        btnStop.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopBridge();
            }
        });
        row3.addView(btnStop);
        root.addView(row3);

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
        tip.setText("提示：先在系统蓝牙里配对热点板；保持本 App 在前台；BlueDV 选 TCP，地址 127.0.0.1，端口同上。");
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

    private void log(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                String stamp = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                String t = tvLog.getText().toString();
                if (t.length() > 20000) t = t.substring(0, 20000);
                tvLog.setText(stamp + "  " + msg + "\n" + t);
            }
        });
    }

    private void setStatus(final String msg, final String color) {
        runOnUiThread(new Runnable() {
            public void run() {
                tvStatus.setText(msg);
                tvStatus.setTextColor(Color.parseColor(color));
            }
        });
    }

    private boolean hasBtPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestBtPermission() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBtPermission()) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}, REQ_BT);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT) {
            if (hasBtPermission()) {
                fillDevices();
            } else {
                log("没有蓝牙权限，无法访问已配对设备");
            }
        }
    }

    private void fillDevices() {
        deviceAdapter.clear();
        devices.clear();
        if (!hasBtPermission()) {
            deviceAdapter.add("（需要蓝牙权限）");
            requestBtPermission();
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            deviceAdapter.add("（本机无蓝牙）");
            return;
        }
        if (!adapter.isEnabled()) {
            deviceAdapter.add("（蓝牙未打开）");
            return;
        }
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null || bonded.isEmpty()) {
            deviceAdapter.add("（没有已配对设备）");
            return;
        }
        for (BluetoothDevice d : bonded) {
            devices.add(d);
            String name = d.getName();
            deviceAdapter.add((name == null ? "未知设备" : name) + "  " + d.getAddress());
        }
        log("找到 " + devices.size() + " 个已配对设备");
    }

    private void startBridge() {
        if (running) {
            log("已经在运行");
            return;
        }
        int idx = spDevice.getSelectedItemPosition();
        if (idx < 0 || idx >= devices.size()) {
            log("请先选择一个已配对的热点板");
            return;
        }
        final BluetoothDevice dev = devices.get(idx);
        final int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
        } catch (Exception e) {
            log("端口号不对");
            return;
        }
        running = true;
        setStatus("正在连接 " + dev.getAddress() + " …", "#FFB74D");
        log("连接蓝牙 " + dev.getAddress());

        bridgeThread = new Thread(new Runnable() {
            public void run() {
                try {
                    BluetoothSocket sock;
                    try {
                        sock = dev.createRfcommSocketToServiceRecord(SPP_UUID);
                        sock.connect();
                    } catch (Exception first) {
                        log("标准通道失败，尝试反射通道 1");
                        java.lang.reflect.Method m = dev.getClass().getMethod("createRfcommSocket", int.class);
                        sock = (BluetoothSocket) m.invoke(dev, Integer.valueOf(1));
                        sock.connect();
                    }
                    btSocket = sock;
                    log("蓝牙已连接");
                    setStatus("蓝牙已连接，等待 BlueDV 接入…", "#66BB6A");

                    ServerSocket ss = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"));
                    serverSocket = ss;
                    log("本地 TCP 已监听 127.0.0.1:" + port);

                    while (running) {
                        Socket client = ss.accept();
                        log("BlueDV 已接入");
                        setStatus("已桥接：蓝牙 ↔ 127.0.0.1:" + port, "#66BB6A");
                        pumpBoth(client);
                    }
                } catch (Exception e) {
                    if (running) {
                        log("出错：" + e.getClass().getSimpleName() + " " + e.getMessage());
                        setStatus("连接失败", "#EF5350");
                    }
                } finally {
                    closeQuietly();
                    if (running) {
                        running = false;
                        setStatus("已停止", "#FFB74D");
                    }
                }
            }
        }, "bt-bridge");
        bridgeThread.start();
    }

    private void pumpBoth(final Socket client) {
        Thread up = new Thread(new Runnable() {
            public void run() {
                try {
                    InputStream in = btSocket.getInputStream();
                    OutputStream out = client.getOutputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while (running && (n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        out.flush();
                    }
                } catch (Exception e) {
                    log("蓝牙到 TCP 结束：" + e.getMessage());
                }
            }
        });
        Thread down = new Thread(new Runnable() {
            public void run() {
                try {
                    InputStream in = client.getInputStream();
                    OutputStream out = btSocket.getOutputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while (running && (n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        out.flush();
                    }
                } catch (Exception e) {
                    log("TCP 到蓝牙结束：" + e.getMessage());
                }
            }
        });
        up.start();
        down.start();
    }

    private void stopBridge() {
        log("正在停止…");
        running = false;
        closeQuietly();
        setStatus("已停止", "#FFB74D");
    }

    private void closeQuietly() {
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (btSocket != null) btSocket.close(); } catch (Exception ignored) { }
        serverSocket = null;
        btSocket = null;
    }

    @Override
    protected void onDestroy() {
        running = false;
        closeQuietly();
        super.onDestroy();
    }
}