## v1.23（2026-12-07）

全量代码审查，修掉 19 处问题。没有新功能，只修错和打磨。

PC 面板：
- APRS 重连的线程与连接泄漏（代数机制）
- 通联摘要移出界面线程
- passcode 不再进日志
- 停止不再等网络写锁
- 实时通联记录改按字节跟读，不再漏行
- 版本号集中管理

手机端：
- USB 拔线后桥接线程不再满 CPU 空转
- APRS 停止后再启动不再双连接
- 通联摘要改单线程池
- `[Modem]` 段大小写兼容
- 连接阶段点停止不再留孤儿进程
- 日志批量投递
- 呼号库可重试
- ini 原子写入、CSV 引号感知

真机实测补的三处：经纬度 hint 冒充值、APRS 日志区被裁看不见、开始上传不勾选启用。

版本：PC 1.23 / APK versionCode 23。
## v1.22（2026-12-07）

修复通话声音时大时小、断续。

问题定性：不是音量被调低，是话音帧丢了。手机端只做数据转发，音量由板子调制电平（TXLevel/RXLevel=50）决定，
代码里没有任何自动降音量逻辑。日志里的 `lost audio for 363ms filling in`、
`network watchdog has expired … 56% packet loss` 就是丢帧证据，丢帧只能补静音。

改动（手机端）：
- HostService 启动时申请 PARTIAL_WAKE_LOCK + WIFI_MODE_FULL_HIGH_PERF，停止/销毁时释放
  （此前 Manifest 申请了 WAKE_LOCK 却从未使用，锁屏后 CPU 休眠会挂起桥接线程）
- bridge-up / bridge-down 抬到 THREAD_PRIORITY_URGENT_AUDIO
- 桥接缓冲 512 → 4096 字节
- 运行日志 250ms 合并刷新，只在日志页可见时 setText；此前每行全量重排三万字，主线程卡顿会拖住桥接
- versionCode 22 / versionName 1.22

PC 端：版本号同步到 1.22，本轮无功能改动。

已知限制（非代码问题）：
- 蓝牙与 2.4GHz Wi-Fi 共用天线，Wi-Fi 连 BM 时会有抖动，建议 5GHz 或 OTG USB 线接板
- 对端一直反馈声音偏小（非断续）时，把 [Modem] TXLevel 从 50 提到 70 左右## v1.21（2026-12-06）

新增 APRS-IS 上传，PC 与手机同步。

PC 面板：
- 导航新增「APRS」页：服务器/端口、呼号/Passcode（自动算）、纬度/经度、备注、间隔
- 位置来源可选「固定坐标」或「系统定位（GPS）」，取不到定位回退固定坐标并写日志
- 上线发位置包 + 状态包，按间隔重发；通联时发 `>RX 呼号 TG RF/NET`，同呼号 60 秒节流
- 通联摘要用界面显示呼号（数字 ID 先用呼号库换真呼号）
- 界面日志里 passcode 打码
- 版本号 1.21

手机端：
- 工具栏新增「APRS」按钮，设置页与 PC 对齐，含「取 GPS」一键填坐标
- 主界面工具栏下方显示 `APRS 已上传 · HH:mm:ss` 状态行
- 配置里勾了「启用」时，启动 5 秒后自动连接上传
- APRS 日志常驻可回看，登录包 passcode 打码
- 修 NetworkOnMainThreadException（通联包改子线程发送）
- 修 Talker Alias 分片导致呼号被截断（等 Received a/b 收全再发）
- Manifest 增加 ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION
- versionCode 21 / versionName 1.21## v1.20（2026-12-06）

界面改版，功能不变：最近通联左右双栏 + 运行日志常驻。

PC 面板：
- 右侧改成「通联记录 → 最近通联（双栏）→ 运行日志」三段
- 最近通联左栏「上一条」、右栏「最近」，新呼号进来时旧记录整组挪到左边；右栏继续跟 GPS / Talker Alias 刷新
- 运行日志常驻在卡片里实时滚动，头部「放大」进二级大日志窗口
- 通联记录表高度 300 → 226，把空间让给常驻日志
- 版本号 1.20

手机端：
- 同样改成左右双栏（左 18sp 摘要、右 24sp 完整信息），城市名限两行省略
- 「运行日志」卡常驻，头部「放大 / 复制 / 清屏」
- versionCode 20 / versionName 1.20## v1.19（2026-12-06）

排查「换了台手机提示配置出错」的结果，两端都补上防呆：

PC 面板：
- 收到 Login to the master has failed 时状态栏变红「BM 登录被拒」，并弹一次提示：先查 DMR ID 位数，再查密码
- 版本号 1.19

