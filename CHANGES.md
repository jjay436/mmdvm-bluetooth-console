# 改动清单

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