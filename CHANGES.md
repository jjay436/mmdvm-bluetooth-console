### 收发指示灯改为「结束行驱动」，修 8 秒腰斩（2026-12-25 追加，仍是 1.24）

真机复现：一段 21 秒的语音，指示灯亮 8 秒就自己跳回「空闲」。原因是原来拿「8 秒没有新事件」
当超时，而 MMDVMHost 一段话只在开头打一条 `voice header`，中途不再打任何行（`DisplayLevel=2`
下没有逐帧日志），于是长话必然被掐断。

- 手机 `trackActivity()`：改成事件驱动。起 = `received RF voice header` / `received RF late entry`
  （接收）、`received network voice header` / `received network late entry`（发射）；
  止 = `RF/network end of voice transmission`、`RF voice transmission lost`、
  `network watchdog has expired`、`RF/network user has timed out`、`ended RF/network data transmission`。
  MMDVMHost 每条终止路径都会打日志，所以结束信号一定来
- 超时只当兜底（丢行时才用）：`actTick` 里 8 秒 → 30 秒
- PC 面板同一套口径：`HandleLine()` 补 `received RF late entry` 与各类终止行，`Tick()` 8 秒 → 35 秒
- 顺带修两个连带回归：
  ① 材质模式下换配色，壁纸层不换图 —— 界面换了色、背景还是上一套，新增 `wpView` 字段 +
  `loadWallpaper()`，`switchPalette()` 里同步换图；
  ② `onConfigurationChanged()`（悬浮小窗 / 分屏 / 转屏重建界面）没有重新刷状态栏图标明暗，
  切回浅色主题时状态栏文字会看不住，补 `applySystemBars()`

再补三个「换配色/换材质」连带问题：

- `mapColor()` 原来靠整数相等认色，材质模式下「面」都带半透明 alpha，永远对不上 →
  换配色时卡片底仍是上一套色。改成先 `roleOf()` 归槽再换，alpha 位原样保留
- 「关于」页卡片标题还有一处直接写 `0xFF8B98A8` 没走 `c()`，浅色主题下灰得看不见，改为令牌
- 在配置对话框里点材质，原实现直接 dismiss + 重建，改到一半的输入全丢。改成重建后自动
  再打开配置对话框（字段按已保存值重填）
- 真机验证：抓到 16:24 网络语音时「发射 0.9 秒」红卡正常点亮、结束行到即回落空闲

再补两个：材质模式下弹窗底色发脏、换配色弹窗不跟着换

- 材质（玻璃 / 亚克力 / 全玻璃）模式下，配置对话框的「面」和 `showDark()` 设的窗体底都带 alpha，
  半透明层透出底下深色主界面，看着发脏、底部按钮浮在提示文字上。新增静态开关 `opaqueSurf`：
  `c()` 在它打开时不加 alpha；`openBasicConfig()` 建 UI 期间置 true、建完还原；
  `showDark()` 进函数先置 true（弹窗底与按钮条必须实底），`finally` 段还原
- 换配色时对话框内的色点行 / 材质行 / 文字不跟着换：chip 的描边与底色画在 `GradientDrawable` 里，
  `retint()` 只改 View 背景色改不到描边，会出现「文字换了、描边还是上一套」。改成与材质同一口径：
  点色点后重建主界面再把配置对话框重新打开（字段按已保存值重填），整块按新配色重画
- 清掉排查色点点击时留下的 `PALDBG` / `ACTDBG` 打点，正式包里不再带 `android.util.Log.i`
- 真机验证：日落（浅色）配置弹窗整块米黄实底、9 色点一行 + 材质四格一行、呼号→接收频率全在一屏、
  底部「高级 / 取消 / 保存」正常；切「樱花」再切回「石墨」对话框即时换色并弹出「界面配色已换成…」
### 「关于」页加支持本项目 + 赞助商位（2026-12-25 追加，仍是 1.24）

变现只做「自愿打赏 + 静态赞助位」，不接任何广告 SDK —— 主界面一行没动，也没有新增网络权限用途。

- 手机端 `MainActivity.openAbout()` 从「一整段文字 + 三个系统按钮」改成四张卡：版本 / 支持本项目 /
  赞助商 / 版本与仓库；配色与主界面同一套（底 `0E1116`、卡 `161B22`、边框 `28303B`、强调 `4FC3F7`）
