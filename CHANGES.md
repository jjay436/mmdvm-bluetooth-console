# 改动清单

## v1.2（2026-12-05）

### PC 面板 `panel/`

- 新增「服务器与数据」页：内置 28 条 BM 主服务器（`<ID>.master.brandmeister.network:62031`），支持关键字筛选、只看在线、并发 TCP 探测、一键填入配置；列表存 `servers.csv` 可手改，也能恢复默认。
- 新增 BM 数据卡：一键下载 `database.radioid.net/static/user.csv`，裁成 `RADIO_ID,CALLSIGN,FIRST_NAME` 覆盖 `DMRIds.dat`（实测 319,240 条），先写临时文件再替换。
- 配置页新增「自动识别串口」：读注册表 `HKLM\SYSTEM\CurrentControlSet\Enum\BTHENUM`，按蓝牙设备名匹配 MMDVM 的 MAC，再找对应 SPP 端口的 `PortName`，不占用端口即可识别。
- 修复：下载呼号库时报「未能创建 SSL/TLS 安全通道」（未指定 TLS 1.2）。
- 修复：`build.ps1` 的 `/r"..."` 引号写法导致 `CS2007`。

### 手机端 `android-app/`

- 新增「自动识别」按钮：蓝牙模式按设备名匹配 MMDVM，USB 模式按 VID 识别 CH340 / CP210x / FTDI / PL2303。
- 修复深色背景文字看不清：应用改用 `Theme.Material.NoActionBar` 深色主题，下拉框和下拉菜单用自定义适配器显式指定颜色，配置弹窗输入框改深底浅字。
- 版本 1.2 / versionCode 2。

---
基线：`g4klx/MMDVMHost` 提交 `d0fa27bfd1d5331a06fc71d0f67369eb97baac95`（Version.h = 20200630）。

## 1. 显示子系统告警修复（源码补丁）

文件：`source/MMDVM-Host-20200630/MMDVMHost/Display.cpp`
函数：`CDisplay* CDisplay::createDisplay(const CConf& conf)`

原逻辑在类型匹配失败时无条件告警，导致配置 `Display=None` 时启动日志必然出现：

```
W: ... No valid display found, disabling
```

改为仅在配置了非空且非 `None` 的无效类型时才告警：

```cpp
if (type != "None" && !type.empty())
  LogWarning("No valid display found, disabling");
```

原文件备份保留在同一目录：`Display.cpp.orig`。

## 2. 新增图形控制台（独立程序，不改主程序）

目录：`panel/`

- `Panel.cs`：单文件 WinForms 程序，深色界面，左侧状态卡 + 右侧通联记录与日志 + 配置页
- 通过重定向 stdout 读取主程序输出并解析通联；若检测到外部启动的实例，改为增量读取 `MMDVM-<日期>.log`
- 串口下拉框扫描真实串口；保存配置时对 COM10 以上自动补 `\\.\` 前缀，并以 UTF-8 无 BOM 写出
- `build.ps1`：直接调用 VS Build Tools 自带的 Roslyn `csc.exe` 编译，无需 .NET SDK

## 3. 运行配置调整（非源码）

`MMDVM.ini` 相对出厂模板的改动，仅作说明：

- `[Modem] Port=\\.\COM12`（蓝牙 SPP 串口，必须带 `\\.\` 前缀）
- `Display=None`
- `# RSSIMappingFile=RSSI.dat` 注释掉，避免 `Cannot open the RSSI data file`
- `[DMR Id Lookup] File=DMRIds.dat`，`Time=24`

仓库内的 `MMDVM.ini.example` 已对呼号、DMR ID、服务器地址与密码脱敏。