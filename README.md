# MMDVMHost 蓝牙改造 + Windows 图形控制台

把 MMDVMHost（Windows 版）改成走**蓝牙 SPP 串口**连接 MMDVM 热点板，并配一个仿 BlueDV 风格的 Windows 图形控制台，用来启停进程、看实时状态和通联记录、在线改配置。

基于上游 [g4klx/MMDVMHost](https://github.com/g4klx/MMDVMHost) 提交 `d0fa27b`（Version 20200630）编译，附完整源码与改动说明。

![控制台界面](docs/panel.png)

## 特性

- **蓝牙连接**：MMDVM_HS 板卡经蓝牙 SPP 虚拟串口接入，无需 USB 线（`[Modem] Port=\\.\COM12`）
- **图形控制台**：设备状态、网络状态、实时通联记录、彩色滚动日志、配置编辑、远程控制命令、一键启停/重启
- **日志兼容**：面板自己启动的程序直接读管道输出；命令行启动的程序自动改读 `MMDVM-*.log`，两种方式都能看到通联
- **修掉告警**：原版 `Display=None` 仍会打印 `No valid display found, disabling`，本版改为仅在实际配置了无效显示类型时才告警
- **ID 库**：附带 `DMRIds.dat` 生成方法，31.9 万条呼号

## 单文件打包（v1.12 起）

`MMDVMPanel.exe` 一个文件就是全部：`MMDVMHost.exe` 和默认 `MMDVM.ini` / `servers.csv` 都内嵌在 exe 里。

- 首次启动把主机释放到 `%LOCALAPPDATA%\MMDVM控制台\bin\MMDVMHost.exe`（大小一致就不重写），控制台用它启动主机，工作目录仍是 exe 所在目录，日志和 ini 都在那；
- 目录里已经存在 `MMDVMHost.exe`（老布局）时优先用原来那个，不会多出一份；
- 缺 `MMDVM.ini` / `servers.csv` 时自动生成，第一次打开就能直接填参数；
- 重新编译用 `panel/build.ps1`，它会把上层的 `MMDVMHost.exe` 和 `panel/MMDVM.ini.template` 当资源打进去。

## 在线更新（v1.10 起，v1.11 起改为按组件增量更新）

面板和手机 App 都内置了更新检查，不用每次都来 GitHub 找：

- **PC 面板**：「关于 / 更新」→「检查更新」，按发布页的 `update-manifest.json` 逐个比对文件的 SHA256：
  - 只有真正变了的文件才下载替换；`MMDVM.ini`、日志、自己的呼号库永远不覆盖
  - 本机缺文件（主机、服务器表、呼号库）会自动补上，等于顺手修复
  - 替换完面板自动重启；取消则一个文件都不动
- **PC 一次装好**：发布页的 `MMDVM-Panel-v1.11-full.zip` 是完整包（面板 + 主机 + 配置模板 + 28 台服务器 + 呼号库 + 说明），解压双击就能跑
- **手机 App**：主界面「关于」→「检查更新」，有新版直接用系统下载器下载并弹出安装器
- 更新源：`https://github.com/jjay436/mmdvm-bluetooth-console/releases/latest/download/update-manifest.json`（资产直链，不占 GitHub 接口额度）；接口被限流时也能正常更新

## 快速开始

1. 系统蓝牙里配对 MMDVM 热点板，记下设备管理器 → 端口里的 `蓝牙链接上的标准串行 (COMx)`
2. 复制 `MMDVM.ini.example` 为 `MMDVM.ini`，填写呼号 / DMR ID / 串口 / 主服务器地址与密码
   - **串口号 10 以上必须写完整路径**：`Port=\\.\COM12`，只写 `COM12` 会报 `Cannot open device - COM12, err=0002`
   - 配置文件必须存成 **UTF-8 无 BOM**，带 BOM 会导致程序读不到第一个 `[General]` 段
3. 双击 `panel\MMDVMPanel.exe`，点右上角「启动」

命令行方式也行：在 `bin\` 目录下执行 `MMDVMHost.exe MMDVM.ini`。

## 目录结构

```
bin/MMDVMHost.exe              编译好的主程序（Release x64, 20200630）
panel/MMDVMPanel.exe           图形控制台
panel/Panel.cs                 控制台源码（单文件 WinForms）
panel/build.ps1                用 csc.exe 重新编译控制台
MMDVM.ini.example              配置模板（已脱敏）
docs/蓝牙连接说明.txt           完整改造记录：坑点、排错、验证过程
docs/panel.png                 界面截图
source/MMDVM-Host-20200630/    对应源码（GPLv2），含 build.ps1
LICENSE                        GPLv2
CHANGES.md                     相对上游的改动清单
```

## 相对上游的改动

只有两处，其余为原样：

1. `Display.cpp` 的 `createDisplay()`：`else` 分支无条件告警改为 `if (type != "None" && !type.empty())` 才告警
2. 新增独立图形控制台 `panel/`（不改主程序任何逻辑）

详见 [CHANGES.md](CHANGES.md)。

## 编译

需要 Visual Studio 2022 Build Tools（MSVC v143 + Windows SDK 10.0.19041.0）。

```powershell
cd source\MMDVM-Host-20200630
.\build.ps1
```

脚本会绕过上游 `prebuild.cmd` 对 `.git` 的依赖（自动生成 `GitVersion.h`），并指定 `/p:PlatformToolset=v143`。

控制台单独编译：

```powershell
cd panel
.\build.ps1
```

## 已知问题

- 同一串口只能运行一个实例，第二个会报 `err=0005`（`ERROR_ACCESS_DENIED`）
- 蓝牙重新配对后 COM 号可能变化，需要同步改 `MMDVM.ini`
- 上游 master 已移除显示子系统、配置模型不兼容，本项目固定在 20200630 这一代

## 许可

MMDVMHost 版权归 Jonathan Naylor G4KLX 及贡献者所有，GPLv2。本仓库的分支改动同样以 GPLv2 发布，完整源码见 `source/`。

## 安卓端（可选）

`android-app/` 里是一个 24 KB 的安卓小工具「MMDVM 蓝牙桥」：把手机蓝牙接上的热点板桥接成本地 TCP，供 BlueDV / DroidStar 等客户端使用，实现手机 + 热点板脱离电脑工作。

- 安装包见 Releases 页
- 源码：`android-app/MainActivity.java`（单文件，无第三方依赖）