- 赞赏码走本地资源 `assets/qr_donate.png`（186 KB），点「微信赞赏码」弹出 232dp 二维码，微信扫或长按识别；
  不联网、不埋点
- 赞助商名单读 `docs/sponsors.json`（raw.githubusercontent），拉不到就用包内 `assets/sponsors.json`，
  最多显示 3 家；换人 / 加减只改这一个文件，不用重新发版
- 爱发电地址留了常量 `AFDIAN_URL`（现为空）；填上就自动多出「爱发电 · 月度赞助 / 单次」主按钮，
  空着就只显示赞赏码，不出现灰按钮
- PC 面板「关于 / 更新」页贴底加了「支持本项目」窄卡（说明一行 + 「查看赞赏码」），赞赏码以
  `/resource:qr_donate.png` 内嵌进 exe，仍是单文件；赞助商同样读 `docs/sponsors.json`
- 顺手把 PC 关于页正文压紧：原来固定的 330px 文本框改成 `AutoSize + MaximumSize`，按钮行跟着文本走，
  底部窄卡挤占高度会溢出 —— 现在 1136×739 默认尺寸下不出滚动条（卡本身留了 `AutoScroll` 兜底）

坑记两条：① `ScrollView` 里同一个 LinearLayout 被 `addView` 两次会抛
`IllegalStateException: The specified child already has a parent`，点「关于」直接闪退；
② `Image.FromStream(资源流)` 赋值给 PictureBox 后立刻关流，GDI+ 会在后面报「一般性错误」，
要先 `new Bitmap(tmp)` 复制一份。

### PC 面板三套界面配色（2026-12-25 追加，仍是 1.24）

参考 APRSLocus（`dariondong/APRSLocus`，`lib/model/theme.dart` + `theme_controller.dart`
的 10 套内置预设）取配色令牌，在原「深空蓝」之外新增两套：

- **石墨**（青强调 `22D3EE`，底 `0E1116`／面 `171B21`）
- **终端**（荧光绿强调 `4ADE80`，底 `080B08`／面 `101510`）

做法是只换令牌不换布局：`Theme` 由静态字段改成 `Palette` 类 + `Palettes[]`（deep/graphite/
terminal），对外仍是同名静态属性（`Bg/Card/CardAlt/Border/Text/Muted/Accent/Green/Red/
Amber/Sel/Sunken`），界面代码一行没动；`Theme.Switch()` 沿控件树把「等于旧令牌」的
BackColor/ForeColor/BorderColor 按键位映射成新色，不重建窗体、不丢连接状态。
配置页顶部新增「界面配色 · 点一下就换，选择会记住」色卡卡，选择写入
`%LocalAppData%\MMDVM控制台\ui.txt`，下次启动自动恢复。面板里散落的硬编码深色也一并
换成令牌，三套配色下都统一。
## v1.24（2026-12-24）

第二轮代码审查。相对 v1.23 是补强 + 修错，版本号沿用 1.24（versionCode 24、versionName 1.24）。

### 残留 Host 空转吃满一个核（2026-12-25 追加，仍是 1.24）

真机抓到的现场：装新包后 `ps` 里出现**两个** `libmmdvmhost.so`，老的那个
（启动于上一轮、界面早已「空闲」）以 **96.5% CPU** 连转 22 分钟，`TIME+` 16 分钟。

- 根因一（原生层）：`CSerialController::read()` 在 pty 对端关闭后，`select()` 一直报可读、
  `::read()` 返回 0，循环里 `offset` 不变 —— 死循环空转，既不返回也不退出。
  现在 `len == 0` 直接按链路断开 `return -1`，上层走 `RTM_ERROR` → 无应答重开 →
  12 次上限后 `exit(1)`
- 根因二（App 层）：`Process.destroy()` 只发 SIGTERM，Host 在原生循环里并不理会，
  于是旧进程活下来占着虚拟串口。现在 `killHost()` 发完 SIGTERM 等 200ms，
  还活着就 `Process.sendSignal(pid, 9)`；真机日志可见「Host 没理 SIGTERM，已强制结束」
- 另外每次启动前 `killStrayHosts()` 扫 `/proc` 里同 uid 的 `libmmdvmhost.so`（父进程被冻死/
  杀掉后留下的孤儿）一并 SIGKILL，日志写「清理残留 Host 进程 pid=…」