手机端：
- 蓝牙设备列表顺序固定（MMDVM 热点板优先，其余按名字），刷新后按地址还原选中项，修掉「显示 MMDVM 实际连到别的设备」
- 配置页 DMR ID 加说明：照抄 Brandmeister 自助页，位数必须一致；保存时只收数字、5–10 位
- 主机日志出现 Login to the master has failed 时，状态栏红字「BM 登录被拒：检查 DMR ID 和密码」并写一条提示
- versionCode 19 / versionName 1.19

背景：这台新手机（Xiaomi 23049RAD8C / Android 14）实际是两件事叠加——配置里 DMR ID 少了一位（46129800 而不是 461298000），以及换机后蓝牙配对记录失效；改完 ID、重配一次蓝牙即恢复正常。## v1.18（2026-12-06）

PC 面板：
- 「运行日志」收进卡片右上角的「日志」按钮，点开是独立窗口（复制全部 / 清空）
- 原日志位置改成「最近通联」：呼号大字、DMR ID、城市/州/国家、GPS 位置与名字、目标 / 来源 / 时间
- 新增 ids-detail.dat（31.9 万条含城市），呼号库下载时一起生成；完整包已附带

手机端：
- 主界面日志改为「日志」按钮弹窗，原位置显示最近通联卡片
- 内置 ids-detail.dat（首次启动解压到应用目录），装完即可显示城市
- DataTools.updateIds 同时生成 DMRIds.dat 与 ids-detail.dat
- versionCode 18 / versionName 1.18
## v1.17（2026-12-06）

PC 面板：
- 仪表盘「实时活动」重做：接收 / 发射 从闪烁圆点改成常驻状态块
- 修掉两个问题：接收灯原来每 2 秒被强行熄一次（闪一下就没），发射灯则从来没有代码点亮
- 通话中整块变绿 / 变红并显示已持续秒数，结束行到达即回落；watchdog 与 8 秒超时双兜底
- 判据：射频语音头 = 接收，网络语音头 / late entry = 发射

手机端：
- 启动/停止/配置 下方新增「接收 / 发射」状态块，规则与 PC 一致
- 横屏放在左栏与日志并排，竖屏在按钮下方；旋转后状态与计时保留
- versionCode 17 / versionName 1.17
## v1.16（2026-12-06）

PC 面板：
- 通联记录字号放大：正文 11pt、表头 10pt、表头高 40、行高 34，呼号列加粗
- 左下角「接收 / 发射」改为白色加粗 11pt，指示灯 14px → 16px

手机端：
- BM 服务器弹窗补齐 PC 的服务器维护能力：新增「更新列表」「添加服务器」两枚按钮，与「检测在线 / 恢复默认」分两排
- 「更新列表」从发布页拉 servers.csv，按域名合并，提示新增 / 改动台数
- 「添加服务器」表单：编号、区域、地址、端口（1–65535 校验），区域留空则记为「自建」
- 长按列表项弹出「填入配置 / 编辑这台 / 删除这台」，删除带确认且不影响当前主服务器
## v1.15（2026-12-06）

手机端：
- 横屏布局重做：左列控件可上下滑动，右侧日志占满高度，横屏不再「信息显示不全」
- 横竖屏旋转后界面按方向重建，日志与状态保留，不再出现竖屏套用横屏布局
- 「重配蓝牙」加确认弹窗，防止误触解绑配对

PC 面板：无改动，仍为 v1.14。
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
## 4. 安卓端改为「手机主机」（v1.2 → v1.5）

目录：`android-app/`

早期版本只做串口→TCP 桥（`MMDVM蓝牙桥.apk`），协议交给 BlueDV。v1.2 起改为把 MMDVMHost 交叉编译进 APK，手机自己就是主机：

- `HostCore.java`：把 MMDVMHost（arm64 交叉编译，`libmmdvmhost.so`）当可执行文件拉起；用 pty 给它提供虚拟串口，Host 侧 `[Modem] Port` 运行时改写成 `/dev/pts/N`，协议走 `uart`
- `jni/ptymux.c`：`posix_openpt` + `grantpt` + `unlockpt` + `ptsname`，桥接蓝牙 SPP 与 pty
- `UsbCdc.java`：直连 CH340/CP210x/FTDI 的 `/dev/bus/usb/...`，走 USB 时无需蓝牙
- `BmServers.java`（v1.5）：内置 28 台 Brandmeister 主服务器，支持筛选、只看在线、TCP 62031 探测、恢复默认，点行直接改写 ini 的 `[DMR Network] Address`
- `DataTools.java`（v1.5）：下载 `database.radioid.net/static/user.csv` 并裁剪成 `DMRIds.dat`（实测 319,240 条 / 6 MB，与 PC 端条数一致）
- `HostCore.connectSpp()`（v1.5 加固）：标准 SPP / 不加密 SPP / 反射通道 1 / 反射通道 1 不加密 四种方式依次尝试，失败即关闭 socket，整体重试 3 轮，避免失败连接占住资源导致后续一律连不上