### 断链可读 + 一键重试 + 运行统计 + APK 瘦身（2026-12-25 追加，仍是 1.24）

- 手机端状态条给原因：`断链重连中 · 板子无应答（第 2 次，12 秒后）`，原因压成短词
  （板子无应答 / 蓝牙未打开 / 蓝牙链路断开 / USB 链路断开 / 硬件链路断开 / Host 崩溃 /
  连不上设备 / Host 退出），`HostCore.shortWhy()` 统一；蓝牙没打开时直接抛「蓝牙未打开」，
  不再出现 `反射通道1-不加密：InvocationTargetException`
- 状态行右侧新增「立即重试」：`HostCore.retryNow()` 置 `skipWait`，退避 sleep 改 200ms
  分段轮询，可即时打断，不用等 60 秒封顶
- 新增今日运行记录（`HostCore.Stats` + `SharedPreferences("runstats")`）：重连次数 /
  最长断链 / 崩溃次数 / 在线时长，跨天自动清零；界面一行灰字，点开看明细，可清空
- PC 面板同一套口径：`HandleLine()` 命中 `No reply from the modem` 且自动运行时主动
  `Kill()` Host（`_exitWhy="板子无应答（主动重启）"`）；状态芯片自适应宽度 + 自己
  `TextRenderer.DrawText` 重绘文字（原来背景在文字之后画，芯片一直是空框）；
  新增「立即重试」按钮 `RetryNow()` 掐掉 `_retryTimer`
- APK 瘦身：呼号库 `ids-detail.dat`（约 32 万条）不再打进安装包，`build_apk.ps1`
  第 1 步不再从 v1.23 APK 提 `assets/ids-detail.dat.gz`；`MainActivity.ensureIds()`
  先看本地 `unpackIdsAsset()`，没有就 `fetchIds()` 从 Release 下载
  `ids-detail.dat.gz`（约 4.2 MB，15s/30s 超时、跟重定向、写 .tmp 再 rename），
  日志有进度；没网只影响「城市」显示。APK 4.74 MB → 0.55 MB
- `report.ps1` 重写为 UTF-8 with BOM（PS 5.1 原来把中文读成乱码、静默跳过代码块）

### 断链 / 崩溃自动重连（手机 + PC 同口径）

真机实测发现的问题：板子那头把 SPP 断掉（`bt socket closed, read ret: -1`）后，
读固件版本连续 6 次失败，MMDVMHost 直接以 `exitCode=139` 退出，界面停在「已停止」，
后面得靠人工再点一次启动。

- 手机端 `HostCore`：点过「启动主机」就记住意图（`autoRetry`），下列三种情况自动重连：
  桥接线程读结束（板子断开）、写结束（链路断了）、`MMDVMHost 进程已退出`（含 139 崩溃）
- PC 面板：`_proc.Exited` 同样改成自动重启，启动失败（串口打不开）也进重试队列
- 退避 5 → 10 → 20 → 40 → 60 秒封顶；上一轮跑满 2 分钟就重置次数，
  长期运行时偶发断链不会被越拖越久
- 状态条 / 通知栏显示「断链重连中（第 N 次，Xs 后）」，日志打出原因；
  点「停止」立即取消重连并清空次数
- 手机端顺带把「等重连」期间的 `stop()` 补上状态刷新，否则界面会一直停在「断链重连中」
- 失败原因不再打成「… → null」：异常没有 message 时只写类型名
- **板子无应答不再崩**：MMDVMHost 打 `No reply from the modem for some time, resetting it`
  后会自己重开串口，而 `SerialModem::open()` 在 `readVersion()` 失败时会
  `delete m_serial; m_serial = NULL`，紧接着下一轮 `open()` 直接对 NULL 调
  `m_serial->open()` —— 解冻/断链后 **7 秒必 SIGSEGV**（真机一天 9 次，每次都在
  系统解冻后 7.0 秒）。手机端现在读到这句就主动杀掉 Host、2 秒后重启，
  把「崩 + 5 秒退避」的 12 秒压到 2 秒，且不再产生崩溃转储
- **原生层同源修复（重编 `libmmdvmhost.so`，NDK r26d）**：
  - `SerialModem::open()` 开头发现 `m_serial == NULL` 就按 `setSerialParams()` 记下的
    参数重建 `CSerialController`，重开循环不会再对着 NULL 调 open()
  - `clock()` 的重开循环由无限改为最多 12 次（约 1 分钟）后 `exit(1)`，
    避免进程永远不退出、界面假装「运行中」
  - 交叉编译参数与原包一致：`aarch64-linux-android24`、`-O2 -fPIE -pie -static-libstdc++`，
    产物 1,328,544 B（原 1,326,728 B），依赖仍只有 liblog/libm/libdl/libc
- 手机端状态条修正：`BM 登录被拒` 以前只置一次、登录成功后不撤；现在每次
  `Logged into the master successfully` 都刷回「已登录主服务器」（判拒登后 MMDVMHost 会自己重试），
  板子重新握手时也会撤掉蓝牙断连黄条 —— 与 PC 面板 `HandleLine` 的行为一致

### 致命：Android 14+ 起不来

- `targetSdk 28 → 34`。API 34 起 targetSdk≥34 的应用必须给前台服务声明类型，
  并在 `startForeground()` 时传进来，否则抛 `MissingForegroundServiceTypeException`
- `HostService` 带类型启动，按「connectedDevice|dataSync → 只 dataSync → 只 connectedDevice」
  逐个试。`connectedDevice` 有前置条件（已经有蓝牙/USB 授权），用户在「未接硬件」模式下
  点启动就满足不了；初版只回退到 connectedDevice，等于必然再失败 → 服务直接被停
- Manifest 补 `FOREGROUND_SERVICE_CONNECTED_DEVICE` / `FOREGROUND_SERVICE_DATA_SYNC` /
  `POST_NOTIFICATIONS`；API 33+ 不申请通知权限，前台服务通知不显示，通知栏里也点不到「停止」
- 老蓝牙权限加 `maxSdkVersion=30`
- Wi-Fi 锁改用 `WIFI_MODE_FULL_LOW_LATENCY`（API 29+），`HIGH_PERF` 在部分机型上
  不防省电降频，锁屏后 Wi-Fi 停顿会丢话

### APRS

- **位置包格式修正**：`coords()` 的格式串里已经带了符号表字符（第 8 位的 `/`），
  初版又在前面补了一个，`!/2218.00N/11406.00E&` 会让纬度字段整体错位一格，
  所有 APRS 解码器都会丢弃这个包。现在与 PC 面板同一格式：`!DDMM.mmN/DDDMM.mmE&<comment>`
- 状态包不再跟着每个位置包重复发：登录后发一次，之后按 `StatusIntervalMin`（默认 60 分钟）心跳。
  原来 10 分钟一条 `>...online`，APRS-IS 对同类报文有节流
- 停止时补发一条 `>offline`（PC 与手机都加了）。注意这只是把台站的状态文本改成 offline，
  APRS-IS / aprs.fi 的「在线」是按 last heard 时间算的，不会因此立刻下线
- 「位置来源 = 系统定位（GPS）」真正每包现取（PC `NextPosition()` / 手机 `Listener.locate()`），
  超过 30 分钟的旧定位当作废；手机端固定坐标也没填（0,0）时跳过位置包，
  不再往几内亚湾冒一个台站
- PC 端 `NextPosition()` 不再把 GPS 值写回 `Lat`/`Lon`，GPS 掉线时退回的是用户填的固定坐标，
  不是最后一次 GPS 点

### 日志级别（属于降噪，不是根因）

- `[Log] DisplayLevel` 1 → 2（模板、手机 assets、PC 模板），`ensureIni()` 对老配置做一次性迁移，
  `DisplayLevel=0`（用户明确关掉）和 ≥3 不动
- **这一项不是「手机端收不到 Talker Alias / GPS 位置」的根因**：`Log.cpp` 的判定是
  `level >= m_displayLevel`，`DisplayLevel=1` 会把 level 1~6 全打到 stdout，
  `LogMessage`（`DMR Talker Alias ...`、`GPS position [...]`）本来就在里面；改成 2
  只是把 `LogDebug`（例如 `lost audio ... filling in`）关掉，减少 stdout 管道刷屏。
  这两条行收不到的真实原因仍需在设备上另查
- Talker Alias 收全判定收紧：只在 `Received ` 到 ` char` 之间取两组数字并校验纯数字，
  别名文本本身含 `char` / `/` 时不再切错

### 桥接

- pty 主设备真正设成非阻塞（`PtyMux.setNonBlocking` 之前只有定义、从没调用）。
  原来 `readMaster` 阻塞在 `read()` 里，`stop()` 关 fd 也唤不醒它，join 白等，
  下一轮启动就可能叠出第二条连接