### 关键补丁：`SerialController.cpp` 的 RTS 降级

`source/MMDVM-Host-20200630/MMDVMHost/SerialController.cpp::setRaw()`

打开串口后若 `m_assertRTS` 为真，代码会对设备 `ioctl(TIOCMGET)` 读调制解调器控制线。pty 没有这些线，ioctl 必失败，原逻辑 `close(); return false;` 直接让 Host 退出（日志 `E: Cannot get the control attributes for /dev/pts/0`，exitCode=1）。

改为：`TIOCMGET` / `TIOCMSET` 失败时只 `LogWarning(... ignoring)` 并继续。**仅改 POSIX 分支，Windows 分支未动**，PC 端 exe 行为不变。备份：`SerialController.cpp.bak-rts`。

### 真机验收（Pixel 8 / Android 17 / arm64-v8a）

- 主机日志：`MMDVM protocol version: 1, description: MMDVM_HS_Dual_Hat-v1.5.2 ... GitID #89daa20` → `is running` → `DMR, Logged into the master successfully` → `received network voice header from 4610604 to TG 46020`
- BM 服务器：28 条列表正常，检测结果「在线 0/28，多数主机可达、少数超时」，与 PC 面板结论一致；点行填入把 ini 从 `43.129.83.124` 改到 `4602.master.brandmeister.network` 生效
- 呼号库：下载完成「319240 条，6 MB」

## 5. v1.6：一键重配蓝牙

实测发现蓝牙连不上（`IOException read failed, socket might closed or timeout, read ret: -1`）不是代码问题：热点板断电重启后，手机里那条 BR/EDR 配对记录会失效，四种 RFCOMM 建链方式都会被板子直接关掉。手动到系统设置里「清除配对 + 重新配对（PIN 1234）」即恢复。

为此加了一个按钮：

- **重配蓝牙**（主界面第三行）：`HostCore.repairBond()` 用反射调 `BluetoothDevice.removeBond()` 解绑，2 秒后调公开 API `createBond()` 重新发起配对，系统弹 PIN 框输入即可
- Android 12+ 的 `removeBond` 是隐藏 API，普通应用大概率被拒（SecurityException / 返回 false）；此时自动回落到打开系统蓝牙设置页，按提示手动清除再配对
- 启动日志里一旦出现 `read failed`，状态栏会直接提示「配对可能失效 → 点重配蓝牙」，并在日志里追一行说明

## 6. v1.7：去掉自带呼号与密码（重要）

历史问题：v1.1 ～ v1.6 的 APK 里打包的 `assets/MMDVM.ini` 带着真实呼号、DMR ID 和 Brandmeister 密码，随 Release 公开下载过。v1.7 起全部清除：

- `assets/MMDVM.ini` 改为占位值：`Callsign=N0CALL`、`Id=1234567`、`Password=`，服务器地址用公共的 `4602.master.brandmeister.network`
- 新增启动校验 `iniReady()`：呼号 / DMR ID / 密码任一为占位值或空时，不启动主机，直接弹「先填自己的参数 → 去配置」
- v1.1 ～ v1.6 的 Release 与 tag 已全部删除（GitHub 上不再提供下载）

**仍然要做的事**：旧 APK 已经被下载过，密码视为已泄漏，请到 Brandmeister 自助页 (https://brandmeister.network) 修改该热点的密码。git 历史里仍留有旧 ini 内容，如需要可做历史重写。

## 7. v1.8：手机端「基本设置」表单

- 「配置」按钮改为表单：呼号、DMR ID、服务器密码、主服务器、端口、发射/接收频率（MHz 自动换算 Hz）
- 字段带遮罩与提示文案，保存后状态栏回显「已保存：呼号 X / ID X」，无需手动编辑 ini；原 ini 编辑器改从「高级」进入
- 保存校验：呼号 <3 位 / DMR ID <4 位 / 密码空 → 拒绝保存并提示缺哪一项
- 蓝牙建链日志修正：只在真正连上后打印，并标明走的是哪条通道（之前会把最后一次失败原因误写成"已建立"）
- PC 面板 `panel/Panel.cs` 本就有独立输入框（呼号 / DMR ID / 频率 / 主服务器 / 端口 / 密码 + 保存并重启），本次未改动，随版本一起重新打包 exe