- 空闲轮询改成退避：有流量 2ms，连续空转 15ms，不再 200 次/秒定点唤醒
- 桥接线程每轮从 `ptyFd` 重新取 fd，`stop()` 先置 -1 再关，避免用到已关闭并被复用的 fd 编号
- `stop()` 里 join 完把线程引用置空，超时的旧线程不会在下一轮被误用

### USB

- 候选设备按 CDC 接口类（0x02/0x0A）或已知 USB-串口 VID 过滤。原来只看「有没有批量端点」，
  U 盘、鼠标都会被列成串口
- **线路参数发给了正确的接口**：`SET_LINE_CODING` / `SET_CONTROL_LINE_STATE` 规范上要发往
  CDC 通信控制接口（class 0x02），初版发到了数据接口（0x0A），多数桥片直接 STALL ——
  这也是「拉 DTR」实际没生效的原因。现在单独 claim 控制接口，控制请求走它的 id
- `claimInterface` / `set_line_coding` 的失败原因写进日志，不再静默
- 设备显示名带 VID:PID

### 构建

- `build.ps1` 版本号集中到 `$VERSION_CODE/$VERSION_NAME`，自动生成 `BuildConfig.java`
  （手机端登录串读 `VERSION_NAME`）；写文件改成无 BOM，避免 PowerShell 5.1 下 javac 报
  `illegal character '\ufeff'`

版本：PC 1.24 / APK versionCode 24、versionName 1.24。

已知限制（本轮未验）：
- OTG USB 模式仍只在代码层改动，未在真机复测；新 claim 的控制接口要按板子上报的接口
  描述符复核一次
- APRS 仍只有上传，没有接收（igate）——host 端没有 AX.25/APRS 解析器
- 手机端收不到 Talker Alias / GPS position 的真因未定位（见「日志级别」一节）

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


### 后台保活向导 + CPU 唤醒锁 + 冻结打点（2026-12-25 追加，仍是 1.24）

装完那一刻系统不给界面，所以向导放在**首次打开**：省电策略 / 自启动 / 通知 / 任务卡锁
四项，前三条各带「去设置」直达，返回后重新判断（省电策略按「已忽略电池优化」近似，
自启动用 AppOps 的 `android:auto_start` 近似，读不到标「手动」）。

- `KeepAlive.java`：状态判断 + MIUI/华为/OPPO/vivo 自启动页跳转，失败退回应用详情
- 主界面「今日运行记录」下一行常驻「后台保活 ✓ / ✗」，点一下回到向导
- 桥接期间持 `PARTIAL_WAKE_LOCK`（`mmdvm:host`），拆机即释放——不持的话屏幕一灭
  CPU 进 suspend，pty 读线程停摆，板子等到超时断链，这就是「最长断链 700 多秒」的来源
- 冻结打点：500ms 心跳间隔超过 20 秒且正在运行 → 记一笔「被冻结 N 次 M 秒」进运行统计
  与运行日志，用来区分「被系统冻住」和「真空口断链」
- 实测：向导页在真机首启显示，状态能读到「已忽略电池优化 / 通知已开」；`dumpsys power`
  可见 `ACQ mmdvm:host (partial)` / `REL`



### BM 账户后缀 + 发布脱敏（2026-12-25 追加，仍是 1.24）

- 基本设置里 DMR ID 改为「DMR ID（不带后缀）」+ 新增「BM 账户后缀」下拉（00 不用 / 01–09）：
  保存时写入 ini 的 `[General] Id` = DMR ID + 后缀，日志会写「DMR ID 461298001（后缀 01）」；
  基础 ID 与后缀分别记在 SharedPreferences（`cfg` / `dmr_base`、`bm_suffix`），下次打开不会叠加两位数字
- 同一呼号开第二台热点选 01、第三台选 02……BM 才允许同呼号多台同时在线；10 以上的后缀点「高级」直接改 ini
- 发布脱敏：源码与安装包里已无作者呼号 / DMR ID / 密码，示例一律改成 BG7ABC / 4600123；
  出厂 ini 仍是 `Callsign=N0CALL` / `Id=1234567` / 空 `Password`（包名 `com.bd7msl.mmdvmphone` 是 App ID，改了会变成另一个应用、老版本无法覆盖升级，暂留）