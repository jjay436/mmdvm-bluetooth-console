using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Ports;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

namespace MmDvmPanel
{
    // 版本号只在这里出现一次，界面、更新检查、APRS 登录串统一引用
    static class Ver
    {
        public const string Cur = "1.24";
    }

    static class Theme
    {
        // 一套配色。字段名沿用原来的 Theme.Xxx，界面代码不用动
        public class Palette
        {
            public string Id, Name, Note;
            public Color Bg, Card, CardAlt, Border, Text, Muted, Accent, Green, Red, Amber, Sel, Sunken;
        }

        // 三套：原深空蓝 + 参考 APRSLocus（lib/domain/theme/theme_controller.dart）
        // 的 builtin:graphite（石墨，青强调）与 builtin:terminal（终端，绿强调）
        public static readonly Palette[] Palettes = new Palette[]
        {
            new Palette
            {
                Id = "deep", Name = "深空蓝", Note = "原来的深色，蓝强调（GitHub 风）",
                Bg = C(0x0D1015), Card = C(0x161B22), CardAlt = C(0x1B2129), Border = C(0x28303B),
                Text = C(0xE6EDF3), Muted = C(0x8B98A8), Accent = C(0x2F81F7),
                Green = C(0x2EA043), Red = C(0xF85149), Amber = C(0xD29922), Sel = C(0x232D3A), Sunken = C(0x0A0D11)
            },
            new Palette
            {
                Id = "graphite", Name = "石墨", Note = "APRSLocus 石墨：近黑底 + 青色强调",
                Bg = C(0x0E1116), Card = C(0x171B21), CardAlt = C(0x1F242C), Border = C(0x262D36),
                Text = C(0xE7EBF0), Muted = C(0x9BA6B4), Accent = C(0x22D3EE),
                Green = C(0x16A34A), Red = C(0xE11D48), Amber = C(0xD97706), Sel = C(0x39424E), Sunken = C(0x05070A)
            },
            new Palette
            {
                Id = "terminal", Name = "终端", Note = "APRSLocus 终端：墨绿黑底 + 荧光绿强调",
                Bg = C(0x080B08), Card = C(0x101510), CardAlt = C(0x182018), Border = C(0x1E2A1E),
                Text = C(0xD7F5DE), Muted = C(0x86A88E), Accent = C(0x4ADE80),
                Green = C(0x16A34A), Red = C(0xE11D48), Amber = C(0xD97706), Sel = C(0x2F4030), Sunken = C(0x040604)
            }
        };

        static Color C(int rgb)
        {
            return Color.FromArgb((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
        }

        public static Palette Current = Palettes[0];

        public static Color Bg { get { return Current.Bg; } }
        public static Color Card { get { return Current.Card; } }
        public static Color CardAlt { get { return Current.CardAlt; } }
        public static Color Border { get { return Current.Border; } }
        public static Color Text { get { return Current.Text; } }
        public static Color Muted { get { return Current.Muted; } }
        public static Color Accent { get { return Current.Accent; } }
        public static Color Green { get { return Current.Green; } }
        public static Color Red { get { return Current.Red; } }
        public static Color Amber { get { return Current.Amber; } }
        public static Color Sel { get { return Current.Sel; } }
        public static Color Sunken { get { return Current.Sunken; } }

        static string _storePath;
        public static event Action Changed = delegate { };

        public static void Init(string dir)
        {
            try
            {
                if (!Directory.Exists(dir)) Directory.CreateDirectory(dir);
                _storePath = Path.Combine(dir, "ui.txt");
                if (File.Exists(_storePath))
                {
                    string id = File.ReadAllText(_storePath).Trim();
                    var p = Find(id);
                    if (p != null) Current = p;
                }
            }
            catch { }
        }

        public static Palette Find(string id)
        {
            foreach (var p in Palettes) if (p.Id == id) return p;
            return null;
        }

        /// <summary>
        /// 换配色：把整棵控件树上「等于旧配色」的颜色按键位映射成新配色，
        /// 再让自绘控件（Card/NavButton/状态芯片）重画。这样不用重建界面、也不丢当前状态。
        /// </summary>
        public static void Switch(Palette to, Control root)
        {
            if (to == null || to == Current) return;
            var from = Current;
            var map = new Dictionary<int, Color>();
            MapAdd(map, from.Bg, to.Bg);
            MapAdd(map, from.Card, to.Card);
            MapAdd(map, from.CardAlt, to.CardAlt);
            MapAdd(map, from.Border, to.Border);
            MapAdd(map, from.Text, to.Text);
            MapAdd(map, from.Muted, to.Muted);
            MapAdd(map, from.Accent, to.Accent);
            MapAdd(map, from.Green, to.Green);
            MapAdd(map, from.Red, to.Red);
            MapAdd(map, from.Amber, to.Amber);
            MapAdd(map, from.Sel, to.Sel);
            MapAdd(map, from.Sunken, to.Sunken);

            Current = to;
            if (root != null) Repaint(root, map);
            try { if (_storePath != null) File.WriteAllText(_storePath, to.Id); } catch { }
            Changed();
        }

        static void MapAdd(Dictionary<int, Color> map, Color a, Color b)
        {
            if (a.ToArgb() != b.ToArgb()) map[a.ToArgb()] = b;
        }

        static void Repaint(Control c, Dictionary<int, Color> map)
        {
            Color back = c.BackColor, fore = c.ForeColor;
            bool dirty = false;
            Color nb;
            if (map.TryGetValue(back.ToArgb(), out nb)) { c.BackColor = nb; dirty = true; }
            if (map.TryGetValue(fore.ToArgb(), out nb)) { c.ForeColor = nb; dirty = true; }

            try
            {
                var b = c as Button;
                if (b != null && b.FlatAppearance.BorderSize > 0)
                {
                    if (map.TryGetValue(b.FlatAppearance.BorderColor.ToArgb(), out nb)) b.FlatAppearance.BorderColor = nb;
                }
            }
            catch { }

            foreach (Control ch in c.Controls) Repaint(ch, map);
            if (dirty || c is Panel || c is Card) c.Invalidate(true);
        }

        public static Font Ui(float size, FontStyle style = FontStyle.Regular)
        {
            return new Font("Microsoft YaHei UI", size, style, GraphicsUnit.Point);
        }
        public static Font Mono(float size)
        {
            return new Font("Consolas", size, FontStyle.Regular, GraphicsUnit.Point);
        }
    }

    static class Program
    {
        [STAThread]
        static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            bool auto = false;
            foreach (string a in args)
                if (a == "--auto") auto = true;
            Application.Run(new MainForm(auto));
        }
    }

    class Card : Panel
    {
        public Card()
        {
            DoubleBuffered = true;
            BackColor = Theme.Card;
            Padding = new Padding(14, 12, 14, 12);
        }
        protected override void OnPaint(PaintEventArgs e)
        {
            base.OnPaint(e);
            using (var p = new Pen(Theme.Border))
                e.Graphics.DrawRectangle(p, 0, 0, Width - 1, Height - 1);
        }
    }

    class MainForm : Form
    {
        readonly string _baseDir;
        readonly string _iniPath;
        readonly bool _autoStart;

        Process _proc;
        // 断链/崩溃自动重连：用户点过「启动」就一直为 true，点到「停止」才关
        bool _autoRun;
        int _retryCount;
        DateTime _sessionStart = DateTime.MinValue;
        bool _external = false;
        /// <summary>退避等待中的那个定时器，点「立即重试」要能掐掉</summary>
        System.Windows.Forms.Timer _retryTimer;
        /// <summary>主动杀 Host 时，把「为什么杀」带到 Exited 处理里去</summary>
        string _exitWhy;

        // header
        Label _lblSub;
        ComboBox _cboPort;
        Button _btnStartStop;
        Button _btnRetry;
        Label _lblStateChip;

        // status cards
        Label _vState, _vDevice, _vPort, _vMaster, _vMode, _vFreq, _vLast;
        Panel _dotRx, _dotTx;
        Panel _rxBar, _txBar;
        Label _lblRxName, _txName, _lblRxTime, _lblTxTime;
        DateTime _rxAt = DateTime.MinValue, _txAt = DateTime.MinValue;
        bool _rxOn, _txOn;
        bool _loginWarned;

        // dashboard
        DataGridView _grid;
        RichTextBox _log;
        // 最近通联卡片（左=上一条，右=最近）
        Label _rcCall, _rcId, _rcWhere, _rcPos, _rcMeta;
        Label _rc2Call, _rc2Id, _rc2Where, _rc2Meta;
        RichTextBox _logWin;
        DateTime _rcAt = DateTime.MinValue;
        string _rcGps = "";
        string _rcRaw = "";
        static Dictionary<string, string[]> _idsDetail;
        static bool _idsTried;
        Panel _headBar, _navBar;
        readonly List<Button> _themeBtns = new List<Button>();
        string _tailPath;
        long _tailPos = -1;
        CheckBox _chkScroll;
        NavButton _navDash, _navCfg, _navCtl, _navData, _navAbout;
        Panel _pageDash, _pageCfg, _pageCtl, _pageData, _pageAprs, _pageAbout;
        NavButton _navAprs;
        // APRS-IS 上传
        AprsClient _aprs;
        TextBox _txtAprsHost, _txtAprsPort, _txtAprsCall, _txtAprsPass, _txtAprsLat, _txtAprsLon, _txtAprsComment, _txtAprsMin;
        CheckBox _chkAprs, _chkAprsQso;
        ComboBox _cboAprsSrc;
        Label _lblAprsState, _lblAprsLast;
        RichTextBox _aprsLog;
        Button _btnAprsStart, _btnAprsStop;
        int _gpsTick;
        Label _lblUpd;
        Label _lblSponsor;
        string _pkgUrl = "";
        string _manVer = "";
        const string AppVersion = Ver.Cur;
        // 内置在 exe 里的主机程序与默认配置：首次运行自动释放，做到“下一个 exe 就能跑”
        const string ResHost = "MMDVMHost.exe";
        const string ResIni = "MMDVM.ini";
        const string UpdateRepo = "jjay436/mmdvm-bluetooth-console";
        const string UpdateApi = "https://api.github.com/repos/" + UpdateRepo + "/releases/latest";
        const string ReleasesPage = "https://github.com/" + UpdateRepo + "/releases";
        // BM 服务器列表在线更新源（发布页资产直链，不依赖 API 限流）
        const string ServersUrl = "https://github.com/" + UpdateRepo + "/releases/latest/download/servers.csv";
        // 官方主机列表（GitHub 更新源不可用时兜底）
        const string BmMasterApi = "https://api.brandmeister.network/v2/master";

        // 在线更新用的组件信息（来自发布页的 update-manifest.json）
        class UpdFile
        {
            public string Name = "", Sha = "", Url = "", Where = "base";
            public long Size;
            public bool IfMissing;
        }

        // 数据页：服务器列表 + BM 数据
        DataGridView _gridSrv;
        TextBox _txtSrvFilter;
        CheckBox _chkOnlineOnly;
        Button _btnOnline;
        Label _lblSrvStatus, _lblIdsInfo, _lblDataStatus;
        readonly List<SrvEntry> _servers = new List<SrvEntry>();
        const int BmPort = 62031;

        // config
        TextBox _txtCall, _txtId, _txtPort, _txtTx, _txtRx, _txtNetPort, _txtPass;
        ComboBox _cboAddr, _cboSuffix;
        readonly List<SrvEntry> _addrList = new List<SrvEntry>();
        CheckBox _chkRemote;

        IniFile _ini;

        int _callCount = 0;
        DateTime _lastCall = DateTime.MinValue;
        System.Windows.Forms.Timer _tick;

        public MainForm(bool autoStart)
        {
            _autoStart = autoStart;
            _baseDir = ResolveBaseDir();
            _iniPath = Path.Combine(_baseDir, "MMDVM.ini");
            if (!File.Exists(_iniPath)) ExtractRes(ResIni, _iniPath);   // 首次运行放出内置配置模板
            _ini = new IniFile(_iniPath);
            // 界面配色：读上次选的那套（ConfigDir\ui.txt），再建界面
            Theme.Init(ConfigDir());
            // 呼号详情（城市/地区）后台载入，不阻塞界面
            new System.Threading.Thread(() => { try { LoadIdsDetail(); } catch { } }) { IsBackground = true }.Start();
            // TLS 1.2：GitHub、BM 接口都要求，.NET 4.8 默认不一定打开
            try { ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072; } catch { }

            Text = "MMDVM 控制台";
            AutoScaleMode = AutoScaleMode.None;
            StartPosition = FormStartPosition.CenterScreen;
            ClientSize = new Size(1120, 700);
            MinimumSize = new Size(1020, 640);
            BackColor = Theme.Bg;
            ForeColor = Theme.Text;
            Font = Theme.Ui(9F);
            DoubleBuffered = true;

            BuildHeader();
            BuildNav();
            BuildDashboard();
            BuildConfig();
            BuildControl();
            BuildData();
            BuildAprs();
            BuildAbout();

            LoadConfigToUi();
            RefreshPorts();
            ShowPage(0);

            _tick = new System.Windows.Forms.Timer { Interval = 1000 };
            _tick.Tick += (s, e) => Tick();
            _tick.Start();

// 固定停靠顺序：页 -> 导航 -> 头部
            Controls.SetChildIndex(_pageDash, 0);
            Controls.SetChildIndex(_pageCfg, 1);
            Controls.SetChildIndex(_pageCtl, 2);
            Controls.SetChildIndex(_pageData, 3);
            Controls.SetChildIndex(_pageAprs, 4);
            Controls.SetChildIndex(_pageAbout, 5);
            Controls.SetChildIndex(_navBar, 6);
            Controls.SetChildIndex(_headBar, 7);

            DetectExternalInstance();

            // APRS 上传等窗口出来后再连，避免在句柄未就绪时动控件
            Shown += (s, e) =>
            {
                if (_chkAprs != null && _chkAprs.Checked) StartAprs();
            };

            if (_autoStart && _proc == null && !_external)
                StartHost();
        }

        // 配置 / 数据 / 日志的存放目录
        // 老布局（目录里有 MMDVM.ini 或主机）继续用原目录；否则一律放用户目录，
        // exe 旁边只剩一个 exe，小白删不到配置也搞不乱。
        public static string ConfigDir()
        {
            return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MMDVM控制台");
        }

        static string ResolveBaseDir()
        {
            string dir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
            try
            {
                if (File.Exists(Path.Combine(dir, "MMDVMHost.exe")) || File.Exists(Path.Combine(dir, "MMDVM.ini")))
                    return dir;
                DirectoryInfo parent = Directory.GetParent(dir);
                if (parent != null && (File.Exists(Path.Combine(parent.FullName, "MMDVMHost.exe"))
                    || File.Exists(Path.Combine(parent.FullName, "MMDVM.ini"))))
                    return parent.FullName;
            }
            catch { }
            try
            {
                string cfg = ConfigDir();
                if (!Directory.Exists(cfg)) Directory.CreateDirectory(cfg);
                return cfg;
            }
            catch { }
            return dir;
        }

        // 把内嵌资源释放到目标路径（大小一致就跳过，省得每次重写）
        static void ExtractRes(string name, string dest)
        {
            try
            {
                var asm = System.Reflection.Assembly.GetExecutingAssembly();
                using (var s = asm.GetManifestResourceStream(name))
                {
                    if (s == null) return;
                    var fi = new FileInfo(dest);
                    if (fi.Exists && fi.Length == s.Length) return;
                    string dir = Path.GetDirectoryName(dest);
                    if (!string.IsNullOrEmpty(dir) && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
                    using (var fs = new FileStream(dest, FileMode.Create, FileAccess.Write))
                        s.CopyTo(fs);
                }
            }
            catch { }
        }

        // 主机位置：程序目录 > 上级目录（老布局）> 释放内置主机到 LocalAppData\MMDVM控制台\bin
        string HostExePath()
        {
            string p = Path.Combine(_baseDir, "MMDVMHost.exe");
            if (File.Exists(p)) return p;
            string exeDir = Path.GetDirectoryName(Application.ExecutablePath);
            if (!string.IsNullOrEmpty(exeDir))
            {
                string p2 = Path.Combine(exeDir, "MMDVMHost.exe");
                if (File.Exists(p2)) return p2;     // exe 旁边有旧主机就直接用，不再重复释放
            }
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MMDVM控制台", "bin");
            string exe = Path.Combine(dir, "MMDVMHost.exe");
            ExtractRes(ResHost, exe);
            return File.Exists(exe) ? exe : p;
        }

        // ---------- layout ----------
        void BuildHeader()
        {
            _headBar = new Panel { Dock = DockStyle.Top, Height = 76, BackColor = Theme.Card, Size = new Size(ClientSize.Width, 76) };
            var head = _headBar;
            head.Paint += (s, e) =>
            {
                using (var p = new Pen(Theme.Border))
                    e.Graphics.DrawLine(p, 0, head.Height - 1, head.Width, head.Height - 1);
            };

            var title = new Label
            {
                Text = "MMDVM 控制台",
                Font = Theme.Ui(16F, FontStyle.Bold),
                ForeColor = Theme.Text,
                AutoSize = true,
                Location = new Point(22, 14)
            };
            _lblSub = new Label
            {
                Text = "",
                Font = Theme.Ui(8.5F),
                ForeColor = Theme.Muted,
                AutoSize = true,
                Location = new Point(24, 46)
            };
            head.Controls.Add(title);
            head.Controls.Add(_lblSub);

            var lblPort = new Label
            {
                Text = "串口",
                ForeColor = Theme.Muted,
                AutoSize = true,
                Location = new Point(head.Width - 562, 28)
            };
            lblPort.Anchor = AnchorStyles.Top | AnchorStyles.Right;

            _cboPort = new ComboBox
            {
                DropDownStyle = ComboBoxStyle.DropDownList,
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                Width = 190,
                Location = new Point(head.Width - 522, 24),
                Anchor = AnchorStyles.Top | AnchorStyles.Right,
                DrawMode = DrawMode.OwnerDrawFixed,
                ItemHeight = 20
            };
            _cboPort.DrawItem += (s, e) =>
            {
                if (e.Index < 0) return;
                bool sel = (e.State & DrawItemState.Selected) == DrawItemState.Selected;
                using (var b = new SolidBrush(sel ? Theme.Sel : Theme.CardAlt))
                    e.Graphics.FillRectangle(b, e.Bounds);
                TextRenderer.DrawText(e.Graphics, _cboPort.Items[e.Index].ToString(),
                    _cboPort.Font, e.Bounds, Theme.Text, TextFormatFlags.Left | TextFormatFlags.VerticalCenter);
            };

            var btnRefresh = Ui.Button("刷新", Theme.CardAlt, Theme.Text, 62, 32);
            btnRefresh.Location = new Point(head.Width - 232, 23);
            btnRefresh.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            btnRefresh.Click += (s, e) => RefreshPorts();

            // 自动识别放到串口旁边，不用再翻到配置页
            var btnAuto = Ui.Button("自动识别", Theme.CardAlt, Theme.Accent, 84, 32);
            btnAuto.Location = new Point(head.Width - 324, 23);
            btnAuto.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            btnAuto.Click += (s, e) => AutoDetectSerial();

            _btnStartStop = Ui.Button("启动", Theme.Green, Color.White, 108, 34);
            _btnStartStop.Location = new Point(head.Width - 160, 22);
            _btnStartStop.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            _btnStartStop.Font = Theme.Ui(9.5F, FontStyle.Bold);
            _btnStartStop.Click += (s, e) => ToggleHost();

            _lblStateChip = new Label
            {
                Text = "未启动",
                AutoSize = false,
                TextAlign = ContentAlignment.MiddleCenter,
                Size = new Size(96, 26),
                Location = new Point(head.Width - 160, 58),
                Anchor = AnchorStyles.Top | AnchorStyles.Right,
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F)
            };
            _lblStateChip.Paint += (s, e) =>
            {
                var g = e.Graphics;
                g.SmoothingMode = SmoothingMode.AntiAlias;
                using (var b = new SolidBrush(Theme.CardAlt))
                    g.FillRectangle(b, 0, 0, _lblStateChip.Width - 1, _lblStateChip.Height - 1);
                using (var p = new Pen(Theme.Border))
                    g.DrawRectangle(p, 0, 0, _lblStateChip.Width - 1, _lblStateChip.Height - 1);
                // Paint 事件是在 Label 自己把文字画完之后才触发的，上面这块填充会把字盖掉，
                // 所以文字必须在这里自己再画一遍（否则芯片永远是个空框）
                TextRenderer.DrawText(g, _lblStateChip.Text, _lblStateChip.Font,
                    new Rectangle(0, 0, _lblStateChip.Width, _lblStateChip.Height),
                    _lblStateChip.ForeColor,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
            };

            // 「立即重试」只在断链重连中出现，位置贴着状态芯片左边（芯片宽度会变，这里先给个初值）
            _btnRetry = Ui.Button("立即重试", Theme.CardAlt, Theme.Amber, 88, 26);
            _btnRetry.Location = new Point(head.Width - 64 - 96 - 96, 58);
            _btnRetry.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            _btnRetry.Font = Theme.Ui(8.5F);
            _btnRetry.Visible = false;
            _btnRetry.Click += (s, e) => RetryNow();

            head.Controls.Add(lblPort);
            head.Controls.Add(_cboPort);
            head.Controls.Add(btnAuto);
            head.Controls.Add(btnRefresh);
            head.Controls.Add(_btnStartStop);
            head.Controls.Add(_btnRetry);
            head.Controls.Add(_lblStateChip);
            Controls.Add(head);
        }

        void BuildNav()
        {
            _navBar = new Panel { Dock = DockStyle.Top, Height = 46, BackColor = Theme.Bg };
            var nav = _navBar;
            _navDash = new NavButton("仪表盘", 0) { Location = new Point(18, 8) };
            _navCfg = new NavButton("配置", 1) { Location = new Point(122, 8) };
            _navCtl = new NavButton("远程控制", 2) { Location = new Point(206, 8) };
            _navData = new NavButton("服务器与数据", 3) { Location = new Point(322, 8) };
            _navAprs = new NavButton("APRS", 4) { Location = new Point(474, 8) };
            _navAbout = new NavButton("关于 / 更新", 5) { Location = new Point(566, 8) };
            foreach (var b in new[] { _navDash, _navCfg, _navCtl, _navData, _navAprs, _navAbout })
            {
                b.Click += (s, e) => ShowPage(((NavButton)s).Index);
                nav.Controls.Add(b);
            }
            Controls.Add(nav);
        }

        void ShowPage(int index)
        {
            _pageDash.Visible = index == 0;
            _pageCfg.Visible = index == 1;
            _pageCtl.Visible = index == 2;
            _pageData.Visible = index == 3;
            _pageAprs.Visible = index == 4;
            _pageAbout.Visible = index == 5;
            _navDash.Active = index == 0;
            _navCfg.Active = index == 1;
            _navCtl.Active = index == 2;
            _navData.Active = index == 3;
            _navAprs.Active = index == 4;
            _navAbout.Active = index == 5;
            if (index == 3) RefreshIdsInfo();
            if (index == 4) RefreshAprsUi();
        }

        void BuildDashboard()
        {
            _pageDash = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(16) };

            var left = new Panel { Dock = DockStyle.Left, Width = 322, BackColor = Theme.Bg };

            var c1 = new Card { Dock = DockStyle.Top, Height = 148 };
            AddCardTitle(c1, "设备状态");
            _vState = AddRow(c1, 40, "连接", "未启动", Theme.Muted);
            _vDevice = AddRow(c1, 66, "设备", "—");
            _vPort = AddRow(c1, 92, "串口", "—");
            _vFreq = AddRow(c1, 118, "频率", "—");

            var c2 = new Card { Dock = DockStyle.Top, Height = 118, Margin = new Padding(0, 10, 0, 0) };
            AddCardTitle(c2, "网络");
            _vMaster = AddRow(c2, 40, "主服务器", "—");
            _vMode = AddRow(c2, 66, "当前模式", "DMR");
            _vLast = AddRow(c2, 92, "最后通联", "—");

            var c3 = new Card { Dock = DockStyle.Fill };
            AddCardTitle(c3, "实时活动");

            _rxBar = new Panel { Size = new Size(288, 44), Location = new Point(16, 38), BackColor = Theme.CardAlt };
            _txBar = new Panel { Size = new Size(288, 44), Location = new Point(16, 90), BackColor = Theme.CardAlt };
            _dotRx = new Panel { Size = new Size(18, 18), Location = new Point(12, 13) };
            _dotTx = new Panel { Size = new Size(18, 18), Location = new Point(12, 13) };
            _dotRx.Paint += DotPaint;
            _dotTx.Paint += DotPaint;
            _lblRxName = new Label { Text = "接收", ForeColor = Theme.Muted, AutoSize = true, Font = Theme.Ui(12F, FontStyle.Bold), Location = new Point(40, 11) };
            _txName = new Label { Text = "发射", ForeColor = Theme.Muted, AutoSize = true, Font = Theme.Ui(12F, FontStyle.Bold), Location = new Point(40, 11) };
            _lblRxTime = new Label
            {
                Text = "空闲",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(10F, FontStyle.Bold),
                AutoSize = false,
                TextAlign = ContentAlignment.MiddleRight,
                Size = new Size(130, 22),
                Location = new Point(146, 11)
            };
            _lblTxTime = new Label
            {
                Text = "空闲",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(10F, FontStyle.Bold),
                AutoSize = false,
                TextAlign = ContentAlignment.MiddleRight,
                Size = new Size(130, 22),
                Location = new Point(146, 11)
            };
            _rxBar.Controls.Add(_dotRx);
            _rxBar.Controls.Add(_lblRxName);
            _rxBar.Controls.Add(_lblRxTime);
            _txBar.Controls.Add(_dotTx);
            _txBar.Controls.Add(_txName);
            _txBar.Controls.Add(_lblTxTime);
            c3.Controls.Add(_rxBar);
            c3.Controls.Add(_txBar);
            c3.Controls.Add(new Label
            {
                Text = "接收：热点收到手台的射频语音\r\n发射：网络语音下发到热点，正在发到射频",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8F),
                AutoSize = false,
                Size = new Size(288, 38),
                Location = new Point(16, 144)
            });

            left.Controls.Add(c3);
            left.Controls.Add(c2);
            left.Controls.Add(c1);
            // dock order: fill first added last
            c1.Dock = DockStyle.Top; c2.Dock = DockStyle.Top; c3.Dock = DockStyle.Fill;
            left.Controls.SetChildIndex(c3, 0);
            left.Controls.SetChildIndex(c2, 1);
            left.Controls.SetChildIndex(c1, 2);

            var right = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(14, 0, 0, 0) };

            var gridCard = new Card { Dock = DockStyle.Top, Height = 226 };
            var gridTitle = new Label
            {
                Text = "通联记录",
                Font = Theme.Ui(9.5F, FontStyle.Bold),
                ForeColor = Theme.Text,
                AutoSize = true,
                Location = new Point(14, 10)
            };
            _grid = new DataGridView
            {
                Dock = DockStyle.Fill,
                BackgroundColor = Theme.Card,
                BorderStyle = BorderStyle.None,
                GridColor = Theme.Border,
                EnableHeadersVisualStyles = false,
                RowHeadersVisible = false,
                AllowUserToAddRows = false,
                AllowUserToResizeRows = false,
                ReadOnly = true,
                SelectionMode = DataGridViewSelectionMode.FullRowSelect,
                MultiSelect = false,
                AutoSizeColumnsMode = DataGridViewAutoSizeColumnsMode.Fill,
                ColumnHeadersHeight = 40,
                RowTemplate = { Height = 34 },
                Font = Theme.Ui(11F)
            };
            _grid.ColumnHeadersDefaultCellStyle.BackColor = Theme.CardAlt;
            _grid.ColumnHeadersDefaultCellStyle.ForeColor = Theme.Muted;
            _grid.ColumnHeadersDefaultCellStyle.SelectionBackColor = Theme.CardAlt;
            _grid.ColumnHeadersDefaultCellStyle.Font = Theme.Ui(10F);
            _grid.DefaultCellStyle.BackColor = Theme.Card;
            _grid.DefaultCellStyle.ForeColor = Theme.Text;
            _grid.DefaultCellStyle.SelectionBackColor = Theme.Sel;
            _grid.DefaultCellStyle.SelectionForeColor = Theme.Text;
            _grid.Columns.Add("t", "时间");
            _grid.Columns.Add("call", "呼号");
            _grid.Columns.Add("tg", "目标");
            _grid.Columns.Add("src", "来源");
            _grid.Columns["t"].FillWeight = 18;
            _grid.Columns["call"].FillWeight = 26;
            _grid.Columns["call"].DefaultCellStyle.Font = Theme.Ui(11F, FontStyle.Bold);
            _grid.Columns["tg"].FillWeight = 32;
            _grid.Columns["src"].FillWeight = 24;
            gridTitle.Dock = DockStyle.Left;
            gridTitle.AutoSize = false;
            gridTitle.Width = 220;
            gridTitle.TextAlign = ContentAlignment.MiddleLeft;
            var gridHead = new Panel { Dock = DockStyle.Top, Height = 34, BackColor = Theme.Card };
            gridHead.Controls.Add(gridTitle);
            gridCard.Padding = new Padding(12, 6, 12, 12);
            gridCard.Controls.Add(_grid);
            gridCard.Controls.Add(gridHead);

            // ---------- 最近通联：左右两栏（左=上一条，右=最近），和手机端一致 ----------
            var recentCard = new Card { Dock = DockStyle.Top, Height = 216 };
            var recTitle = new Label
            {
                Text = "最近通联",
                Font = Theme.Ui(9.5F, FontStyle.Bold),
                ForeColor = Theme.Text,
                AutoSize = false,
                Dock = DockStyle.Left,
                Width = 160,
                TextAlign = ContentAlignment.MiddleLeft
            };
            var recHead = new Panel { Dock = DockStyle.Top, Height = 32, BackColor = Theme.Card };
            recHead.Controls.Add(recTitle);

            var rcPrev = new Panel { Location = new Point(16, 38), Size = new Size(352, 168), BackColor = Theme.Card };
            var rcNow = new Panel { Location = new Point(392, 38), Size = new Size(700, 168), BackColor = Theme.Card, Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right };

            var tagPrev = new Label
            {
                Text = "上一条", Font = Theme.Ui(8.5F), ForeColor = Theme.Muted,
                AutoSize = false, Width = 200, Height = 18, Location = new Point(0, 0),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rc2Call = new Label
            {
                Text = "—", Font = Theme.Ui(20F, FontStyle.Bold), ForeColor = Theme.Text,
                AutoSize = false, Width = 340, Height = 34, Location = new Point(0, 18),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rc2Id = new Label
            {
                Text = "DMR ID —", Font = Theme.Ui(10F), ForeColor = Theme.Accent,
                AutoSize = false, Width = 340, Height = 22, Location = new Point(2, 56),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rc2Where = new Label
            {
                Text = "城市 —", Font = Theme.Ui(9.5F), ForeColor = Theme.Muted,
                AutoSize = false, Width = 344, Height = 38, Location = new Point(2, 80)
            };
            _rc2Meta = new Label
            {
                Text = "还没有上一条", Font = Theme.Ui(9F), ForeColor = Theme.Muted,
                AutoSize = false, Width = 340, Height = 40, Location = new Point(2, 122)
            };
            rcPrev.Controls.Add(tagPrev);
            rcPrev.Controls.Add(_rc2Call);
            rcPrev.Controls.Add(_rc2Id);
            rcPrev.Controls.Add(_rc2Where);
            rcPrev.Controls.Add(_rc2Meta);

            var rcDiv = new Panel
            {
                Location = new Point(376, 44), Size = new Size(1, 156),
                BackColor = Theme.Sel, Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Bottom
            };

            var tagNow = new Label
            {
                Text = "最近", Font = Theme.Ui(8.5F), ForeColor = Theme.Accent,
                AutoSize = false, Width = 200, Height = 18, Location = new Point(0, 0),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rcCall = new Label
            {
                Text = "—", Font = Theme.Ui(26F, FontStyle.Bold), ForeColor = Theme.Text,
                AutoSize = false, Height = 42, Location = new Point(0, 16),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rcId = new Label
            {
                Text = "DMR ID —", Font = Theme.Ui(11F), ForeColor = Theme.Accent,
                AutoSize = false, Height = 22, Location = new Point(2, 60),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rcWhere = new Label
            {
                Text = "城市 —", Font = Theme.Ui(11F), ForeColor = Theme.Muted,
                AutoSize = false, Height = 38, Location = new Point(2, 84)
            };
            _rcPos = new Label
            {
                Text = "位置 —", Font = Theme.Ui(10F), ForeColor = Theme.Muted,
                AutoSize = false, Height = 22, Location = new Point(2, 122),
                TextAlign = ContentAlignment.MiddleLeft
            };
            _rcMeta = new Label
            {
                Text = "等待接收…", Font = Theme.Ui(9F), ForeColor = Theme.Muted,
                AutoSize = false, Height = 20, Location = new Point(2, 144),
                TextAlign = ContentAlignment.MiddleLeft
            };
            rcNow.Controls.Add(tagNow);
            rcNow.Controls.Add(_rcCall);
            rcNow.Controls.Add(_rcId);
            rcNow.Controls.Add(_rcWhere);
            rcNow.Controls.Add(_rcPos);
            rcNow.Controls.Add(_rcMeta);
            rcNow.Resize += (s, e) =>
            {
                _rcCall.Width = rcNow.Width - 4;
                _rcId.Width = rcNow.Width - 4;
                _rcWhere.Width = rcNow.Width - 4;
                _rcPos.Width = rcNow.Width - 4;
                _rcMeta.Width = rcNow.Width - 4;
            };

            recentCard.Padding = new Padding(12, 6, 12, 12);
            recentCard.Controls.Add(rcPrev);
            recentCard.Controls.Add(rcDiv);
            recentCard.Controls.Add(rcNow);
            recentCard.Controls.Add(recHead);

            // ---------- 运行日志：常驻 ----------
            var logCard = new Card { Dock = DockStyle.Fill };
            var logTitle = new Label
            {
                Text = "运行日志",
                Font = Theme.Ui(9.5F, FontStyle.Bold),
                ForeColor = Theme.Text,
                AutoSize = true,
                Location = new Point(14, 10)
            };
            var tools = new FlowLayoutPanel
            {
                Dock = DockStyle.Right,
                FlowDirection = FlowDirection.RightToLeft,
                WrapContents = false,
                AutoSize = true,
                AutoSizeMode = AutoSizeMode.GrowAndShrink,
                BackColor = Theme.Card,
                Padding = new Padding(0, 6, 0, 0)
            };
            _chkScroll = new CheckBox
            {
                Text = "自动滚动",
                Checked = true,
                ForeColor = Theme.Muted,
                AutoSize = true,
                Visible = false,
                Margin = new Padding(8, 4, 0, 0)
            };
            var btnLogWin = Ui.Button("放大", Theme.CardAlt, Theme.Muted, 64, 26);
            btnLogWin.Margin = new Padding(8, 0, 0, 0);
            btnLogWin.Click += (s, e) => ShowLogWindow();
            tools.Controls.Add(btnLogWin);
            tools.Controls.Add(_chkScroll);

            _log = new RichTextBox
            {
                Dock = DockStyle.Fill,
                BackColor = Theme.Sunken,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.None,
                Font = Theme.Mono(9F),
                ReadOnly = true,
                DetectUrls = false,
                ScrollBars = RichTextBoxScrollBars.Vertical
            };
            logTitle.Dock = DockStyle.Left;
            logTitle.AutoSize = false;
            logTitle.Width = 160;
            logTitle.TextAlign = ContentAlignment.MiddleLeft;
            var logHead = new Panel { Dock = DockStyle.Top, Height = 30, BackColor = Theme.Card };
            logHead.Controls.Add(logTitle);
            logHead.Controls.Add(tools);
            logCard.Padding = new Padding(12, 6, 12, 12);
            logCard.Controls.Add(_log);
            logCard.Controls.Add(logHead);

            right.Controls.Add(logCard);
            right.Controls.Add(recentCard);
            right.Controls.Add(gridCard);
            gridCard.Dock = DockStyle.Top;
            recentCard.Dock = DockStyle.Top;
            logCard.Dock = DockStyle.Fill;
            right.Controls.SetChildIndex(logCard, 0);
            right.Controls.SetChildIndex(recentCard, 1);
            right.Controls.SetChildIndex(gridCard, 2);
            recentCard.Margin = new Padding(0, 0, 0, 12);
            gridCard.Margin = new Padding(0, 0, 0, 12);

            _pageDash.Controls.Add(right);
            _pageDash.Controls.Add(left);
            Controls.Add(_pageDash);
        }

        // ---------- APRS-IS 上传 ----------

        void BuildAprs()
        {
            _pageAprs = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(16), Visible = false };

            var card = new Card { Dock = DockStyle.Top, Height = 500 };
            AddCardTitle(card, "APRS-IS 上传  ·  把热点位置和状态发到 aprs.fi");

            int y = 40;
            const int C1 = 190, C2 = 660;
            _chkAprs = new CheckBox
            {
                Text = "启用 APRS 上传（面板启动后自动连）",
                ForeColor = Theme.Text,
                AutoSize = true,
                Location = new Point(C1, y - 4)
            };
            card.Controls.Add(_chkAprs);
            y += 30;

            _txtAprsHost = AddFieldAt(card, C1, y, "APRS-IS 服务器", 200);
            _txtAprsPort = AddFieldAt(card, C2, y, "端口", 100);
            y += 36;
            _txtAprsCall = AddFieldAt(card, C1, y, "呼号（含 SSID）", 200);
            _txtAprsPass = AddFieldAt(card, C2, y, "Passcode", 100);
            y += 36;
            _txtAprsLat = AddFieldAt(card, C1, y, "纬度", 120);
            _txtAprsLon = AddFieldAt(card, C2, y, "经度", 120);
            y += 36;
            _txtAprsComment = AddFieldAt(card, C1, y, "备注（可留空）", 200);
            _txtAprsMin = AddFieldAt(card, C2, y, "上传间隔（分钟）", 100);
            y += 36;

            _cboAprsSrc = AddComboAt(card, C1, y, "位置来源", 200);
            _cboAprsSrc.Items.AddRange(new object[] { "固定坐标", "系统定位（GPS，每次发送前刷新）" });
            _cboAprsSrc.SelectedIndex = 0;
            y += 40;

            _chkAprsQso = new CheckBox
            {
                Text = "通联时也上传（收到新呼号发一条 >RX 摘要，同一个呼号 60 秒内只发一次）",
                ForeColor = Theme.Text,
                Checked = true,
                AutoSize = true,
                Location = new Point(C1, y)
            };
            card.Controls.Add(_chkAprsQso);
            y += 34;

            var btnPass = Ui.Button("自动算 Passcode", Theme.CardAlt, Theme.Text, 140, 32);
            btnPass.Location = new Point(C1, y);
            btnPass.Click += (s, e) =>
            {
                string c = (_txtAprsCall.Text ?? "").Trim();
                if (c.Length == 0) { MessageBox.Show(this, "先填呼号，例如 BG7ABC-10。"); return; }
                _txtAprsPass.Text = AprsClient.PasscodeOf(c).ToString();
                AprsLog("按 " + c.Split('-')[0] + " 算出 passcode = " + _txtAprsPass.Text);
            };

            var btnPrev = Ui.Button("看报文", Theme.CardAlt, Theme.Text, 84, 32);
            btnPrev.Location = new Point(C1 + 148, y);
            btnPrev.Click += (s, e) =>
            {
                var c = ReadAprsFromUi();
                AprsLog("将要发送：");
                AprsLog("  " + c.PositionPacket());
                AprsLog("  " + c.StatusPacket());
            };

            _btnAprsStart = Ui.Button("开始上传", Theme.Green, Color.White, 108, 32);
            _btnAprsStart.Location = new Point(C1 + 240, y);
            _btnAprsStart.Click += (s, e) => StartAprs();

            _btnAprsStop = Ui.Button("停止", Theme.CardAlt, Theme.Text, 72, 32);
            _btnAprsStop.Location = new Point(C1 + 356, y);
            _btnAprsStop.Click += (s, e) => StopAprs();

            var btnSave = Ui.Button("保存设置", Theme.Accent, Color.White, 104, 32);
            btnSave.Location = new Point(C1 + 436, y);
            btnSave.Click += (s, e) => { SaveAprsToIni(); Info("APRS 设置已保存"); };

            card.Controls.Add(btnPass);
            card.Controls.Add(btnPrev);
            card.Controls.Add(_btnAprsStart);
            card.Controls.Add(_btnAprsStop);
            card.Controls.Add(btnSave);
            y += 42;

            _lblAprsState = new Label
            {
                Text = "状态：未启动",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(9F, FontStyle.Bold),
                AutoSize = false,
                Size = new Size(420, 22),
                Location = new Point(C1, y)
            };
            _lblAprsLast = new Label
            {
                Text = "上次上传：—",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = false,
                Size = new Size(320, 22),
                Location = new Point(C1 + 430, y + 1)
            };
            card.Controls.Add(_lblAprsState);
            card.Controls.Add(_lblAprsLast);
            y += 30;

            var hint = new Label
            {
                Text = "说明：登录格式 user 呼号 pass 校验码 vers MMDVM-Panel；Passcode 按基础呼号（去掉 -SSID）算，可用上面「自动算 Passcode」。\r\n" +
                       "上传内容：位置包（!纬度/经度&备注）+ 状态包（>备注 online）按间隔重复，同时保活；勾上「通联时也上传」后，收到新呼号再发一条 >RX 摘要。\r\n" +
                       "位置来源选「系统定位」会跟随 Windows 定位，取不到时自动退回上面的固定坐标；坐标留空就只发状态、不暴露位置。频率取配置里的发射频率。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = false,
                Size = new Size(1000, 62),
                Location = new Point(20, y)
            };
            card.Controls.Add(hint);
            card.Height = y + 72;

            var logCard = new Card { Dock = DockStyle.Fill };
            var aprsLogTitle = new Label
            {
                Text = "APRS 报文日志",
                Font = Theme.Ui(9F, FontStyle.Bold),
                ForeColor = Theme.Muted,
                AutoSize = false,
                Dock = DockStyle.Left,
                Width = 200,
                TextAlign = ContentAlignment.MiddleLeft
            };
            var aprsLogHead = new Panel { Dock = DockStyle.Top, Height = 30, BackColor = Theme.Card };
            aprsLogHead.Controls.Add(aprsLogTitle);
            _aprsLog = new RichTextBox
            {
                Dock = DockStyle.Fill,
                BackColor = Theme.Sunken,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.None,
                Font = Theme.Mono(9F),
                ReadOnly = true,
                DetectUrls = false,
                ScrollBars = RichTextBoxScrollBars.Vertical
            };
            logCard.Padding = new Padding(12, 6, 12, 12);
            logCard.Controls.Add(_aprsLog);
            logCard.Controls.Add(aprsLogHead);

            _pageAprs.Controls.Add(card);
            _pageAprs.Controls.Add(logCard);
            _pageAprs.Controls.SetChildIndex(logCard, 0);
            _pageAprs.Controls.SetChildIndex(card, 1);
            card.Margin = new Padding(0, 0, 0, 12);
            Controls.Add(_pageAprs);

            _aprs = new AprsClient();
            _aprs.Log = AprsLog;
            _aprs.State = AprsState;
            LoadAprsFromIni();
        }

        void AprsLog(string line)
        {
            if (_aprsLog == null) return;
            try
            {
                if (_aprsLog.InvokeRequired)
                {
                    try { _aprsLog.BeginInvoke((Action)(() => AprsLog(line))); } catch { }
                    return;
                }
                if (_aprsLog.Lines.Length > 800) _aprsLog.Clear();
                _aprsLog.AppendText(DateTime.Now.ToString("HH:mm:ss") + "  " + line + "\r\n");
                _aprsLog.SelectionStart = _aprsLog.TextLength;
                _aprsLog.ScrollToCaret();
            }
            catch { }
        }

        void AprsState(bool online, string text)
        {
            if (IsDisposed) return;
            try
            {
                BeginInvoke((Action)(() =>
                {
                    if (_lblAprsState == null) return;
                    _lblAprsState.Text = "状态：" + text;
                    _lblAprsState.ForeColor = online ? Theme.Green : Theme.Amber;
                }));
            }
            catch { }
        }

        void RefreshAprsUi()
        {
            if (_lblAprsLast == null) return;
            DateTime t = _aprs == null ? DateTime.MinValue : _aprs.LastSend;
            _lblAprsLast.Text = t == DateTime.MinValue ? "上次上传：—" : "上次上传：" + t.ToString("HH:mm:ss");
            _lblAprsState.Text = "状态：" + (_aprs != null && _aprs.Running ? (_aprs.Online ? "已连上 APRS-IS" : "连接中…") : "未启动");
            _lblAprsState.ForeColor = (_aprs != null && _aprs.Online) ? Theme.Green : Theme.Muted;
        }

        AprsClient ReadAprsFromUi()
        {
            var c = new AprsClient();
            c.Host = string.IsNullOrEmpty(_txtAprsHost.Text.Trim()) ? "rotate.aprs2.net" : _txtAprsHost.Text.Trim();
            int p;
            c.Port = int.TryParse(_txtAprsPort.Text.Trim(), out p) ? p : 14580;
            c.Call = _txtAprsCall.Text.Trim();
            c.Pass = _txtAprsPass.Text.Trim();
            double d;
            c.Lat = double.TryParse(_txtAprsLat.Text.Trim(), out d) ? d : 0;
            c.Lon = double.TryParse(_txtAprsLon.Text.Trim(), out d) ? d : 0;
            c.Comment = _txtAprsComment.Text.Trim();
            c.Freq = _ini.Get("Info", "TXFrequency");
            int m;
            c.IntervalMin = int.TryParse(_txtAprsMin.Text.Trim(), out m) && m > 0 ? m : 10;
            c.UseGps = _cboAprsSrc.SelectedIndex == 1;
            int si;
            c.StatusIntervalMin = int.TryParse(_ini.Get("APRS", "StatusInterval"), out si) && si > 0 ? si : 60;
            c.SendQso = _chkAprsQso.Checked;
            return c;
        }

        void StartAprs()
        {
            var c = ReadAprsFromUi();
            if (c.Call.Length == 0) { MessageBox.Show(this, "APRS 呼号不能为空。热点的呼号加个 SSID，例如 BG7ABC-10。"); return; }
            if (c.Pass.Length == 0) { MessageBox.Show(this, "Passcode 不能为空，点「自动算 Passcode」即可。"); return; }
            StopAprs();
            _aprs = c;
            _aprs.Log = AprsLog;
            _aprs.State = AprsState;
            if (c.UseGps)
            {
                double la, lo;
                if (WinGps.TryGet(out la, out lo))
                {
                    c.Lat = la; c.Lon = lo;
                    AprsLog("已取到系统定位：" + la.ToString("0.0000") + ", " + lo.ToString("0.0000")
                        + "（每次发位置包前会自动刷新）");
                }
                else
                {
                    AprsLog("系统定位暂时不可用，先把固定坐标 " + c.Lat.ToString("0.0000")
                            + ", " + c.Lon.ToString("0.0000") + " 作为初值，取到定位后自动切换");
                }
            }
            _aprs.Start();
            SaveAprsToIni();
            AprsLog("开始上传：" + c.Call + " → " + c.Host + ":" + c.Port + "，间隔 " + c.IntervalMin + " 分钟");
            RefreshAprsUi();
        }

        void StopAprs()
        {
            if (_aprs != null) _aprs.Stop();
            RefreshAprsUi();
        }

        void LoadAprsFromIni()
        {
            if (_txtAprsHost == null) return;
            _txtAprsHost.Text = _ini.Get("APRS", "Host", "rotate.aprs2.net");
            _txtAprsPort.Text = _ini.Get("APRS", "Port", "14580");
            string call = _ini.Get("APRS", "Call");
            if (call.Length == 0)
            {
                string baseCall = _ini.Get("General", "Callsign");
                call = baseCall.Length > 0 ? baseCall + "-10" : "";
            }
            _txtAprsCall.Text = call;
            string pass = _ini.Get("APRS", "Pass");
            if (pass.Length == 0 && call.Length > 0) pass = AprsClient.PasscodeOf(call).ToString();
            _txtAprsPass.Text = pass;
            _txtAprsLat.Text = _ini.Get("APRS", "Lat");
            _txtAprsLon.Text = _ini.Get("APRS", "Lon");
            _txtAprsComment.Text = _ini.Get("APRS", "Comment", "MMDVM DMR");
            _txtAprsMin.Text = _ini.Get("APRS", "Interval", "10");
            _chkAprs.Checked = _ini.Get("APRS", "Enable") == "1";
            _cboAprsSrc.SelectedIndex = _ini.Get("APRS", "Source") == "gps" ? 1 : 0;
            _chkAprsQso.Checked = _ini.Get("APRS", "Qso", "1") == "1";
        }

        void SaveAprsToIni()
        {
            if (_txtAprsHost == null) return;
            _ini.Set("APRS", "Enable", _chkAprs.Checked ? "1" : "0");
            _ini.Set("APRS", "Host", _txtAprsHost.Text.Trim());
            _ini.Set("APRS", "Port", _txtAprsPort.Text.Trim());
            _ini.Set("APRS", "Call", _txtAprsCall.Text.Trim());
            _ini.Set("APRS", "Pass", _txtAprsPass.Text.Trim());
            _ini.Set("APRS", "Lat", _txtAprsLat.Text.Trim());
            _ini.Set("APRS", "Lon", _txtAprsLon.Text.Trim());
            _ini.Set("APRS", "Comment", _txtAprsComment.Text.Trim());
            _ini.Set("APRS", "Interval", _txtAprsMin.Text.Trim());
            _ini.Set("APRS", "Source", _cboAprsSrc.SelectedIndex == 1 ? "gps" : "fix");
            _ini.Set("APRS", "Qso", _chkAprsQso.Checked ? "1" : "0");
            try { _ini.Save(); } catch (Exception ex) { Warn("APRS 设置写进 MMDVM.ini 失败：" + ex.Message); }
        }

        // ---------- 关于 / 更新 ----------

        void BuildAbout()
        {
            _pageAbout = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(16), Visible = false };

            // 支持本项目：贴底的窄卡，主界面零改动、不影响任何功能
            var sup = new Card { Dock = DockStyle.Bottom, Height = 116 };
            AddCardTitle(sup, "支持本项目");
            var lblSup = new Label
            {
                Text = "免费的，没有广告、没有统计 SDK。觉得好用请我喝杯咖啡，功能一点不减。",
                ForeColor = Theme.Text,
                Font = Theme.Ui(9.5F),
                AutoSize = false,
                Size = new Size(720, 40),
                Location = new Point(20, 38)
            };
            sup.Controls.Add(lblSup);

            var btnQr = Ui.Button("查看赞赏码", Theme.Accent, Color.White, 118, 34);
            btnQr.Location = new Point(760, 40);
            btnQr.Click += (s, e) => ShowDonateQr();
            sup.Controls.Add(btnQr);

            _lblSponsor = new Label
            {
                Text = "赞助商：暂无。这一格留给第一家——无线电相关的店铺、天线品牌、写频服务都行，位置很小，不改变任何功能。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(9F),
                AutoSize = false,
                Size = new Size(980, 24),
                Location = new Point(20, 80)
            };
            sup.Controls.Add(_lblSponsor);
            LoadSponsors();
            _pageAbout.Controls.Add(sup);

            var card = new Card { Dock = DockStyle.Fill, AutoScroll = true };
            AddCardTitle(card, "关于 MMDVM 控制台");

            var lbl = new Label
            {
                ForeColor = Theme.Text,
                Font = Theme.Ui(9.5F),
                AutoSize = true,
                MaximumSize = new Size(1000, 0),
                Location = new Point(20, 44),
                Text =
                    "MMDVM 控制台  v" + AppVersion + "　·　构建 " + DateTime.Now.ToString("yyyy-MM-dd") +
                    "　·　Windows / .NET Framework 4.8\r\n\r\n" +
                    "这是什么\r\n" +
                    "  MMDVMHost（20200630）的图形外壳：启动/停止主机、改配置、看通联记录与日志；串口可以是蓝牙 SPP 出来的虚拟串口，\r\n" +
                    "  所以板子蓝牙连着电脑也能跑。主机程序已内嵌在 exe 里，单文件即用；配置、服务器表、呼号库、日志都在\r\n" +
                    "  %LOCALAPPDATA%\\MMDVM控制台，exe 旁边不会多出任何文件。\r\n\r\n" +
                    "主要功能\r\n" +
                    "  · 仪表盘：连接状态、串口、频率、主服务器、通联记录、实时日志\r\n" +
                    "  · 配置：呼号 / DMR ID / 串口 / 频率 / 主服务器下拉 / 端口 / 密码，保存后重启生效\r\n" +
                    "  · 服务器与数据：内置 28 台 BM 主机 + 在线更新、筛选、只看在线、62031 探测、呼号库下载\r\n" +
                    "  · 远程控制：切 DMR / Idle、锁定发射、启停进程；右上角「自动识别」串口、打开 ini / 日志\r\n\r\n" +
                    "在线更新与仓库\r\n" +
                    "  更新按文件清单比对，只替换真正变了的文件，MMDVM.ini、日志、呼号库都不会被覆盖；目录缺文件会自动补齐。\r\n" +
                    "  github.com/" + UpdateRepo + "　（右侧按钮直达，发布页另有「完整包」压缩包，新电脑解压即用）"
            };
            card.Controls.Add(lbl);

            int y = lbl.Bottom + 14;
            var btnCheck = Ui.Button("检查更新", Theme.Accent, Color.White, 118, 34);
            btnCheck.Location = new Point(20, y);
            btnCheck.Click += (s, e) => CheckUpdate();

            var btnPage = Ui.Button("打开发布页", Theme.CardAlt, Theme.Text, 118, 34);
            btnPage.Location = new Point(148, y);
            btnPage.Click += (s, e) => OpenUrl(ReleasesPage);

            var btnRepo = Ui.Button("打开仓库", Theme.CardAlt, Theme.Text, 108, 34);
            btnRepo.Location = new Point(276, y);
            btnRepo.Click += (s, e) => OpenUrl("https://github.com/" + UpdateRepo);

            var btnCopy = Ui.Button("复制更新地址", Theme.CardAlt, Theme.Text, 128, 34);
            btnCopy.Location = new Point(394, y);
            btnCopy.Click += (s, e) =>
            {
                try { Clipboard.SetText(UpdateApi); Info("更新服务器地址已复制"); } catch { }
            };

            var btnPkg = Ui.Button("下载完整包", Theme.CardAlt, Theme.Text, 118, 34);
            btnPkg.Location = new Point(532, y);
            btnPkg.Click += (s, e) =>
            {
                string u = _pkgUrl.Length > 0 ? _pkgUrl : ReleasesPage + "/latest";
                OpenUrl(u);
            };

            var btnCfgDir = Ui.Button("打开配置目录", Theme.CardAlt, Theme.Text, 118, 34);
            btnCfgDir.Location = new Point(660, y);
            btnCfgDir.Click += (s, e) => OpenPath(_baseDir);

            card.Controls.Add(btnCheck);
            card.Controls.Add(btnPage);
            card.Controls.Add(btnRepo);
            card.Controls.Add(btnCopy);
            card.Controls.Add(btnPkg);
            card.Controls.Add(btnCfgDir);

            _lblUpd = new Label
            {
                Text = "当前版本 v" + AppVersion + "，点「检查更新」查看有没有新版本。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(11F),
                AutoSize = false,
                Size = new Size(900, 26),
                Location = new Point(20, y + 48)
            };
            card.Controls.Add(_lblUpd);

            _pageAbout.Controls.Add(card);
            Controls.Add(_pageAbout);
        }

        void ShowDonateQr()
        {
            var f = new Form
            {
                Text = "请我喝杯咖啡 · 微信赞赏码",
                ClientSize = new Size(360, 470),
                FormBorderStyle = FormBorderStyle.FixedDialog,
                MaximizeBox = false, MinimizeBox = false,
                StartPosition = FormStartPosition.CenterParent,
                BackColor = Theme.Bg, ShowIcon = false, ShowInTaskbar = false,
                Font = Theme.Ui(9.5F)
            };
            try
            {
                var asm = System.Reflection.Assembly.GetExecutingAssembly();
                using (var st = asm.GetManifestResourceStream("qr_donate.png"))
                {
                    if (st != null)
                    {
                        // 先把流读成独立 Bitmap，资源流关掉后 PictureBox 仍可用
                        Bitmap bmp;
                        using (var tmp = Image.FromStream(st)) bmp = new Bitmap(tmp);
                        var pb = new PictureBox
                        {
                            Image = bmp,
                            SizeMode = PictureBoxSizeMode.Zoom,
                            Location = new Point(30, 16),
                            Size = new Size(300, 300)
                        };
                        f.Controls.Add(pb);
                    }
                }
            }
            catch { }
            f.Controls.Add(new Label
            {
                Text = "微信扫码，或截图后用「扫一扫 · 相册」识别。\r\n金额随意，五块十块都算。",
                ForeColor = Theme.Muted, Font = Theme.Ui(9.5F),
                AutoSize = false, Size = new Size(320, 48), Location = new Point(20, 322),
                TextAlign = ContentAlignment.MiddleCenter
            });
            var ok = Ui.Button("关闭", Theme.CardAlt, Theme.Text, 100, 32);
            ok.Location = new Point(130, 386);
            ok.Click += (s, e) => f.Close();
            f.Controls.Add(ok);
            f.ShowDialog(this);
        }

        // 赞助商名单：docs/sponsors.json（远程），拉不到就保持「暂无」
        void LoadSponsors()
        {
            var t = new Thread(() =>
            {
                try
                {
                    ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
                    string u = "https://raw.githubusercontent.com/" + UpdateRepo + "/main/docs/sponsors.json";
                    string json = "";
                    using (var wc = new System.Net.WebClient())
                    {
                        wc.Encoding = System.Text.Encoding.UTF8;
                        wc.Headers.Add("User-Agent", "MMDVM-Panel");
                        json = wc.DownloadString(u);
                    }
                    var names = new List<string>();
                    int i = json.IndexOf("\"sponsors\"");
                    if (i > 0)
                    {
                        int s = json.IndexOf('[', i), e2 = json.LastIndexOf(']');
                        if (s > 0 && e2 > s)
                        {
                            string arr = json.Substring(s, e2 - s);
                            var parts = arr.Split('{');
                            for (int k = 1; k < parts.Length && names.Count < 3; k++)
                            {
                                int n = parts[k].IndexOf("\"name\"");
                                if (n < 0) continue;
                                int q1 = parts[k].IndexOf('"', n + 6);
                                if (q1 < 0) continue;
                                int q2 = parts[k].IndexOf('"', q1 + 1);
                                if (q2 < 0) continue;
                                string nm = parts[k].Substring(q1 + 1, q2 - q1 - 1).Trim();
                                if (nm.Length > 0) names.Add(nm);
                            }
                        }
                    }
                    string text = names.Count == 0
                        ? "赞助商：暂无。这一格留给第一家——无线电相关的店铺、天线品牌、写频服务都行，位置很小，不改变任何功能。"
                        : "赞助商：" + string.Join("　·　", names.ToArray()) + "（感谢支持，位置很小，不改变任何功能）";
                    if (_lblSponsor != null)
                        Invoke((MethodInvoker)(() => { _lblSponsor.Text = text; }));
                }
                catch { }
            });
            t.IsBackground = true;
            t.Start();
        }

        void OpenUrl(string url)
        {
            try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); }
            catch (Exception ex) { Warn("打不开链接：" + ex.Message); }
        }

        void UpdText(string text, Color color)
        {
            if (_lblUpd == null) return;
            _lblUpd.Text = text;
            _lblUpd.ForeColor = color;
        }

        void CheckUpdate()
        {
            UpdText("正在连接更新服务器…", Theme.Muted);
            var t = new Thread(() =>
            {
                try
                {
                    try { ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072; } catch { }
                    string tag = "", body = "";
                    var files = new List<UpdFile>();

                    // 1) 先读组件清单：走发布页资产直链，不占用接口额度，也不怕被限流
                    string manUrl = "https://github.com/" + UpdateRepo + "/releases/latest/download/update-manifest.json";
                    try { LoadManifest(manUrl, files); }
                    catch (Exception me) { Invoke((MethodInvoker)(() => Info("组件清单暂时读不到：" + me.Message))); }

                    // 2) 顺手取一下版本说明（拿不到也不影响更新）
                    try
                    {
                        string json;
                        using (var wc = new WebClient())
                        {
                            wc.Headers.Add("User-Agent", "MMDVMPanel");
                            wc.Headers.Add("Accept", "application/vnd.github+json");
                            json = wc.DownloadString(UpdateApi);
                        }
                        var mBody = Regex.Match(json, "\"body\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
                        body = mBody.Success ? Unescape(mBody.Groups[1].Value) : "";
                        if (files.Count == 0)
                        {
                            var mTag = Regex.Match(json, "\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
                            if (mTag.Success) tag = mTag.Groups[1].Value;
                        }
                    }
                    catch { }

                    // 3) 清单没读到就退回单文件更新（只换面板 exe）
                    if (files.Count > 0)
                    {
                        if (_manVer.Length > 0) tag = "v" + _manVer;
                    }
                    else
                    {
                        if (tag.Length == 0) tag = LatestTagByRedirect();
                        var f1 = new UpdFile();
                        f1.Name = "MMDVMPanel.exe";
                        f1.Url = "https://github.com/" + UpdateRepo + "/releases/download/" + tag + "/MMDVMPanel.exe";
                        f1.Where = "app"; f1.Size = 20000;
                        files.Add(f1);
                        Invoke((MethodInvoker)(() => Info("没读到组件清单，改为只更新面板 exe")));
                    }

                    string latest = tag.TrimStart('v', 'V');
                    if (body.Length > 1200) body = body.Substring(0, 1200) + "…";

                    // 逐个文件比对：缺失或哈希不同才需要更新
                    var need = new List<UpdFile>();
                    foreach (var f in files)
                        if (NeedUpdate(f)) need.Add(f);

                    if (need.Count == 0)
                    {
                        Invoke((MethodInvoker)(() =>
                        {
                            UpdText("已是最新版本 v" + AppVersion + "（全部 " + files.Count + " 个组件都与服务器一致）", Theme.Green);
                            MessageBox.Show(this, "当前版本 v" + AppVersion + "，已经是最新的了。\r\n" +
                                "面板、主机、服务器表、呼号库等 " + files.Count + " 个组件都与服务器一致。",
                                "检查更新", MessageBoxButtons.OK, MessageBoxIcon.Information);
                        }));
                        return;
                    }

                    Invoke((MethodInvoker)(() =>
                    {
                        bool sameVer = CompareVer(latest, AppVersion) <= 0;
                        UpdText((sameVer ? "组件校验：需要修复/更新 " : "发现 " + tag + "：需要更新 ") + need.Count + " 个文件", Theme.Accent);
                        string list = "";
                        foreach (var f in need) list += "  · " + f.Name + (File.Exists(Path.Combine(LocalBase(f), f.Name)) ? "" : "（缺失，将补上）") + "\r\n";
                        string head = sameVer
                            ? "版本：v" + AppVersion + "（与服务器同版本，个别文件不一致）\r\n\r\n"
                            : "当前版本：v" + AppVersion + "\r\n最新版本：" + tag + "\r\n\r\n" + (body.Length > 0 ? body + "\r\n\r\n" : "");
                        string msg = head +
                                     "需要更新 " + need.Count + " 个文件：\r\n" + list +
                                     "\r\n其余文件保持原样，MMDVM.ini 和日志不会被覆盖。\r\n" +
                                     "是否现在下载并更新？面板会自动关闭，替换完成后自动重开。";
                        var r = MessageBox.Show(this, msg, sameVer ? "组件需要更新" : "发现新版本 " + tag, MessageBoxButtons.YesNo, MessageBoxIcon.Question);
                        if (r != DialogResult.Yes) return;
                        DoBatchUpdate(need, tag);
                    }));
                }
                catch (Exception ex)
                {
                    Invoke((MethodInvoker)(() =>
                    {
                        UpdText("检查更新失败：" + ex.Message, Theme.Red);
                        MessageBox.Show(this, "连不上更新服务器：\r\n" + ex.Message + "\r\n\r\n可以点「下载完整包」或「打开发布页」手动下载。",
                            "检查更新失败", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                    }));
                }
            });
            t.IsBackground = true;
            t.Start();
        }

        // 从发布页 JSON 里按文件名后缀找资产下载地址
        static string AssetUrl(string json, string suffix)
        {
            foreach (Match m in Regex.Matches(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]+)\""))
            {
                string u = m.Groups[1].Value;
                if (u.EndsWith(suffix, StringComparison.OrdinalIgnoreCase)) return u;
            }
            return "";
        }

        // 读取 update-manifest.json：{version, package, files:[{name,sha256,size,mode,where,url}]}
        void LoadManifest(string url, List<UpdFile> list)
        {
            string txt;
            using (var wc = new WebClient())
            {
                wc.Headers.Add("User-Agent", "MMDVMPanel");
                txt = wc.DownloadString(url);
            }
            var mPkg = Regex.Match(txt, "\"package\"\\s*:\\s*\"([^\"]+)\"");
            if (mPkg.Success) _pkgUrl = mPkg.Groups[1].Value;
            var mVer = Regex.Match(txt, "\"version\"\\s*:\\s*\"([^\"]+)\"");
            if (mVer.Success) _manVer = mVer.Groups[1].Value;

            foreach (string chunk in Regex.Split(txt, "\\},\\s*\\{"))
            {
                var mn = Regex.Match(chunk, "\"name\"\\s*:\\s*\"([^\"]+)\"");
                if (!mn.Success) continue;
                var f = new UpdFile();
                f.Name = mn.Groups[1].Value;
                var ms = Regex.Match(chunk, "\"sha256\"\\s*:\\s*\"([0-9a-fA-F]*)\"");
                f.Sha = ms.Success ? ms.Groups[1].Value.ToUpperInvariant() : "";
                var mu = Regex.Match(chunk, "\"url\"\\s*:\\s*\"([^\"]+)\"");
                f.Url = mu.Success ? mu.Groups[1].Value : "";
                var mz = Regex.Match(chunk, "\"size\"\\s*:\\s*(\\d+)");
                long z = 0;
                if (mz.Success) long.TryParse(mz.Groups[1].Value, out z);
                f.Size = z;
                var mw = Regex.Match(chunk, "\"where\"\\s*:\\s*\"([^\"]+)\"");
                f.Where = mw.Success ? mw.Groups[1].Value : "base";
                var mm = Regex.Match(chunk, "\"mode\"\\s*:\\s*\"([^\"]+)\"");
                f.IfMissing = mm.Success && mm.Groups[1].Value == "ifmissing";
                if (f.Url.Length > 0) list.Add(f);
            }
        }

        string LocalBase(UpdFile f)
        {
            if (f.Where == "app") return Path.GetDirectoryName(Application.ExecutablePath);
            return _baseDir;
        }

        // 该文件是否需要更新：不存在→要；只补缺失的（ifmissing）→存在就不动；否则比哈希
        bool NeedUpdate(UpdFile f)
        {
            string p = Path.Combine(LocalBase(f), f.Name);
            if (!File.Exists(p)) return true;
            if (f.IfMissing) return false;
            if (f.Sha.Length == 0) return false;
            return Sha256OfFile(p) != f.Sha;
        }

        static string Sha256OfFile(string path)
        {
            try
            {
                using (var sha = new System.Security.Cryptography.SHA256Managed())
                using (var fs = File.OpenRead(path))
                {
                    byte[] h = sha.ComputeHash(fs);
                    var sb = new StringBuilder();
                    foreach (byte b in h) sb.Append(b.ToString("X2"));
                    return sb.ToString();
                }
            }
            catch { return ""; }
        }

        static string Unescape(string s)
        {
            return s.Replace("\\r\\n", "\r\n").Replace("\\n", "\n").Replace("\\t", "\t").Replace("\\\"", "\"");
        }

        // 接口被限流（403）时，用发布页的 /releases/latest 跳转地址取版本号
        static string LatestTagByRedirect()
        {
            var req = (HttpWebRequest)WebRequest.Create(ReleasesPage + "/latest");
            req.AllowAutoRedirect = true;
            req.UserAgent = "MMDVMPanel";
            req.Timeout = 15000;
            using (var resp = (HttpWebResponse)req.GetResponse())
            {
                string u = resp.ResponseUri.AbsoluteUri;
                int i = u.LastIndexOf("/tag/");
                if (i < 0) throw new Exception("发布页跳转里没有版本号");
                return u.Substring(i + 5).Trim('/');
            }
        }

        static int CompareVer(string a, string b)
        {
            string[] x = Regex.Split(a, "[^0-9]+");
            string[] y = Regex.Split(b, "[^0-9]+");
            int n = Math.Max(x.Length, y.Length);
            for (int i = 0; i < n; i++)
            {
                int p = 0, q = 0;
                if (i < x.Length) int.TryParse(x[i], out p);
                if (i < y.Length) int.TryParse(y[i], out q);
                if (p != q) return p > q ? 1 : -1;
            }
            return 0;
        }

        void DoBatchUpdate(List<UpdFile> need, string tag)
        {
            try
            {
                string stage = Path.Combine(Path.GetTempPath(), "mmdvm-upd-" + tag);
                try { if (Directory.Exists(stage)) Directory.Delete(stage, true); } catch { }
                Directory.CreateDirectory(stage);
                Info("开始更新 " + tag + "，共 " + need.Count + " 个文件");

                var wc = new WebClient();
                wc.Headers.Add("User-Agent", "MMDVMPanel");

                int i = 0;
                foreach (var f in need)
                {
                    i++;
                    UpdText(string.Format("正在下载 {0}（{1}/{2}）…", f.Name, i, need.Count), Theme.Accent);
                    string dest = Path.Combine(stage, f.Name);
                    wc.DownloadFile(f.Url, dest);
                    var fi = new FileInfo(dest);
                    if (f.Size > 0 && fi.Length != f.Size)
                        throw new Exception(f.Name + " 大小不对（" + fi.Length + " 字节，应为 " + f.Size + "）");
                    Info("已下载 " + f.Name + "（" + fi.Length + " 字节）");
                }

                // 生成替换脚本：只覆盖这次需要更新的文件，其余不动
                string target = Application.ExecutablePath;
                string bat = Path.Combine(Path.GetTempPath(), "mmdvm-panel-update.cmd");
                var sb = new StringBuilder();
                sb.Append("@echo off\r\n");
                sb.Append("timeout /t 3 /nobreak >nul\r\n");
                int k = 0;
                foreach (var f in need)
                {
                    k++;
                    string src = Path.Combine(stage, f.Name);
                    string dst = Path.Combine(LocalBase(f), f.Name);
                    sb.Append("set t" + k + "=0\r\n");
                    sb.Append(":r" + k + "\r\n");
                    sb.Append("copy /y \"" + src + "\" \"" + dst + "\" >nul 2>&1\r\n");
                    sb.Append("if not errorlevel 1 goto ok" + k + "\r\n");
                    sb.Append("set /a t" + k + "=t" + k + "+1\r\n");
                    sb.Append("if %t" + k + "% lss 12 (\r\n  timeout /t 1 /nobreak >nul\r\n  goto r" + k + "\r\n)\r\n");
                    sb.Append(":ok" + k + "\r\n");
                }
                sb.Append("start \"\" \"" + target + "\"\r\n");
                sb.Append("rmdir /s /q \"" + stage + "\" >nul 2>&1\r\n");
                sb.Append("del \"%~f0\" >nul 2>&1\r\n");
                File.WriteAllText(bat, sb.ToString(), Encoding.Default);

                Process.Start(new ProcessStartInfo("cmd.exe", "/c \"" + bat + "\"")
                {
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    WindowStyle = ProcessWindowStyle.Hidden
                });
                UpdText("下载完成，正在替换 " + need.Count + " 个文件并重启…", Theme.Green);
                Invoke((MethodInvoker)(() => Application.Exit()));
            }
            catch (Exception ex)
            {
                Invoke((MethodInvoker)(() =>
                {
                    UpdText("更新失败：" + ex.Message, Theme.Red);
                    Warn("更新失败：" + ex.Message + "\r\n可以点「下载完整包」或「打开发布页」手动下载。");
                }));
            }
        }
        void BuildConfig()
        {
            _pageCfg = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(16), Visible = false };

            // 界面配色：三套（原深空蓝 + 参考 APRSLocus 的石墨 / 终端）
            var themeCard = new Card { Dock = DockStyle.Top, Height = 118 };
            AddCardTitle(themeCard, "界面配色  ·  点一下就换，选择会记住");
            int tx = 20;
            foreach (var pal in Theme.Palettes)
            {
                var p = pal;
                var b = new Button
                {
                    Text = p.Name,
                    Size = new Size(132, 38),
                    Location = new Point(tx, 44),
                    FlatStyle = FlatStyle.Flat,
                    BackColor = p.Bg,
                    ForeColor = p.Accent,
                    Font = Theme.Ui(10F, FontStyle.Bold),
                    Cursor = Cursors.Hand,
                    TabStop = false
                };
                b.FlatAppearance.BorderSize = p == Theme.Current ? 2 : 1;
                b.FlatAppearance.BorderColor = p == Theme.Current ? p.Accent : p.Border;
                b.Click += (s, e) =>
                {
                    if (p == Theme.Current) return;
                    Theme.Switch(p, this);
                    ApplyThemeButtons();
                    Info("界面配色已切到「" + p.Name + "」");
                };
                themeCard.Controls.Add(b);
                _themeBtns.Add(b);
                tx += 144;
            }
            themeCard.Controls.Add(new Label
            {
                Text = "石墨（青强调）与终端（荧光绿强调）取自 APRSLocus 内置主题，只替换配色令牌，布局与功能完全不变。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = true,
                Location = new Point(20, 88)
            });

            var card = new Card { Dock = DockStyle.Fill };
            AddCardTitle(card, "常用配置  ·  保存后重启生效");

            int y = 42;
            _txtCall = AddField(card, ref y, "呼号 Callsign", 120);
            _txtId = AddField(card, ref y, "DMR ID", 160);
            _cboSuffix = AddSuffixCombo(card, ref y, "BM 账户后缀", 120);
            _txtPort = AddField(card, ref y, "串口 Port", 180);
            _txtTx = AddField(card, ref y, "发射频率 MHz", 120);
            _txtRx = AddField(card, ref y, "接收频率 MHz", 120);
            _cboAddr = AddComboField(card, ref y, "DMR 主服务器（下拉选）", 300);
            _txtNetPort = AddField(card, ref y, "主服务器端口", 120);
            _txtPass = AddField(card, ref y, "主服务器密码", 160);

            _chkRemote = new CheckBox
            {
                Text = "[Remote Control] 允许本机远程控制命令",
                ForeColor = Theme.Text,
                AutoSize = true,
                Location = new Point(180, y + 4)
            };
            card.Controls.Add(_chkRemote);
            y += 44;

            var btnSave = Ui.Button("保存配置", Theme.Accent, Color.White, 108, 34);
            btnSave.Location = new Point(178, y);
            btnSave.Click += (s, e) => { if (SaveConfigFromUi()) Info("配置已保存（重启后生效）"); };

            var btnSaveRun = Ui.Button("保存并重启", Theme.Green, Color.White, 118, 34);
            btnSaveRun.Location = new Point(294, y);
            btnSaveRun.Click += (s, e) =>
            {
                if (!SaveConfigFromUi()) return;
                Info("配置已保存，正在重启程序…");
                StopHost();
                var t = new System.Windows.Forms.Timer { Interval = 1500 };
                t.Tick += (ss, ee) => { t.Stop(); t.Dispose(); StartHost(); };
                t.Start();
            };

            var btnOpen = Ui.Button("打开 MMDVM.ini", Theme.CardAlt, Theme.Text, 138, 34);
            btnOpen.Location = new Point(420, y);
            btnOpen.Click += (s, e) => OpenPath(_iniPath);

            var btnLog = Ui.Button("打开日志目录", Theme.CardAlt, Theme.Text, 130, 34);
            btnLog.Location = new Point(566, y);
            btnLog.Click += (s, e) => OpenPath(_baseDir);

            card.Controls.Add(btnSave);
            card.Controls.Add(btnSaveRun);
            card.Controls.Add(btnOpen);
            card.Controls.Add(btnLog);

            var hint = new Label
            {
                Text = "说明：串口号 10 及以上需要写成 \\\\.\\COM12 的形式，面板会自动补全。\r\n" +
                       "蓝牙重新配对后端口号会变，点右上角串口旁的「自动识别」会自动找到能应答 MMDVM 的那个口。\r\n" +
                       "频率按 MHz 填写，例如 434.300。配置文件按 UTF-8 无 BOM 保存，避免程序读不到第一个段。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = false,
                Size = new Size(820, 76),
                Location = new Point(20, y + 48)
            };
            card.Controls.Add(hint);
            card.Height = y + 146;

            // 停靠顺序：集合末尾的控件先生效 —— 让配色卡处在末尾，才占住顶部、下面卡片补剩余
            _pageCfg.Controls.Add(card);
            _pageCfg.Controls.Add(themeCard);
            Controls.Add(_pageCfg);
        }

        // 主题按钮自己就是色卡：颜色始终跟着各自的调色板，不参与整树换色映射
        void ApplyThemeButtons()
        {
            for (int i = 0; i < _themeBtns.Count && i < Theme.Palettes.Length; i++)
            {
                var p = Theme.Palettes[i];
                var b = _themeBtns[i];
                b.BackColor = p.Bg;
                b.ForeColor = p.Accent;
                b.FlatAppearance.BorderSize = p == Theme.Current ? 2 : 1;
                b.FlatAppearance.BorderColor = p == Theme.Current ? p.Accent : p.Border;
                b.Invalidate();
            }
        }

        void BuildControl()
        {
            _pageCtl = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(16), Visible = false };

            var c1 = new Card { Dock = DockStyle.Top, Height = 150 };
            AddCardTitle(c1, "工作模式");
            var b1 = Ui.Button("切到 DMR", Theme.Accent, Color.White, 108, 34); b1.Location = new Point(18, 46);
            var b2 = Ui.Button("切到 Idle", Theme.CardAlt, Theme.Text, 108, 34); b2.Location = new Point(136, 46);
            var b3 = Ui.Button("锁定发射", Theme.CardAlt, Theme.Red, 108, 34); b3.Location = new Point(254, 46);
            b1.Click += (s, e) => SendRemote("mode dmr");
            b2.Click += (s, e) => SendRemote("mode idle");
            b3.Click += (s, e) => SendRemote("mode lockout");
            var lbl1 = new Label
            {
                Text = "通过 [Remote Control] 的 UDP 端口下发命令，需在配置中勾选启用并重启一次。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = false, Size = new Size(600, 22), Location = new Point(18, 100)
            };
            c1.Controls.Add(b1); c1.Controls.Add(b2); c1.Controls.Add(b3); c1.Controls.Add(lbl1);

            var c2 = new Card { Dock = DockStyle.Top, Height = 130 };
            AddCardTitle(c2, "模式开关");
            var b4 = Ui.Button("启用 DMR", Theme.CardAlt, Theme.Green, 108, 34); b4.Location = new Point(18, 46);
            var b5 = Ui.Button("禁用 DMR", Theme.CardAlt, Theme.Muted, 108, 34); b5.Location = new Point(136, 46);
            b4.Click += (s, e) => SendRemote("enable dmr");
            b5.Click += (s, e) => SendRemote("disable dmr");
            c2.Controls.Add(b4); c2.Controls.Add(b5);

            var c3 = new Card { Dock = DockStyle.Fill };
            AddCardTitle(c3, "进程");
            var b6 = Ui.Button("重启 MMDVMHost", Theme.Accent, Color.White, 150, 34); b6.Location = new Point(18, 46);
            b6.Click += (s, e) =>
            {
                StopHost();
                var t = new System.Windows.Forms.Timer { Interval = 1500 };
                t.Tick += (ss, ee) => { t.Stop(); t.Dispose(); StartHost(); };
                t.Start();
            };
            c3.Controls.Add(b6);

            _pageCtl.Controls.Add(c3);
            _pageCtl.Controls.Add(c2);
            _pageCtl.Controls.Add(c1);
            Controls.Add(_pageCtl);
        }

        // ---------- 服务器与数据页 ----------

        string ServerFile { get { return Path.Combine(_baseDir, "servers.csv"); } }
        string IdsFile { get { return Path.Combine(_baseDir, "DMRIds.dat"); } }

        void BuildData()
        {
            _pageData = new Panel { Dock = DockStyle.Fill, BackColor = Theme.Bg, Padding = new Padding(16), Visible = false };

            var cardSrv = new Card { Dock = DockStyle.Top, Height = 340 };
            AddCardTitle(cardSrv, "DMR 服务器　·　先筛选，再双击或点「填入配置」");

            var lblFilter = new Label { Text = "筛选", ForeColor = Theme.Muted, AutoSize = true, Location = new Point(16, 42) };
            _txtSrvFilter = new TextBox
            {
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.FixedSingle,
                Font = Theme.Ui(9.5F),
                Width = 200,
                Location = new Point(56, 38)
            };
            _txtSrvFilter.TextChanged += (s, e) => RefreshSrvGrid();

            _chkOnlineOnly = new CheckBox
            {
                Text = "只看在线",
                ForeColor = Theme.Muted,
                AutoSize = true,
                Location = new Point(268, 41)
            };
            _chkOnlineOnly.CheckedChanged += (s, e) => RefreshSrvGrid();

            _btnOnline = Ui.Button("检测在线", Theme.CardAlt, Theme.Text, 92, 28);
            _btnOnline.Location = new Point(370, 37);
            _btnOnline.Click += (s, e) => CheckServersOnline();

            var btnUse = Ui.Button("填入配置", Theme.Accent, Color.White, 92, 28);
            btnUse.Location = new Point(470, 37);
            btnUse.Click += (s, e) => ApplySelectedServer();

            var btnOpenSrv = Ui.Button("打开列表", Theme.CardAlt, Theme.Text, 92, 28);
            btnOpenSrv.Location = new Point(570, 37);
            btnOpenSrv.Click += (s, e) => { if (File.Exists(ServerFile)) OpenPath(ServerFile); else { LoadServers(); OpenPath(ServerFile); } };

            var btnReset = Ui.Button("恢复默认", Theme.CardAlt, Theme.Muted, 92, 28);
            btnReset.Location = new Point(670, 37);
            btnReset.Click += (s, e) =>
            {
                if (MessageBox.Show(this, "把列表恢复成内置的默认服务器？\r\n自己手动添加的会被清掉。", "恢复默认",
                    MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
                _servers.Clear();
                _servers.AddRange(DefaultServers());
                SaveServers();
                RefreshSrvGrid();
                FillAddrCombo(AddrFromCombo());
                Say("服务器列表已恢复默认 " + _servers.Count + " 条");
            };

            var btnUpdSrv = Ui.Button("更新列表", Theme.Green, Color.White, 92, 28);
            btnUpdSrv.Location = new Point(770, 37);
            btnUpdSrv.Click += (s, e) => UpdateServerList();

            // 第二排：手动添加 / 编辑 / 删除
            var btnAddSrv = Ui.Button("添加服务器", Theme.Accent, Color.White, 104, 28);
            btnAddSrv.Location = new Point(16, 74);
            btnAddSrv.Click += (s, e) => EditServer(null);

            var btnEditSrv = Ui.Button("编辑选中", Theme.CardAlt, Theme.Text, 92, 28);
            btnEditSrv.Location = new Point(128, 74);
            btnEditSrv.Click += (s, e) =>
            {
                if (_gridSrv.CurrentRow == null || _gridSrv.CurrentRow.Tag == null) { Warn("先选中一行服务器"); return; }
                EditServer((SrvEntry)_gridSrv.CurrentRow.Tag);
            };

            var btnDelSrv = Ui.Button("删除选中", Theme.CardAlt, Theme.Red, 92, 28);
            btnDelSrv.Location = new Point(228, 74);
            btnDelSrv.Click += (s, e) => DeleteServer();

            _lblSrvStatus = new Label
            {
                Text = "",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = true,
                Location = new Point(334, 80)
            };

            _gridSrv = new DataGridView
            {
                BackgroundColor = Theme.Card,
                BorderStyle = BorderStyle.None,
                GridColor = Theme.Border,
                EnableHeadersVisualStyles = false,
                RowHeadersVisible = false,
                AllowUserToAddRows = false,
                AllowUserToResizeRows = false,
                ReadOnly = true,
                SelectionMode = DataGridViewSelectionMode.FullRowSelect,
                MultiSelect = false,
                AutoSizeColumnsMode = DataGridViewAutoSizeColumnsMode.Fill,
                ColumnHeadersHeight = 30,
                RowTemplate = { Height = 26 },
                Font = Theme.Ui(11F),
                Location = new Point(14, 112),
                Size = new Size(cardSrv.Width - 28, cardSrv.Height - 126),
                Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right | AnchorStyles.Bottom
            };
            _gridSrv.ColumnHeadersDefaultCellStyle.BackColor = Theme.CardAlt;
            _gridSrv.ColumnHeadersDefaultCellStyle.ForeColor = Theme.Muted;
            _gridSrv.ColumnHeadersDefaultCellStyle.Font = Theme.Ui(8.5F);
            _gridSrv.DefaultCellStyle.BackColor = Theme.Card;
            _gridSrv.DefaultCellStyle.ForeColor = Theme.Text;
            _gridSrv.DefaultCellStyle.SelectionBackColor = Theme.Sel;
            _gridSrv.DefaultCellStyle.SelectionForeColor = Theme.Text;
            _gridSrv.Columns.Add("name", "服务器");
            _gridSrv.Columns.Add("host", "地址");
            _gridSrv.Columns.Add("port", "端口");
            _gridSrv.Columns.Add("region", "区域");
            _gridSrv.Columns.Add("state", "在线");
            _gridSrv.Columns["port"].FillWeight = 30;
            _gridSrv.Columns["state"].FillWeight = 34;
            _gridSrv.CellDoubleClick += (s, e) => { if (e.RowIndex >= 0) ApplySelectedServer(); };
            cardSrv.Resize += (s, e) => _gridSrv.Size = new Size(cardSrv.Width - 28, cardSrv.Height - 126);

            cardSrv.Controls.Add(lblFilter);
            cardSrv.Controls.Add(_txtSrvFilter);
            cardSrv.Controls.Add(_chkOnlineOnly);
            cardSrv.Controls.Add(_btnOnline);
            cardSrv.Controls.Add(btnUse);
            cardSrv.Controls.Add(btnOpenSrv);
            cardSrv.Controls.Add(btnReset);
            cardSrv.Controls.Add(btnUpdSrv);
            cardSrv.Controls.Add(btnAddSrv);
            cardSrv.Controls.Add(btnEditSrv);
            cardSrv.Controls.Add(btnDelSrv);
            cardSrv.Controls.Add(_lblSrvStatus);
            cardSrv.Controls.Add(_gridSrv);

            var cardData = new Card { Dock = DockStyle.Top, Height = 152, Margin = new Padding(0, 10, 0, 0) };
            AddCardTitle(cardData, "BM 数据　·　呼号库决定通联记录里显示呼号还是纯数字");

            _lblIdsInfo = new Label
            {
                Text = "",
                ForeColor = Theme.Text,
                Font = Theme.Ui(11F),
                AutoSize = false,
                Size = new Size(760, 22),
                Location = new Point(16, 42)
            };
            var btnIds = Ui.Button("下载更新呼号库", Theme.Green, Color.White, 138, 30);
            btnIds.Location = new Point(16, 74);
            btnIds.Click += (s, e) => UpdateDmrIds();

            var btnOpenData = Ui.Button("打开数据目录", Theme.CardAlt, Theme.Text, 118, 30);
            btnOpenData.Location = new Point(164, 74);
            btnOpenData.Click += (s, e) => OpenPath(_baseDir);

            _lblDataStatus = new Label
            {
                Text = "来源：database.radioid.net/static/user.csv",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = true,
                Location = new Point(296, 81)
            };

            cardData.Controls.Add(_lblIdsInfo);
            cardData.Controls.Add(btnIds);
            cardData.Controls.Add(btnOpenData);
            cardData.Controls.Add(_lblDataStatus);

            var cardTip = new Card { Dock = DockStyle.Fill };
            AddCardTitle(cardTip, "说明");
            cardTip.Controls.Add(new Label
            {
                Text = "· 列表由软件自己管理（存在用户目录，界面里增删改即可，不用碰文件）；点「恢复默认」还原成内置列表。\r\n" +
                       "· 「更新列表」从发布页拉最新的 BM 主机表，合并进现有列表，自己加的条目会保留。\r\n" +
                       "· 「添加服务器」可自己填地址端口（比如自建或私有 BM 主机），加完直接出现在配置页的下拉里。\r\n" +
                       "· 「检测在线」对每个地址做一次 TCP 62031 探测，单个超时 2.5 秒。\r\n" +
                       "· 显示「主机可达」表示域名能解析但这台机器的网络连不上 62031，多为运营商或防火墙拦截。\r\n" +
                       "· BM 主服务器对同一 IP 有连接数限制，探测失败不代表服务器不能用，以日志 Logged into the master 为准。\r\n" +
                       "· 双击某行即把地址端口填进配置页，去「配置」点保存后生效；呼号库更新后需重启主机。",
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = false,
                Size = new Size(860, 130),
                Location = new Point(16, 40)
            });

            _pageData.Controls.Add(cardTip);
            _pageData.Controls.Add(cardData);
            _pageData.Controls.Add(cardSrv);
            _pageData.Controls.SetChildIndex(cardTip, 0);
            _pageData.Controls.SetChildIndex(cardData, 1);
            _pageData.Controls.SetChildIndex(cardSrv, 2);
            Controls.Add(_pageData);

            LoadServers();
        }

        // ----- 服务器列表 -----

        static IEnumerable<SrvEntry> DefaultServers()
        {
            var list = new List<SrvEntry>();
            Action<int, string> add = (id, region) =>
                list.Add(new SrvEntry
                {
                    Id = id.ToString(),
                    Region = region,
                    Port = BmPort,
                    Host = id + ".master.brandmeister.network"
                });
            add(4602, "中国");
            add(4501, "韩国");
            add(5151, "菲律宾");
            add(5021, "马来西亚");
            add(5051, "澳大利亚");
            add(3102, "美国");
            add(3103, "美国");
            add(3104, "美国");
            add(2341, "英国");
            add(2621, "德国");
            add(2622, "德国");
            add(2041, "荷兰");
            add(2081, "法国");
            add(2082, "法国");
            add(2141, "西班牙");
            add(2222, "意大利");
            add(2282, "瑞士");
            add(2302, "捷克");
            add(2402, "瑞典");
            add(2421, "挪威");
            add(2441, "芬兰");
            add(2501, "俄罗斯");
            add(2502, "俄罗斯");
            add(2503, "俄罗斯");
            add(2602, "波兰");
            add(2681, "葡萄牙");
            add(2682, "葡萄牙");
            add(2721, "爱尔兰");
            return list;
        }

        void LoadServers()
        {
            _servers.Clear();
            try
            {
                if (File.Exists(ServerFile))
                {
                    foreach (string raw in File.ReadAllLines(ServerFile, new UTF8Encoding(false)))
                    {
                        string line = raw.Trim();
                        if (line.Length == 0 || line.StartsWith("#")) continue;
                        string[] p = line.Split(',');
                        if (p.Length < 4) continue;
                        if (p[0].Equals("id", StringComparison.OrdinalIgnoreCase)) continue;
                        var s = new SrvEntry { Id = p[0].Trim(), Region = p[1].Trim() };
                        int port;
                        s.Port = int.TryParse(p[2].Trim(), out port) ? port : BmPort;
                        s.Host = p[3].Trim();
                        if (s.Host.Length > 0) _servers.Add(s);
                    }
                }
            }
            catch { }

            if (_servers.Count == 0)
            {
                _servers.AddRange(DefaultServers());
                SaveServers();
            }
            RefreshSrvGrid();
        }

        void SaveServers()
        {
            try
            {
                var sb = new StringBuilder();
                sb.AppendLine("id,region,port,host");
                foreach (var s in _servers)
                    sb.AppendLine(string.Format("{0},{1},{2},{3}", s.Id, s.Region, s.Port, s.Host));
                File.WriteAllText(ServerFile, sb.ToString(), new UTF8Encoding(false));
            }
            catch (Exception ex) { Warn("保存服务器列表失败：" + ex.Message); }
        }

        // 从发布页拉最新服务器表，与本地合并：同一地址用远端的覆盖，本地独有的（手动添加的）保留
        void UpdateServerList()
        {
            try
            {
                string csv;
                using (var wc = new WebClient())
                {
                    wc.Headers[HttpRequestHeader.UserAgent] = "MMDVMConsole/" + AppVersion;
                    wc.Encoding = new UTF8Encoding(false);
                    csv = wc.DownloadString(ServersUrl + "?t=" + DateTime.Now.Ticks.ToString());
                }
                var remote = ParseServers(csv);
                if (remote.Count == 0) { Say("下载到的服务器列表是空的，检查网络后再试", true); return; }

                int add = 0, upd = 0;
                foreach (var r in remote)
                {
                    int i = _servers.FindIndex(x => x.Host.Equals(r.Host, StringComparison.OrdinalIgnoreCase));
                    if (i < 0) { _servers.Add(r); add++; }
                    else
                    {
                        if (!_servers[i].Id.Equals(r.Id) || !_servers[i].Region.Equals(r.Region) || _servers[i].Port != r.Port)
                            upd++;
                        _servers[i].Id = r.Id;
                        _servers[i].Region = r.Region;
                        _servers[i].Port = r.Port;
                    }
                }
                SaveServers();
                string cur = AddrFromCombo();
                FillAddrCombo(cur);
                RefreshSrvGrid();
                Say(string.Format("服务器列表已更新：新增 {0} 条，更新 {1} 条，共 {2} 条。", add, upd, _servers.Count));
            }
            catch (Exception ex)
            {
                Say("更新服务器列表失败：" + ex.Message + "\r\n可以点「恢复默认」用内置列表先用着。", true);
            }
        }

        static List<SrvEntry> ParseServers(string csv)
        {
            var list = new List<SrvEntry>();
            if (string.IsNullOrEmpty(csv)) return list;
            foreach (string raw in csv.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n'))
            {
                string line = raw.Trim();
                if (line.Length == 0 || line.StartsWith("#")) continue;
                string[] p = line.Split(',');
                if (p.Length < 4) continue;
                if (p[0].Trim().Equals("id", StringComparison.OrdinalIgnoreCase)) continue;
                var s = new SrvEntry { Id = p[0].Trim(), Region = p[1].Trim() };
                int port;
                s.Port = int.TryParse(p[2].Trim(), out port) ? port : BmPort;
                s.Host = p[3].Trim();
                if (s.Host.Length > 0) list.Add(s);
            }
            return list;
        }

        // 手动添加（cur == null）或编辑已有条目
        void EditServer(SrvEntry cur)
        {
            using (var dlg = new ServerEditForm(cur))
            {
                if (dlg.ShowDialog(this) != DialogResult.OK) return;
                string host = dlg.SrvHost.Trim();
                int i = _servers.FindIndex(x => x.Host.Equals(host, StringComparison.OrdinalIgnoreCase));
                if (cur == null)
                {
                    if (i >= 0) { Say("这个地址已经在列表里了", true); return; }
                    _servers.Insert(0, new SrvEntry { Id = dlg.SrvId, Region = dlg.SrvRegion, Host = host, Port = dlg.SrvPort });
                }
                else
                {
                    if (i >= 0 && !object.ReferenceEquals(_servers[i], cur)) { Say("这个地址已经在列表里了", true); return; }
                    cur.Id = dlg.SrvId;
                    cur.Region = dlg.SrvRegion;
                    cur.Host = host;
                    cur.Port = dlg.SrvPort;
                }
                SaveServers();
                string keep = AddrFromCombo();
                FillAddrCombo(keep);
                RefreshSrvGrid();
                Say(cur == null ? "已添加服务器 " + host + ":" + dlg.SrvPort + "\r\n到「配置」页的主服务器下拉里就能选到它。" : "已保存修改 " + host + ":" + dlg.SrvPort);
            }
        }

        void DeleteServer()
        {
            if (_gridSrv.CurrentRow == null || _gridSrv.CurrentRow.Tag == null) { Warn("先选中一行服务器"); return; }
            var s = (SrvEntry)_gridSrv.CurrentRow.Tag;
            if (MessageBox.Show(this, "从列表里删除 " + s.Name + "（" + s.Host + "）？\r\n不影响正在使用的配置。", "删除服务器",
                MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
            _servers.Remove(s);
            SaveServers();
            string keep = AddrFromCombo();
            FillAddrCombo(keep);
            RefreshSrvGrid();
            Say("已删除 " + s.Host);
        }

        void RefreshSrvGrid()
        {
            if (_gridSrv == null) return;
            string kw = _txtSrvFilter == null ? "" : _txtSrvFilter.Text.Trim().ToLowerInvariant();
            bool onlineOnly = _chkOnlineOnly != null && _chkOnlineOnly.Checked;

            _gridSrv.Rows.Clear();
            int shown = 0;
            foreach (var s in _servers)
            {
                if (onlineOnly && s.State != "在线") continue;
                if (kw.Length > 0)
                {
                    string hay = (s.Name + " " + s.Host + " " + s.Region + " " + s.Id).ToLowerInvariant();
                    if (!hay.Contains(kw)) continue;
                }
                int i = _gridSrv.Rows.Add(s.Name, s.Host, s.Port, s.Region, s.State);
                _gridSrv.Rows[i].Tag = s;
                if (s.State == "在线") _gridSrv.Rows[i].Cells["state"].Style.ForeColor = Theme.Green;
                else if (s.State == "主机可达") _gridSrv.Rows[i].Cells["state"].Style.ForeColor = Theme.Amber;
                else if (s.State == "离线" || s.State == "超时") _gridSrv.Rows[i].Cells["state"].Style.ForeColor = Theme.Red;
                shown++;
            }
            if (_lblSrvStatus != null)
                _lblSrvStatus.Text = string.Format("共 {0} 条，显示 {1} 条", _servers.Count, shown);
        }

        void ApplySelectedServer()
        {
            if (_gridSrv.CurrentRow == null || _gridSrv.CurrentRow.Tag == null)
            {
                Warn("先选中一行服务器");
                return;
            }
            var s = (SrvEntry)_gridSrv.CurrentRow.Tag;
            SetAddrText(s.Host);
            _txtNetPort.Text = s.Port.ToString();
            _vMaster.Text = s.Host;
            Info(string.Format("已填入 {0} {1}:{2}，到「配置」点保存后生效", s.Name, s.Host, s.Port));
        }

        static bool PortOpen(string host, int port, int timeoutMs)
        {
            try
            {
                using (var c = new TcpClient())
                {
                    IAsyncResult ar = c.BeginConnect(host, port, null, null);
                    if (!ar.AsyncWaitHandle.WaitOne(timeoutMs, false)) return false;
                    c.EndConnect(ar);
                    return c.Connected;
                }
            }
            catch { return false; }
        }

        // ----- 串口自动识别（按蓝牙设备名匹配，不占用端口） -----

        void AutoDetectSerial()
        {
            _txtPort.Enabled = false;
            Info("正在识别串口…");
            var th = new Thread(delegate ()
            {
                string hitName = null;
                var ports = FindMmdvmPorts(out hitName);
                Post(delegate
                {
                    _txtPort.Enabled = true;
                    if (ports.Count == 0)
                    {
                        Warn("没找到蓝牙串口：确认 MMDVM 已在系统蓝牙里配对过");
                        return;
                    }
                    _txtPort.Text = NormalizePort(ports[0]);
                    if (hitName != null)
                        Info(string.Format("匹配到蓝牙设备 {0}，串口 {1}", hitName, ports[0]));
                    else
                        Info(string.Format("未匹配到 MMDVM 设备名，取第一个蓝牙串口 {0}", ports[0]));
                    if (ports.Count > 1) Info("其它蓝牙串口：" + string.Join("、", ports.ToArray()));
                    Info("已填入串口，点「保存配置」后生效");
                });
            });
            th.IsBackground = true;
            th.Start();
        }

        // 从注册表找蓝牙 SPP 串口，MMDVM 设备的排最前
        static List<string> FindMmdvmPorts(out string hitName)
        {
            hitName = null;
            var mmdvmPorts = new List<string>();
            var otherPorts = new List<string>();
            var macs = new List<string>();
            try
            {
                using (var root = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Enum\BTHENUM"))
                {
                    if (root == null) { return mmdvmPorts; }

                    // 1) 哪些蓝牙设备名里带 MMDVM
                    foreach (var dk in root.GetSubKeyNames())
                    {
                        if (!dk.StartsWith("DEV_", StringComparison.OrdinalIgnoreCase)) continue;
                        string mac = dk.Substring(4);
                        string name = "";
                        using (var d = root.OpenSubKey(dk))
                        {
                            if (d == null) continue;
                            foreach (var ik in d.GetSubKeyNames())
                            {
                                using (var inst = d.OpenSubKey(ik))
                                {
                                    if (inst == null) continue;
                                    var fn = inst.GetValue("FriendlyName") as string;
                                    if (!string.IsNullOrEmpty(fn)) { name = fn; break; }
                                }
                            }
                        }
                        if (name.IndexOf("MMDVM", StringComparison.OrdinalIgnoreCase) >= 0)
                        {
                            macs.Add(mac);
                            if (hitName == null) hitName = name;
                        }
                    }

                    // 2) SPP 服务键下的 PortName
                    foreach (var sk in root.GetSubKeyNames())
                    {
                        if (!sk.StartsWith("{00001101", StringComparison.OrdinalIgnoreCase)) continue;
                        using (var s = root.OpenSubKey(sk))
                        {
                            if (s == null) continue;
                            foreach (var ik in s.GetSubKeyNames())
                            {
                                string port = null;
                                using (var inst = s.OpenSubKey(ik))
                                {
                                    if (inst == null) continue;
                                    using (var dp = inst.OpenSubKey("Device Parameters"))
                                    {
                                        if (dp != null) port = dp.GetValue("PortName") as string;
                                    }
                                }
                                if (string.IsNullOrEmpty(port)) continue;
                                bool isMmdvm = false;
                                foreach (var m in macs)
                                {
                                    if (ik.IndexOf(m, StringComparison.OrdinalIgnoreCase) >= 0) { isMmdvm = true; break; }
                                }
                                if (isMmdvm) { if (!mmdvmPorts.Contains(port)) mmdvmPorts.Add(port); }
                                else if (!otherPorts.Contains(port)) otherPorts.Add(port);
                            }
                        }
                    }
                }
            }
            catch { }

            foreach (var p in otherPorts) if (!mmdvmPorts.Contains(p)) mmdvmPorts.Add(p);
            return mmdvmPorts;
        }

        void CheckServersOnline()
        {
            if (_servers.Count == 0) { Warn("服务器列表是空的"); return; }
            _btnOnline.Enabled = false;
            _lblSrvStatus.Text = "检测中…";
            var snapshot = new List<SrvEntry>(_servers);

            var th = new Thread(delegate ()
            {
                int done = 0;
                System.Threading.Tasks.Parallel.ForEach(snapshot,
                    new System.Threading.Tasks.ParallelOptions { MaxDegreeOfParallelism = 8 },
                    delegate (SrvEntry s)
                    {
                        string st;
                        try
                        {
                            bool dnsOk = false;
                            try { dnsOk = Dns.GetHostAddresses(s.Host).Length > 0; }
                            catch { dnsOk = false; }

                            if (!dnsOk) st = "离线";
                            else if (PortOpen(s.Host, s.Port, 2500)) st = "在线";
                            else if (PortOpen(s.Host, 443, 1500)) st = "主机可达";
                            else st = "超时";
                        }
                        catch { st = "离线"; }
                        s.State = st;
                        int d = Interlocked.Increment(ref done);
                        Post(delegate
                        {
                            RefreshSrvGrid();
                            _lblSrvStatus.Text = string.Format("检测中 {0}/{1}…", d, snapshot.Count);
                        });
                    });
                Post(delegate
                {
                    _btnOnline.Enabled = true;
                    RefreshSrvGrid();
                    int ok = 0;
                    foreach (var s in snapshot) if (s.State == "在线") ok++;
                    Info(string.Format("服务器在线检测完成：{0}/{1} 可达", ok, snapshot.Count));
                });
            });
            th.IsBackground = true;
            th.Start();
        }

        // ----- BM 数据 -----

        void RefreshIdsInfo()
        {
            if (_lblIdsInfo == null) return;
            try
            {
                if (File.Exists(IdsFile))
                {
                    var fi = new FileInfo(IdsFile);
                    _lblIdsInfo.Text = string.Format("当前呼号库：{0}  MB　最后更新 {1}",
                        (fi.Length / 1024.0 / 1024.0).ToString("0.0"),
                        fi.LastWriteTime.ToString("yyyy-MM-dd HH:mm"));
                }
                else _lblIdsInfo.Text = "当前没有 DMRIds.dat，通联记录只会显示数字 ID";
            }
            catch { }
        }

        void UpdateDmrIds()
        {
            const string url = "https://database.radioid.net/static/user.csv";
            _lblDataStatus.Text = "正在下载…";
            try { ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072; }
            catch { }

            var th = new Thread(delegate ()
            {
                string tmp = IdsFile + ".tmp";
                string tmpDetail = Path.Combine(_baseDir, "ids-detail.dat.tmp");
                int count = 0;
                try
                {
                    var req = (HttpWebRequest)WebRequest.Create(url);
                    req.UserAgent = "MMDVMConsole/1.0";
                    req.Timeout = 120000;
                    req.ReadWriteTimeout = 120000;
                    using (var resp = req.GetResponse())
                    using (var sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                    using (var sw = new StreamWriter(tmp, false, new UTF8Encoding(false)))
                    using (var swd = new StreamWriter(tmpDetail, false, new UTF8Encoding(false)))
                    {
                        sw.Write("RADIO_ID,CALLSIGN,FIRST_NAME\r\n");
                        string line;
                        bool first = true;
                        while ((line = sr.ReadLine()) != null)
                        {
                            if (first) { first = false; if (line.StartsWith("RADIO_ID")) continue; }
                            string[] p = SplitCsv(line);
                            if (p.Length < 2 || p[0].Length == 0 || p[1].Length == 0) continue;
                            sw.Write(p[0]);
                            sw.Write(',');
                            sw.Write(p[1]);
                            sw.Write(',');
                            sw.Write(p.Length > 2 ? p[2] : "");
                            sw.Write("\r\n");

                            // 城市/地区索引，供「最近通联」卡片显示
                            string city = p.Length > 4 ? p[4] : "";
                            string state = p.Length > 5 ? p[5] : "";
                            string ctry = p.Length > 6 ? p[6] : "";
                            swd.Write(p[0]); swd.Write('|');
                            swd.Write(p[1]); swd.Write('|');
                            swd.Write(p.Length > 2 ? p[2].Replace('|', '/') : ""); swd.Write('|');
                            swd.Write(city.Replace('|', '/')); swd.Write('|');
                            swd.Write(state.Replace('|', '/')); swd.Write('|');
                            swd.Write(ctry.Replace('|', '/'));
                            swd.Write("\r\n");
                            count++;
                        }
                    }

                    if (File.Exists(IdsFile)) File.Delete(IdsFile);
                    File.Move(tmp, IdsFile);
                    string detailPath = Path.Combine(_baseDir, "ids-detail.dat");
                    if (File.Exists(detailPath)) File.Delete(detailPath);
                    File.Move(tmpDetail, detailPath);
                    _idsDetail = null;
                    _idsTried = false;

                    Post(delegate
                    {
                        RefreshIdsInfo();
                        _lblDataStatus.Text = string.Format("更新完成，共 {0} 条，重启主机后生效", count);
                        Info(string.Format("呼号库已更新：{0} 条", count));
                    });
                }
                catch (Exception ex)
                {
                    try { if (File.Exists(tmp)) File.Delete(tmp); } catch { }
                    Post(delegate
                    {
                        _lblDataStatus.Text = "更新失败：" + ex.Message;
                        Warn("呼号库更新失败：" + ex.Message);
                    });
                }
            });
            th.IsBackground = true;
            th.Start();
        }

        // ---------- small builders ----------
        static void AddCardTitle(Control card, string text)
        {
            card.Controls.Add(new Label
            {
                Text = text,
                Font = Theme.Ui(9F, FontStyle.Bold),
                ForeColor = Theme.Muted,
                AutoSize = true,
                Location = new Point(14, 10)
            });
        }

        static Label AddRow(Control card, int y, string key, string val, Color? valColor = null)
        {
            card.Controls.Add(new Label
            {
                Text = key,
                ForeColor = Theme.Muted,
                Font = Theme.Ui(8.5F),
                AutoSize = true,
                Location = new Point(16, y + 3)
            });
            var v = new Label
            {
                Text = val,
                ForeColor = valColor ?? Theme.Text,
                Font = Theme.Ui(9F, FontStyle.Bold),
                AutoSize = false,
                Size = new Size(210, 22),
                Location = new Point(96, y),
                AutoEllipsis = true
            };
            card.Controls.Add(v);
            return v;
        }

        TextBox AddField(Control card, ref int y, string label, int w)
        {
            card.Controls.Add(new Label
            {
                Text = label,
                ForeColor = Theme.Muted,
                AutoSize = false,
                Size = new Size(164, 22),
                TextAlign = ContentAlignment.MiddleRight,
                Location = new Point(12, y + 4)
            });
            var tb = new TextBox
            {
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.FixedSingle,
                Font = Theme.Ui(9.5F),
                Width = w,
                Location = new Point(180, y)
            };
            card.Controls.Add(tb);
            y += 38;
            return tb;
        }

        // 两列布局用：输入框放在指定 x，标签右对齐在它左边
        TextBox AddFieldAt(Control card, int x, int y, string label, int w)
        {
            card.Controls.Add(new Label
            {
                Text = label,
                ForeColor = Theme.Muted,
                AutoSize = false,
                Size = new Size(x - 18, 22),
                TextAlign = ContentAlignment.MiddleRight,
                Location = new Point(12, y + 4)
            });
            var tb = new TextBox
            {
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.FixedSingle,
                Font = Theme.Ui(9.5F),
                Width = w,
                Location = new Point(x, y)
            };
            card.Controls.Add(tb);
            return tb;
        }

        ComboBox AddComboAt(Control card, int x, int y, string label, int w)
        {
            card.Controls.Add(new Label
            {
                Text = label,
                ForeColor = Theme.Muted,
                AutoSize = false,
                Size = new Size(x - 18, 22),
                TextAlign = ContentAlignment.MiddleRight,
                Location = new Point(12, y + 4)
            });
            var cb = new ComboBox
            {
                DropDownStyle = ComboBoxStyle.DropDownList,
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                Font = Theme.Ui(9.5F),
                Width = w,
                Location = new Point(x, y)
            };
            card.Controls.Add(cb);
            return cb;
        }

        ComboBox AddSuffixCombo(Control card, ref int y, string label, int w)
        {
            card.Controls.Add(new Label
            {
                Text = label,
                ForeColor = Theme.Muted,
                AutoSize = false,
                Size = new Size(164, 22),
                TextAlign = ContentAlignment.MiddleRight,
                Location = new Point(12, y + 4)
            });
            var cb = new ComboBox
            {
                DropDownStyle = ComboBoxStyle.DropDownList,
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                Font = Theme.Ui(9.5F),
                Width = w,
                Location = new Point(180, y),
                MaxDropDownItems = 14
            };
            cb.Items.Add("无（不加后缀）");
            for (int i = 0; i <= 99; i++) cb.Items.Add(i.ToString("00"));
            cb.SelectedIndex = 0;
            card.Controls.Add(cb);

            card.Controls.Add(new Label
            {
                Text = "同一呼号要几台同时在线，就每台换一个后缀（00、01……）",
                ForeColor = Theme.Muted,
                AutoSize = true,
                Font = Theme.Ui(8.5F),
                Location = new Point(310, y + 6)
            });
            y += 38;
            return cb;
        }

        string SufCfgPath { get { return Path.Combine(_baseDir, "bm-suffix.txt"); } }

        ComboBox AddComboField(Control card, ref int y, string label, int w)
        {
            card.Controls.Add(new Label
            {
                Text = label,
                ForeColor = Theme.Muted,
                AutoSize = false,
                Size = new Size(164, 22),
                TextAlign = ContentAlignment.MiddleRight,
                Location = new Point(12, y + 4)
            });
            var cb = new ComboBox
            {
                DropDownStyle = ComboBoxStyle.DropDown,
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                Font = Theme.Ui(9.5F),
                Width = w,
                Location = new Point(180, y),
                DrawMode = DrawMode.OwnerDrawFixed,
                ItemHeight = 20,
                MaxDropDownItems = 14
            };
            cb.DrawItem += (s, e) =>
            {
                if (e.Index < 0) return;
                bool sel = (e.State & DrawItemState.Selected) == DrawItemState.Selected;
                using (var b = new SolidBrush(sel ? Theme.Sel : Theme.CardAlt))
                    e.Graphics.FillRectangle(b, e.Bounds);
                TextRenderer.DrawText(e.Graphics, cb.Items[e.Index].ToString(),
                    cb.Font, e.Bounds, Theme.Text, TextFormatFlags.Left | TextFormatFlags.VerticalCenter);
            };
            cb.SelectedIndexChanged += (s, e) =>
            {
                if (cb.SelectedIndex < 0 || cb.SelectedIndex >= _addrList.Count) return;
                var srv = _addrList[cb.SelectedIndex];
                if (_txtNetPort != null) _txtNetPort.Text = srv.Port.ToString();
            };
            card.Controls.Add(cb);
            y += 38;
            return cb;
        }

        // 下拉里显示「4602 · 中国 · host」，写进 ini 的是 host
        void FillAddrCombo(string cur)
        {
            _addrList.Clear();
            _cboAddr.Items.Clear();
            foreach (var s in _servers)
            {
                _addrList.Add(s);
                _cboAddr.Items.Add(string.Format("{0} · {1} · {2}", s.Id, s.Region, s.Host));
            }
            int hit = _addrList.FindIndex(x => x.Host.Equals(cur, StringComparison.OrdinalIgnoreCase));
            if (hit >= 0) _cboAddr.SelectedIndex = hit;
            else _cboAddr.Text = cur;
        }

        string AddrFromCombo()
        {
            string txt = _cboAddr.Text.Trim();
            int idx = _cboAddr.SelectedIndex;
            if (idx >= 0 && idx < _addrList.Count
                && _cboAddr.Items[idx].ToString() == txt)
                return _addrList[idx].Host;
            return txt;
        }

        // 外部（服务器页双击/填入）设置地址
        void SetAddrText(string host)
        {
            if (string.IsNullOrEmpty(host)) return;
            int hit = _addrList.FindIndex(x => x.Host.Equals(host, StringComparison.OrdinalIgnoreCase));
            if (hit >= 0) _cboAddr.SelectedIndex = hit;
            else _cboAddr.Text = host;
        }

        void DotPaint(object sender, PaintEventArgs e)
        {
            var p = (Panel)sender;
            bool on = p.Tag != null && (bool)p.Tag;
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            using (var b = new SolidBrush(on ? (p == _dotRx ? Theme.Green : Theme.Red) : Theme.Border))
                g.FillEllipse(b, 0, 0, p.Width - 1, p.Height - 1);
        }

        // ---------- config ----------
        void LoadConfigToUi()
        {
            _txtCall.Text = _ini.Get("General", "Callsign");
            LoadIdAndSuffix();
            _txtPort.Text = NormalizePort(_ini.Get("Modem", "Port"));
            _txtTx.Text = HzToMhz(_ini.Get("Info", "TXFrequency"));
            _txtRx.Text = HzToMhz(_ini.Get("Info", "RXFrequency"));
            FillAddrCombo(_ini.Get("DMR Network", "Address"));
            _txtNetPort.Text = _ini.Get("DMR Network", "Port");
            _txtPass.Text = _ini.Get("DMR Network", "Password");
            _chkRemote.Checked = _ini.Get("Remote Control", "Enable") == "1";

            string call = _ini.Get("General", "Callsign");
            string id = _ini.Get("General", "Id");
            string hz = _ini.Get("Info", "TXFrequency");
            string mhz = HzToMhz(hz);
            _lblSub.Text = string.Format("{0} · {1} · TX {2} MHz · {3}",
                call, id, mhz, _ini.Get("DMR Network", "Address"));
            _vPort.Text = NormalizePort(_ini.Get("Modem", "Port"));
            _vMaster.Text = _ini.Get("DMR Network", "Address");
            string tx = HzToMhz(_ini.Get("Info", "TXFrequency"));
            string rx = HzToMhz(_ini.Get("Info", "RXFrequency"));
            _vFreq.Text = string.Format("{0} / {1} MHz", tx, rx);
        }

        // 把 ini 里的完整 Id 拆成「本体 + 两位后缀」，后缀选项记录在 bm-suffix.txt，
        // 没记录时才从 9 位 Id 末尾两位推断（避免把合法的 8/9 位 Id 误拆）
        void LoadIdAndSuffix()
        {
            string fullId = _ini.Get("General", "Id") ?? "";
            string pref = null;
            try { if (File.Exists(SufCfgPath)) pref = File.ReadAllText(SufCfgPath).Trim(); } catch { }
            if (string.IsNullOrEmpty(pref) && Regex.IsMatch(fullId, @"^\d{9}$")) pref = fullId.Substring(7);

            _cboSuffix.SelectedIndex = 0;
            if (!string.IsNullOrEmpty(pref) && !pref.Equals("none", StringComparison.OrdinalIgnoreCase))
            {
                int si = _cboSuffix.Items.IndexOf(pref);
                if (si > 0)
                {
                    _cboSuffix.SelectedIndex = si;
                    _txtId.Text = fullId.Length > 2 ? fullId.Substring(0, fullId.Length - 2) : fullId;
                    return;
                }
            }
            _txtId.Text = fullId;
        }

        static string HzToMhz(string hz)
        {
            long v;
            if (long.TryParse(hz, out v) && v > 0)
                return (v / 1000000.0).ToString("0.000");
            return hz;
        }

        static string MhzToHz(string mhz)
        {
            double d;
            if (double.TryParse(mhz, out d) && d > 0)
                return ((long)Math.Round(d * 1000000.0)).ToString();
            return mhz;
        }

        static string NormalizePort(string port)
        {
            if (string.IsNullOrWhiteSpace(port)) return port;
            port = port.Trim();
            if (port.StartsWith(@"\\.\")) return port;
            int n;
            if (int.TryParse(port, out n) && n >= 10) return @"\\.\" + port;
            if (port.StartsWith("COM", StringComparison.OrdinalIgnoreCase) && !port.Contains(@"\"))
            {
                int cn;
                if (int.TryParse(port.Substring(3), out cn) && cn >= 10) return @"\\.\" + port;
            }
            return port;
        }

        bool SaveConfigFromUi()
        {
            string call = _txtCall.Text.Trim().ToUpperInvariant();
            if (call.Length < 3) { Warn("呼号至少 3 位"); return false; }
            string idBase = _txtId.Text.Trim();
            if (!Regex.IsMatch(idBase, @"^\d{6,7}$")) { Warn("DMR ID 本体填 6–7 位数字，两位后缀在下面「BM 账户后缀」里选"); return false; }
            string sufSel = _cboSuffix.SelectedIndex <= 0 ? "none" : _cboSuffix.Items[_cboSuffix.SelectedIndex].ToString();
            string id = idBase + (sufSel == "none" ? "" : sufSel);
            string port = NormalizePort(_txtPort.Text);
            if (string.IsNullOrWhiteSpace(port)) { Warn("串口不能为空"); return false; }

            _ini.Set("General", "Callsign", call);
            _ini.Set("General", "Id", id);
            _ini.Set("Modem", "Port", port);
            _ini.Set("Info", "TXFrequency", MhzToHz(_txtTx.Text.Trim()));
            _ini.Set("Info", "RXFrequency", MhzToHz(_txtRx.Text.Trim()));
            string addr = AddrFromCombo();
            if (string.IsNullOrWhiteSpace(addr)) { Warn("主服务器地址不能为空"); return false; }
            _ini.Set("DMR Network", "Address", addr);
            _ini.Set("DMR Network", "Port", _txtNetPort.Text.Trim());
            _ini.Set("DMR Network", "Password", _txtPass.Text.Trim());
            _ini.Set("Remote Control", "Enable", _chkRemote.Checked ? "1" : "0");
            _ini.Save();
            try { File.WriteAllText(SufCfgPath, sufSel); } catch { }

            _lblSub.Text = string.Format("{0} · {1} · TX {2} MHz · {3}",
                call, id, _txtTx.Text.Trim(), addr);
            _vPort.Text = port;
            _vMaster.Text = addr;
            _vFreq.Text = string.Format("{0} / {1} MHz", _txtTx.Text.Trim(), _txtRx.Text.Trim());
            return true;
        }

        void RefreshPorts()
        {
            string cur = _cboPort.SelectedItem as string;
            if (cur == null) cur = NormalizePort(_ini.Get("Modem", "Port"));
            _cboPort.Items.Clear();
            try
            {
                foreach (string p in SerialPortNames())
                    _cboPort.Items.Add(p);
            }
            catch { }
            if (_cboPort.Items.Count == 0) _cboPort.Items.Add(cmbFallback(cur));
            int idx = _cboPort.Items.IndexOf(cur);
            _cboPort.SelectedIndex = idx >= 0 ? idx : 0;
            _cboPort.SelectedIndexChanged += (s, e) =>
            {
                if (_cboPort.SelectedItem != null)
                    _txtPort.Text = NormalizePort(_cboPort.SelectedItem.ToString());
            };
        }

        static string cmbFallback(string cur) { return string.IsNullOrEmpty(cur) ? @"\\.\COM12" : cur; }

        static List<string> SerialPortNames()
        {
            var result = new List<string>();
            using (var key = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"HARDWARE\DEVICEMAP\SERIALCOMM"))
            {
                if (key != null)
                {
                    foreach (string name in key.GetValueNames())
                    {
                        object v = key.GetValue(name);
                        if (v != null)
                        {
                            string s = v.ToString();
                            if (!result.Contains(NormalizePort(s))) result.Add(NormalizePort(s));
                        }
                    }
                }
            }
            result.Sort();
            return result;
        }

        // ---------- process ----------
        void DetectExternalInstance()
        {
            Process[] all = Process.GetProcessesByName("MMDVMHost");
            if (all.Length > 0)
            {
                _external = true;
                SetState("外部实例在运行", Theme.Amber);
                _btnStartStop.Text = "停止";
                _btnStartStop.BackColor = Theme.Red;
                Info("检测到已有 MMDVMHost 在运行（不是本面板启动的），面板无法读取它的输出。点击“停止”后可改为由面板托管。");
            }
        }

        void ToggleHost()
        {
            if (_proc != null && !_proc.HasExited) { StopHost(); return; }
            if (_external) { StopHost(); return; }
            StartHost();
        }

        void StartHost()
        {
            string exe = HostExePath();
            if (!File.Exists(exe)) { Warn("找不到 MMDVMHost.exe，内置副本也没能释放出来：" + exe); return; }

            _autoRun = true;
            _sessionStart = DateTime.Now;
            var psi = new ProcessStartInfo(exe)
            {
                WorkingDirectory = _baseDir,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8,
                StandardErrorEncoding = Encoding.UTF8
            };

            try
            {
                _proc = new Process { StartInfo = psi, EnableRaisingEvents = true };
                _proc.OutputDataReceived += (s, e) => { if (e.Data != null) Post(delegate { HandleLine(e.Data); }); };
                _proc.ErrorDataReceived += (s, e) => { if (e.Data != null) Post(delegate { HandleLine("E: " + e.Data); }); };
                _proc.Exited += (s, e) => Post(delegate
                {
                    _external = false;
                    _dotRx.Tag = false; _dotRx.Invalidate();
                    _dotTx.Tag = false; _dotTx.Invalidate();
                    SetActivity(true, false); SetActivity(false, false);
                    if (_autoRun)
                    {
                        // 板子掉线、串口被抢、Host 自己崩：都当成可重试，别让面板停在「已停止」等人来点
                        string why = _exitWhy;
                        _exitWhy = null;
                        ScheduleRestart(why == null ? "MMDVMHost 已退出" : why);
                    }
                    else
                    {
                        SetState("已停止", Theme.Muted);
                        _btnStartStop.Text = "启动";
                        _btnStartStop.BackColor = Theme.Green;
                        Info("程序已退出");
                    }
                });
                _proc.Start();
                _proc.BeginOutputReadLine();
                _proc.BeginErrorReadLine();
                SetState("启动中…", Theme.Amber);
                _loginWarned = false;
                _btnStartStop.Text = "停止";
                _btnStartStop.BackColor = Theme.Red;
                Info("已启动 MMDVMHost（串口 " + NormalizePort(_ini.Get("Modem", "Port")) + "）");
            }
            catch (Exception ex)
            {
                Warn("启动失败：" + ex.Message);
                if (_autoRun) ScheduleRestart("启动失败：" + ex.Message);
            }
        }

        void StopHost()
        {
            // 用户明确点停止：把自动重连一起关掉
            _autoRun = false;
            _retryCount = 0;
            _sessionStart = DateTime.MinValue;
            _exitWhy = null;
            if (_retryTimer != null)
            {
                try { _retryTimer.Stop(); _retryTimer.Dispose(); } catch { }
                _retryTimer = null;
            }
            try
            {
                if (_proc != null && !_proc.HasExited) { _proc.Kill(); _proc.WaitForExit(3000); }
            }
            catch { }
            foreach (Process p in Process.GetProcessesByName("MMDVMHost"))
            {
                try { p.Kill(); } catch { }
            }
            _proc = null;
            _external = false;
            SetState("已停止", Theme.Muted);
            _btnStartStop.Text = "启动";
            _btnStartStop.BackColor = Theme.Green;
            SetActivity(true, false);
            SetActivity(false, false);
        }

        /// <summary>断链或崩溃后按 5→10→20→40→60 秒退避自动重启；上一轮跑满 2 分钟就重置次数</summary>
        void ScheduleRestart(string why)
        {
            if (_sessionStart != DateTime.MinValue && (DateTime.Now - _sessionStart).TotalMinutes >= 2)
                _retryCount = 0;
            _retryCount++;
            int delay = 5;
            for (int i = 1; i < _retryCount && delay < 60; i++) delay *= 2;
            if (delay > 60) delay = 60;

            SetState("断链重连中 · " + ShortWhy(why) + "（第 " + _retryCount + " 次，" + delay + " 秒后）", Theme.Amber);
            _btnStartStop.Text = "停止";
            _btnStartStop.BackColor = Theme.Red;
            Info("自动重连：第 " + _retryCount + " 次，原因=" + why + "，" + delay + " 秒后重启 MMDVMHost（点“停止”可取消）");

            if (_retryTimer != null) { try { _retryTimer.Stop(); _retryTimer.Dispose(); } catch { } }
            _retryTimer = new System.Windows.Forms.Timer { Interval = delay * 1000 };
            var t = _retryTimer;
            t.Tick += (ss, ee) =>
            {
                t.Stop(); t.Dispose();
                if (_retryTimer == t) _retryTimer = null;
                if (!_autoRun)
                {
                    SetState("已停止", Theme.Muted);
                    _btnStartStop.Text = "启动";
                    _btnStartStop.BackColor = Theme.Green;
                    return;
                }
                StartHost();
            };
            t.Start();
        }

        /// <summary>把原因压成几个字，状态芯片只放得下这个</summary>
        static string ShortWhy(string why)
        {
            if (string.IsNullOrEmpty(why)) return "原因未知";
            if (why.Contains("板子无应答")) return "板子无应答";
            if (why.Contains("蓝牙")) return "蓝牙链路断开";
            if (why.Contains("USB")) return "USB 链路断开";
            if (why.Contains("串口")) return "串口打不开";
            if (why.Contains("启动失败")) return "连不上设备";
            if (why.Contains("已退出")) return "Host 退出";
            return why.Length > 12 ? why.Substring(0, 12) : why;
        }

        void Post(Action a)
        {
            if (IsDisposed) return;
            try
            {
                if (InvokeRequired) BeginInvoke(a);
                else a();
            }
            catch { }
        }

        // ---------- log handling ----------
        static readonly Regex ReVoice = new Regex(@"received (network|RF) voice header from (\S+) to (.+)$", RegexOptions.Compiled);
        static readonly Regex ReDevice = new Regex(@"MMDVM protocol version: \d+, description: (.+)$", RegexOptions.Compiled);
        static readonly Regex ReAlias = new Regex(@"Talker Alias \(Data Format \d, Received (\d+)/(\d+) char\): '(.+)'", RegexOptions.Compiled);

        void HandleLine(string line)
        {
            AppendLog(line);
            string text = line;

            // 板子无应答时 MMDVMHost 会先打这句，然后自己重开串口；
            // 而它的 open() 在 readVersion 失败时把 m_serial 置 NULL，下一轮就对空指针开串口 —— 必崩。
            // PC 侧的 MMDVMHost.exe 是预编译的，改不了源码，只能在这里抢在崩溃前把它重启掉。
            if (_autoRun && _proc != null && !_proc.HasExited
                && text.IndexOf("No reply from the modem for some time", StringComparison.OrdinalIgnoreCase) >= 0)
            {
                Info("板子无应答：主动重启 MMDVMHost（不等它空指针崩溃）");
                _exitWhy = "板子无应答（主动重启）";
                try { _proc.Kill(); } catch { }
                return;
            }

            if (text.Contains("is starting")) { SetState("启动中…", Theme.Amber); return; }
            if (text.Contains("Opening the MMDVM")) { SetState("连接设备…", Theme.Amber); return; }

            Match m = ReDevice.Match(text);
            if (m.Success)
            {
                _vDevice.Text = m.Groups[1].Value.Trim();
                SetState("设备已连接", Theme.Green);
                return;
            }

            if (text.Contains("Logged into the master successfully"))
            {
                SetState("已登录主服务器", Theme.Green);
                _vMode.Text = "DMR";
                _loginWarned = false;
                return;
            }

            if (text.Contains("Login to the master has failed"))
            {
                SetState("BM 登录被拒", Theme.Red);
                _vMode.Text = "DMR";
                if (!_loginWarned)
                {
                    _loginWarned = true;
                    Warn("Brandmeister 拒绝了认证，正在重试。\r\n\r\n多半是「配置」里的 DMR ID 位数不对——照抄 Brandmeister 自助页那一串，多一位少一位都会失败；"
                       + "其次是主服务器密码填错。改完保存，重启主机即可。");
                }
                return;
            }

            if (text.Contains("Cannot open device"))
            {
                SetState("串口打不开", Theme.Red);
                if (text.Contains("err=0005")) Warn("串口被占用：可能已有一个 MMDVMHost 在运行，或别的软件占着该口。");
                else if (text.Contains("err=0002")) Warn("找不到该串口：确认蓝牙 SPP 已连接、盘符正确（COM10 以上要写 \\\\.\\COMxx）。");
                return;
            }

            m = ReVoice.Match(text);
            if (m.Success)
            {
                bool fromNet = m.Groups[1].Value == "network";
                string src = fromNet ? "网络" : "射频";
                string call = m.Groups[2].Value;
                string target = m.Groups[3].Value.Trim();
                AddCall(call, target, src);
                UpdateRecent(call, target, src);
                if (fromNet) SetActivity(false, true);   // 网络语音 → 热点发射到射频
                else SetActivity(true, true);            // 射频语音 → 热点接收
                return;
            }

            // 起：语音头 / 迟到入会；止：正常结束、丢包中断、用户超时、看门狗、数据结束
            // （MMDVMHost 每条终止都会打日志，所以不能靠超时去掐 8 秒，长话会被腰斩）
            if (text.Contains("received network late entry"))
            {
                SetActivity(false, true);
                return;
            }
            if (text.Contains("received RF late entry"))
            {
                SetActivity(true, true);
                return;
            }

            if (text.Contains("network end of voice transmission") || text.Contains("network watchdog has expired")
                || text.Contains("network user has timed out") || text.Contains("ended network data transmission"))
            {
                SetActivity(false, false);
                return;
            }

            if ((text.Contains("RF end of voice transmission") || text.Contains("RF voice transmission lost")
                || text.Contains("RF user has timed out") || text.Contains("ended RF data transmission")))
            {
                SetActivity(true, false);
                return;
            }

            m = ReAlias.Match(text);
            if (m.Success)
            {
                // 更新最新一条的呼号别名
                if (_grid.Rows.Count > 0)
                    _grid.Rows[0].Cells["call"].Value = m.Groups[3].Value.Trim();
                SetRecentName(m.Groups[3].Value.Trim());
                return;
            }

            if (text.Contains("GPS position ["))
            {
                int a = text.IndexOf("GPS position [") + "GPS position [".Length;
                int b = text.IndexOf(']', a);
                if (b > a) SetRecentGps(text.Substring(a, b - a).Trim());
            }
        }

        void AddCall(string call, string target, string src)
        {
            _callCount++;
            _lastCall = DateTime.Now;
            if (_grid.Rows.Count >= 200) _grid.Rows.RemoveAt(_grid.Rows.Count - 1);
            _grid.Rows.Insert(0, DateTime.Now.ToString("HH:mm:ss"), call, target, src);
            _vLast.Text = call;
        }

        // 接收 / 发射 状态灯：常驻显示，通话期间亮起并计时，结束或超时自动回到空闲
        void SetActivity(bool rx, bool on)
        {
            Panel bar = rx ? _rxBar : _txBar;
            Label name = rx ? _lblRxName : _txName;
            Label time = rx ? _lblRxTime : _lblTxTime;
            Panel dot = rx ? _dotRx : _dotTx;
            Color accent = rx ? Theme.Green : Theme.Red;
            Color bgOn = rx ? Color.FromArgb(20, 58, 38) : Color.FromArgb(66, 26, 26);

            if (rx) { _rxOn = on; if (on) _rxAt = DateTime.Now; }
            else { _txOn = on; if (on) _txAt = DateTime.Now; }

            if (bar != null) bar.BackColor = on ? bgOn : Theme.CardAlt;
            if (name != null) name.ForeColor = on ? accent : Theme.Muted;
            if (time != null)
            {
                time.ForeColor = on ? accent : Theme.Muted;
                if (!on) time.Text = "空闲";
            }
            if (dot != null) { dot.Tag = on; dot.Invalidate(); }
        }

        void AppendLog(string line)
        {
            if (_log.Lines.Length > 3000) _log.Clear();
            Color c = Theme.Text;
            string t = line.Length > 1 ? line.Substring(0, 1) : "";
            if (t == "E") c = Theme.Red;
            else if (t == "W") c = Theme.Amber;
            else if (t == "I") c = Theme.Accent;
            else if (t == "M") c = Theme.Text;

            _log.SelectionStart = _log.TextLength;
            _log.SelectionLength = 0;
            _log.SelectionColor = c;
            _log.AppendText(line + "\n");
            if (_logWin != null && !_logWin.IsDisposed)
            {
                _logWin.SelectionStart = _logWin.TextLength;
                _logWin.SelectionLength = 0;
                _logWin.SelectionColor = c;
                _logWin.AppendText(line + "\n");
                _logWin.ScrollToCaret();
            }
        }

        // ---------- 日志二级窗口 ----------

        void ShowLogWindow()
        {
            var f = new Form
            {
                Text = "运行日志 - MMDVM 控制台 v" + AppVersion,
                Size = new Size(920, 600),
                StartPosition = FormStartPosition.CenterParent,
                BackColor = Theme.Bg,
                ShowIcon = false,
                MinimizeBox = false
            };
            var box = new RichTextBox
            {
                Dock = DockStyle.Fill,
                BackColor = Theme.Sunken,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.None,
                Font = Theme.Mono(9F),
                ReadOnly = true,
                DetectUrls = false,
                ScrollBars = RichTextBoxScrollBars.Vertical
            };
            box.Rtf = _log.Rtf;
            box.SelectionStart = box.TextLength;
            box.ScrollToCaret();

            var bar = new FlowLayoutPanel
            {
                Dock = DockStyle.Top,
                Height = 42,
                FlowDirection = FlowDirection.LeftToRight,
                WrapContents = false,
                BackColor = Theme.Bg,
                Padding = new Padding(10, 8, 0, 0)
            };
            var btnCopy = Ui.Button("复制全部", Theme.CardAlt, Theme.Muted, 92, 26);
            btnCopy.Margin = new Padding(0, 0, 8, 0);
            btnCopy.Click += (s, e) =>
            {
                if (box.TextLength > 0)
                {
                    try { Clipboard.SetText(box.Text); } catch { }
                }
            };
            var btnClear = Ui.Button("清空", Theme.CardAlt, Theme.Muted, 72, 26);
            btnClear.Click += (s, e) => { _log.Clear(); box.Clear(); };
            bar.Controls.Add(btnCopy);
            bar.Controls.Add(btnClear);

            f.Controls.Add(box);
            f.Controls.Add(bar);
            _logWin = box;
            f.FormClosed += (s, e) => _logWin = null;
            f.Show(this);
        }

        // ---------- 最近通联卡片 ----------

        void LoadIdsDetail()
        {
            if (_idsTried) return;
            _idsTried = true;
            try
            {
                string path = Path.Combine(_baseDir, "ids-detail.dat");
                if (!File.Exists(path)) path = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "ids-detail.dat");
                if (!File.Exists(path)) return;
                var map = new Dictionary<string, string[]>(400000, StringComparer.OrdinalIgnoreCase);
                foreach (string line in File.ReadLines(path, Encoding.UTF8))
                {
                    if (line.Length < 3) continue;
                    string[] f = line.Split('|');
                    if (f.Length < 2 || f[0].Length == 0) continue;
                    map[f[0]] = f;
                    if (f[1].Length > 0) map[f[1]] = f;
                }
                _idsDetail = map;
            }
            catch { }
        }

        void UpdateRecent(string call, string target, string src)
        {
            if (_rcCall == null) return;
            LoadIdsDetail();
            // 新呼号进来前，先把当前这条整组推到左栏「上一条」
            if (!string.IsNullOrEmpty(call) && call != _rcRaw) PushPrev();
            _rcRaw = call ?? "";
            _rcGps = "";
            _rcAt = DateTime.Now;
            string[] f = null;
            if (!string.IsNullOrEmpty(call) && _idsDetail != null) _idsDetail.TryGetValue(call, out f);

            string display = call;
            string id = "";
            string name = "";
            string where = "";
            if (f != null)
            {
                id = f[0];
                if (f.Length > 1 && f[1].Length > 0) display = f[1];
                if (f.Length > 2) name = f[2];
                var parts = new List<string>();
                for (int i = 3; i <= 5 && i < f.Length; i++) if (f[i].Length > 0) parts.Add(f[i]);
                where = string.Join(", ", parts.ToArray());
            }
            else if (IsDigits(call)) id = call;

            _rcCall.Text = string.IsNullOrEmpty(display) ? "—" : display;
            _rcCall.ForeColor = Theme.Text;
            _rcId.Text = id.Length > 0 ? "DMR ID " + id : "DMR ID —";
            if (where.Length > 0) _rcWhere.Text = where;
            else if (_idsDetail == null) _rcWhere.Text = "城市 —";
            else _rcWhere.Text = "城市 —（库里没有这条）";
            _rcPos.Text = "位置 —" + (name.Length > 0 ? "   ·   " + name : "");

            var meta = new List<string>();
            if (!string.IsNullOrEmpty(target)) meta.Add("目标 " + target);
            if (!string.IsNullOrEmpty(src)) meta.Add(src);
            meta.Add(DateTime.Now.ToString("HH:mm:ss"));
            _rcMeta.Text = string.Join("   ·   ", meta.ToArray());

            if (_aprs != null && _aprs.Running) _aprs.Qso(string.IsNullOrEmpty(display) ? call : display, target, src);
        }

        // 把右栏当前这条搬到左栏
        void PushPrev()
        {
            if (_rc2Call == null || _rcCall == null) return;
            string cur = _rcCall.Text;
            if (string.IsNullOrEmpty(cur) || cur == "—") return;
            _rc2Call.Text = cur;
            _rc2Call.ForeColor = Theme.Text;
            _rc2Id.Text = _rcId.Text;
            _rc2Where.Text = _rcWhere.Text;
            string tail = _rcMeta.Text;
            int k = tail.LastIndexOf("   ·   ", StringComparison.Ordinal);
            string when = k > 0 ? tail.Substring(k + 7) : "";
            _rc2Meta.Text = "上次 " + (when.Length > 0 ? when : "--:--:--");
        }

        void SetRecentGps(string gps)
        {
            _rcGps = gps;
            if (_rcPos != null)
            {
                string tail = _rcPos.Text;
                int k = tail.IndexOf("   ·   ");
                string name = k > 0 ? tail.Substring(k) : "";
                _rcPos.Text = "位置 " + gps + name;
            }
        }

        void SetRecentName(string name)
        {
            if (_rcPos == null || string.IsNullOrEmpty(name)) return;
            string pos = _rcGps.Length > 0 ? ("位置 " + _rcGps) : "位置 —";
            _rcPos.Text = pos + "   ·   " + name;
        }

        static bool IsDigits(string s)
        {
            if (string.IsNullOrEmpty(s)) return false;
            foreach (char c in s) if (c < '0' || c > '9') return false;
            return true;
        }

        static string[] SplitCsv(string line)
        {
            var list = new List<string>();
            var sb = new StringBuilder();
            bool inQuote = false;
            for (int i = 0; i < line.Length; i++)
            {
                char ch = line[i];
                if (ch == '"')
                {
                    if (inQuote && i + 1 < line.Length && line[i + 1] == '"') { sb.Append('"'); i++; }
                    else inQuote = !inQuote;
                }
                else if (ch == ',' && !inQuote) { list.Add(sb.ToString()); sb.Length = 0; }
                else sb.Append(ch);
            }
            list.Add(sb.ToString());
            return list.ToArray();
        }

        void Tick()
        {
            if (_proc == null) TailExternalLog();
            // APRS 跟随系统定位时，每 15 秒刷一次坐标
            if (_aprs != null && _aprs.Running && _aprs.UseGps)
            {
                if (++_gpsTick >= 15)
                {
                    _gpsTick = 0;
                    double la, lo;
                    if (WinGps.TryGet(out la, out lo)) { _aprs.Lat = la; _aprs.Lon = lo; }
                }
            }
            if (_lastCall != DateTime.MinValue)
            {
                int sec = (int)(DateTime.Now - _lastCall).TotalSeconds;
                _vLast.Text = sec < 3 ? "刚刚" : (sec < 60 ? sec + " 秒前" : (sec / 60) + " 分钟前");
            }
            if (_rxOn)
            {
                double s = (DateTime.Now - _rxAt).TotalSeconds;
                // 结束行没到才当兜底：长话实测 20 秒以上，8 秒会把灯掐掉
                if (s > 35) SetActivity(true, false);
                else if (_lblRxTime != null) _lblRxTime.Text = s.ToString("0.0") + " 秒";
            }
            if (_txOn)
            {
                double s = (DateTime.Now - _txAt).TotalSeconds;
                if (s > 35) SetActivity(false, false);
                else if (_lblTxTime != null) _lblTxTime.Text = s.ToString("0.0") + " 秒";
            }
            if (_proc != null && !_proc.HasExited && _lblStateChip.Text.StartsWith("启动中") && _proc.StartTime.AddSeconds(8) < DateTime.Now)
                SetState("运行中", Theme.Green);
        }

        void TailExternalLog()
        {
            try
            {
                string path = Path.Combine(_baseDir, "MMDVM-" + DateTime.Now.ToString("yyyy-MM-dd") + ".log");
                if (!File.Exists(path)) return;
                if (path != _tailPath) { _tailPath = path; _tailPos = -1; }
                using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                {
                    long len = fs.Length;
                    // 首次只从当前末尾往后跟，不回放历史
                    if (_tailPos < 0 || _tailPos > len) { _tailPos = len; return; }
                    if (len <= _tailPos) return;

                    int want = (int)Math.Min(len - _tailPos, 4 * 1024 * 1024);
                    byte[] buf = new byte[want];
                    fs.Seek(_tailPos, SeekOrigin.Begin);
                    int read = 0;
                    while (read < want)
                    {
                        int n = fs.Read(buf, read, want - read);
                        if (n <= 0) break;
                        read += n;
                    }
                    // 只处理到最后一个换行为止，把可能被截断的半行留给下一轮。
                    // 原来用 StreamReader + fs.Position，预读缓冲会让位置跳过一批行，通联记录会漏。
                    int lastNl = -1;
                    for (int i = read - 1; i >= 0; i--) { if (buf[i] == (byte)'\n') { lastNl = i; break; } }
                    if (lastNl < 0) return;
                    _tailPos += lastNl + 1;

                    string text = Encoding.UTF8.GetString(buf, 0, lastNl + 1);
                    foreach (string raw in text.Split('\n'))
                    {
                        string s = raw.TrimEnd('\r');
                        if (s.Trim().Length > 0) HandleLine(s);
                    }
                }
            }
            catch { }
        }

        void SetState(string text, Color color)
        {
            _lblStateChip.Text = text;
            _lblStateChip.ForeColor = color;
            _vState.Text = text;
            _vState.ForeColor = color;

            // 状态文字长短不一（「断链重连中 · 板子无应答（第 1 次，5 秒后）」比「未启动」长得多），
            // 芯片按量出来的宽度走并靠右对齐，不然长文案会被截掉一半
            int w = Math.Max(96, TextRenderer.MeasureText(text, _lblStateChip.Font).Width + 18);
            if (w != _lblStateChip.Width)
            {
                _lblStateChip.Width = w;
                if (_lblStateChip.Parent != null)
                    _lblStateChip.Left = _lblStateChip.Parent.ClientSize.Width - 64 - w;
            }
            if (_btnRetry != null)
            {
                _btnRetry.Visible = text != null && text.StartsWith("断链重连中");
                _btnRetry.Left = _lblStateChip.Left - 8 - _btnRetry.Width;
            }
        }

        /// <summary>「立即重试」：把退避等待掐掉，马上重启 MMDVMHost</summary>
        void RetryNow()
        {
            if (!_autoRun) return;
            if (_retryTimer != null)
            {
                _retryTimer.Stop();
                _retryTimer.Dispose();
                _retryTimer = null;
            }
            Info("点“立即重试”，跳过剩余等待");
            StartHost();
        }

        void SendRemote(string cmd)
        {
            try
            {
                using (var udp = new UdpClient())
                {
                    byte[] data = Encoding.ASCII.GetBytes(cmd);
                    udp.Send(data, data.Length, new IPEndPoint(IPAddress.Loopback, 7642));
                }
                Info("已发送控制命令：" + cmd);
            }
            catch (Exception ex)
            {
                Warn("发送失败：" + ex.Message);
            }
        }

        void Info(string msg)
        {
            AppendLog("P: " + DateTime.Now.ToString("HH:mm:ss") + " [面板] " + msg);
        }

        void Warn(string msg)
        {
            AppendLog("W: " + DateTime.Now.ToString("HH:mm:ss") + " [面板] " + msg);
            SetState(msg.Length > 12 ? msg.Substring(0, 12) : msg, Theme.Red);
        }

        // 用户点的按钮，结果要用弹窗讲清楚（只写日志的话新手看不到）
        void Say(string msg, bool error = false)
        {
            AppendLog((error ? "W: " : "P: ") + DateTime.Now.ToString("HH:mm:ss") + " [面板] " + msg);
            if (error) SetState(msg.Length > 12 ? msg.Substring(0, 12) : msg, Theme.Red);
            MessageBox.Show(this, msg, error ? "出错了" : "完成",
                MessageBoxButtons.OK, error ? MessageBoxIcon.Warning : MessageBoxIcon.Information);
        }

        static void OpenPath(string path)
        {
            try { Process.Start(new ProcessStartInfo(path) { UseShellExecute = true }); }
            catch { }
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            // 不杀子进程，允许面板关闭后设备继续运行；APRS 上传线程要收掉
            try { if (_aprs != null) _aprs.Stop(); } catch { }
            base.OnFormClosing(e);
        }
    }

    class SrvEntry
    {
        public string Id = "";
        public string Host = "";
        public string Region = "";
        public int Port = 62031;
        public string State = "—";
        public string Name { get { return Id + " · " + Region; } }
    }

    // 手动添加 / 编辑服务器的小对话框
    class ServerEditForm : Form
    {
        public string SrvId = "", SrvRegion = "", SrvHost = "";
        public int SrvPort = 62031;
        TextBox _tId, _tRegion, _tHost, _tPort;

        static Label Lbl(string text, int x, int y)
        {
            return new Label { Text = text, ForeColor = Theme.Muted, AutoSize = true, Location = new Point(x, y) };
        }

        static TextBox Box(int x, int y, int w, string text)
        {
            return new TextBox
            {
                Text = text ?? "",
                BackColor = Theme.CardAlt,
                ForeColor = Theme.Text,
                BorderStyle = BorderStyle.FixedSingle,
                Font = Theme.Ui(9.5F),
                Width = w,
                Location = new Point(x, y)
            };
        }

        public ServerEditForm(SrvEntry cur)
        {
            Text = cur == null ? "添加服务器" : "编辑服务器";
            FormBorderStyle = FormBorderStyle.FixedDialog;
            StartPosition = FormStartPosition.CenterParent;
            MaximizeBox = false;
            MinimizeBox = false;
            ShowInTaskbar = false;
            ClientSize = new Size(360, 246);
            BackColor = Theme.Card;
            ForeColor = Theme.Text;
            Font = Theme.Ui(9F);

            if (cur != null) { SrvId = cur.Id; SrvRegion = cur.Region; SrvHost = cur.Host; SrvPort = cur.Port; }

            Controls.Add(Lbl("编号（如 4602，可留空）", 16, 16));
            _tId = Box(16, 36, 150, SrvId);
            Controls.Add(_tId);

            Controls.Add(Lbl("区域（如 中国）", 190, 16));
            _tRegion = Box(190, 36, 150, SrvRegion);
            Controls.Add(_tRegion);

            Controls.Add(Lbl("地址（域名或 IP）", 16, 72));
            _tHost = Box(16, 92, 324, SrvHost);
            Controls.Add(_tHost);

            Controls.Add(Lbl("端口", 16, 128));
            _tPort = Box(16, 148, 150, SrvPort.ToString());
            Controls.Add(_tPort);

            Controls.Add(Lbl("地址填 master.brandmeister.network 这类域名，或自建主机的 IP", 16, 176));

            var ok = Ui.Button("确定", Theme.Accent, Color.White, 84, 32);
            ok.Location = new Point(160, 202);
            ok.Click += (s, e) =>
            {
                string host = _tHost.Text.Trim();
                if (host.Length == 0) { MessageBox.Show(this, "地址不能为空", "添加服务器"); return; }
                int port;
                if (!int.TryParse(_tPort.Text.Trim(), out port) || port < 1 || port > 65535)
                { MessageBox.Show(this, "端口要填 1-65535 之间的数字", "添加服务器"); return; }
                SrvId = _tId.Text.Trim();
                SrvRegion = _tRegion.Text.Trim();
                SrvHost = host;
                SrvPort = port;
                DialogResult = DialogResult.OK;
                Close();
            };

            var cancel = Ui.Button("取消", Theme.CardAlt, Theme.Text, 84, 32);
            cancel.Location = new Point(256, 202);
            cancel.Click += (s, e) => { DialogResult = DialogResult.Cancel; Close(); };

            Controls.Add(ok);
            Controls.Add(cancel);
            AcceptButton = ok;
            CancelButton = cancel;
        }
    }

    class NavButton : Button
    {
        public int Index;
        bool _active;
        public bool Active
        {
            get { return _active; }
            set { _active = value; Invalidate(); }
        }

        public NavButton(string text, int index)
        {
            Index = index;
            Text = text;
            Size = new Size(text.Length * 16 + 24, 32);
            FlatStyle = FlatStyle.Flat;
            FlatAppearance.BorderSize = 0;
            ForeColor = Theme.Muted;
            Font = Theme.Ui(9F);
            BackColor = Theme.Bg;
            Cursor = Cursors.Hand;
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer, true);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.Clear(Theme.Bg);
            if (_active)
            {
                using (var b = new SolidBrush(Theme.Card))
                    g.FillRectangle(b, 0, 0, Width, Height);
                using (var p = new Pen(Theme.Accent, 2))
                    g.DrawLine(p, 6, Height - 3, Width - 6, Height - 3);
            }
            TextRenderer.DrawText(g, Text, Font, ClientRectangle,
                _active ? Theme.Text : Theme.Muted,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
        }
    }

    static class Ui
    {
        public static Button Button(string text, Color bg, Color fg, int w, int h)
        {
            var b = new Button
            {
                Text = text,
                BackColor = bg,
                ForeColor = fg,
                FlatStyle = FlatStyle.Flat,
                Size = new Size(w, h),
                Font = Theme.Ui(11F),
                Cursor = Cursors.Hand,
                TabStop = false
            };
            b.FlatAppearance.BorderSize = 0;
            return b;
        }
    }

    // APRS-IS 上传：登录后发一条位置包 + 一条状态包，之后按间隔重复（同时保活）
    class AprsClient
    {
        public string Host = "rotate.aprs2.net";
        public int Port = 14580;
        public string Call = "";
        public string Pass = "";
        public double Lat, Lon;
        public string Comment = "MMDVM DMR";
        public string Freq = "";
        public int IntervalMin = 10;
        /// <summary>状态包（>...online）心跳间隔，分钟，最小 60</summary>
        public int StatusIntervalMin = 60;
        public bool UseGps;
        public bool SendQso = true;
        DateTime _lastQso = DateTime.MinValue;
        double _lastGpsLa, _lastGpsLo;
        string _lastQsoCall = "";
        public Action<string> Log = delegate { };
        public Action<bool, string> State = delegate { };

        TcpClient _tcp;
        StreamWriter _w;
        Thread _th;
        volatile bool _run;
        volatile bool _online;
        DateTime _last = DateTime.MinValue;

        // 每次 Start/Stop 递增。断线重连、或刚停止又立刻启动时，旧线程凭代数不符立刻退出，
        // 否则会出现两个接收线程同时连着服务器、多个发送线程重复发位置包。
        int _gen;
        int _txGen;
        // _sendLock 只管生命周期字段（极快，不含网络 IO）；_writeLock 只包住写 socket。
        // 分开是为了「点停止」时不用等一次可能阻塞的写操作，否则界面会僵住。
        readonly object _sendLock = new object();
        readonly object _writeLock = new object();

        public bool Running { get { return _run; } }
        public bool Online { get { return _online; } }
        public DateTime LastSend { get { return _last; } }

        // 标准 APRS passcode：呼号去 SSID 后异或，取低 15 位
        public static int PasscodeOf(string call)
        {
            if (string.IsNullOrEmpty(call)) return -1;
            string c = call.Trim().ToUpperInvariant();
            int dash = c.IndexOf('-');
            if (dash > 0) c = c.Substring(0, dash);
            int h = 0x73e2;
            for (int i = 0; i < c.Length; i += 2)
            {
                h ^= (c[i] << 8);
                if (i + 1 < c.Length) h ^= c[i + 1];
            }
            return h & 0x7fff;
        }

        string Coords() { return Coords(Lat, Lon); }

        string Coords(double latIn, double lonIn)
        {
            double la = Math.Abs(latIn), lo = Math.Abs(lonIn);
            int lad = (int)la, lod = (int)lo;
            return string.Format("{0:00}{1:00.00}{2}/{3:000}{4:00.00}{5}",
                lad, (la - lad) * 60, latIn >= 0 ? 'N' : 'S',
                lod, (lo - lod) * 60, lonIn >= 0 ? 'E' : 'W');
        }

        string Tail()
        {
            var sb = new StringBuilder();
            sb.Append(Comment.Length > 0 ? Comment : "MMDVM DMR");
            double hz;
            if (Freq.Length > 0 && double.TryParse(Freq, out hz) && hz > 0)
                sb.Append(' ').Append((hz / 1000000.0).ToString("0.000")).Append("MHz");
            return sb.ToString();
        }

        /// <summary>
        /// 用指定坐标发位置包（GPS 模式下每个包现取现用，不再依赖启动时的冻结值）。
        /// 不能把 la/lo 写回 Lat/Lon：GPS 掉线时「退回固定坐标」要退回用户填的值，
        /// 而不是最后一次 GPS 点。
        /// </summary>
        public string PositionPacket(double la, double lo)
        {
            if (la == 0 && lo == 0) return null;
            return Call + ">APRS,TCPIP*:!" + Coords(la, lo) + "&" + Tail();
        }

        /// <summary>用当前 Lat/Lon 打包；GPS 的刷新在 NextPosition() 里做</summary>
        public string PositionPacket()
        {
            if (Lat == 0 && Lon == 0) return null;   // 没填坐标就只发状态
            return Call + ">APRS,TCPIP*:!" + Coords() + "&" + Tail();
        }

        public string StatusPacket()
        {
            return Call + ">APRS,TCPIP*:>" + Tail() + " online";
        }

        // 收到新呼号时发一条通联摘要，同一个呼号 60 秒内只发一次
        public void Qso(string call, string target, string src)
        {
            if (!SendQso || !_run) return;
            if (string.IsNullOrEmpty(call)) return;
            if (call == _lastQsoCall && (DateTime.Now - _lastQso).TotalSeconds < 60) return;
            _lastQsoCall = call;
            _lastQso = DateTime.Now;
            string t = (target ?? "").Trim();
            string s = (src ?? "").Trim();
            if (s == "网络") s = "NET";
            else if (s == "射频") s = "RF";
            var sb = new StringBuilder();
            sb.Append("RX ").Append(call);
            if (t.Length > 0) sb.Append(' ').Append(t);
            if (s.Length > 0) sb.Append(' ').Append(s);
            string pkt = Call + ">APRS,TCPIP*:>" + sb.ToString();
            // 这个调用来自界面刷新和日志回调，不能在 UI 线程上直接写 socket：
            // 服务器一慢，整个界面就跟着卡住
            ThreadPool.QueueUserWorkItem(delegate (object st) { Send(pkt); });
        }

        public void Start()
        {
            lock (_sendLock)
            {
                if (_run) return;
                _run = true;
                _online = false;
                _last = DateTime.MinValue;
                _gen++;
                int gen = _gen;
                _th = new Thread(delegate () { Loop(gen); });
                _th.IsBackground = true;
                _th.Name = "aprs-rx";
                _th.Start();
            }
        }

        public void Stop()
        {
            TcpClient tcp;
            // 先发下线状态：否则 APRS-IS 上会一直显示这个台站在线，
            // 别人看你还停在最后那个坐标上
            try { SendOffline(); } catch { }
            lock (_sendLock)
            {
                _run = false;
                _gen++;            // 让所有在跑的旧线程失效
                _online = false;
                _th = null;
                tcp = _tcp;
                _tcp = null;
                _w = null;
            }
            try { if (tcp != null) tcp.Close(); } catch { }
            State(false, "已停止");
        }

        bool Send(string line)
        {
            if (line == null) return false;
            StreamWriter w;
            lock (_sendLock) { w = _w; }
            if (w == null) return false;
            try
            {
                lock (_writeLock) { w.WriteLine(line); }   // AutoFlush=true，不需要再 Flush
                _last = DateTime.Now;
                Log("> " + line);
                return true;
            }
            catch (Exception ex) { Log("× 发送失败：" + ex.Message); return false; }
        }

        void Loop(int gen)
        {
            while (_run && gen == _gen)
            {
                TcpClient tcp = null;
                try
                {
                    Log("连接 " + Host + ":" + Port + " …");
                    tcp = new TcpClient();
                    tcp.Connect(Host, Port);
                    if (!_run || gen != _gen) break;

                    var st = tcp.GetStream();
                    var rd = new StreamReader(st, Encoding.ASCII);
                    var w = new StreamWriter(st, Encoding.ASCII) { AutoFlush = true, NewLine = "\r\n" };
                    lock (_sendLock) { _tcp = tcp; _w = w; }

                    string login = "user " + Call + " pass " + Pass + " vers MMDVM-Panel " + Ver.Cur;
                    try { w.WriteLine(login); } catch { }
                    // passcode 一律不进日志，截屏/贴图不外泄
                    Log("> user " + Call + " pass **** vers MMDVM-Panel " + Ver.Cur);
                    State(true, "已连上 " + Host + "，等待确认");

                    int txGen;
                    lock (_sendLock) { txGen = ++_txGen; }
                    var sender = new Thread(delegate () { SendLoop(gen, txGen); });
                    sender.IsBackground = true;
                    sender.Name = "aprs-tx";
                    sender.Start();

                    string line;
                    while (_run && gen == _gen && (line = rd.ReadLine()) != null)
                    {
                        line = line.Trim();
                        if (line.Length == 0) continue;
                        Log("< " + line);
                        if (line.StartsWith("# logresp"))
                        {
                            if (line.IndexOf("unverified", StringComparison.OrdinalIgnoreCase) >= 0)
                            { _online = false; State(false, "Passcode 不对：服务器只让读，发不出去"); }
                            else if (line.IndexOf("verified", StringComparison.OrdinalIgnoreCase) >= 0)
                            { _online = true; State(true, "已登录 APRS-IS，正在上传"); }
                        }
                    }
                }
                catch (Exception ex) { if (_run && gen == _gen) Log("× " + ex.Message); }

                _online = false;
                lock (_sendLock)
                {
                    // 只清理自己这一代的连接，别把新连接的句柄关掉
                    if (ReferenceEquals(_tcp, tcp)) { _tcp = null; _w = null; }
                }
                try { if (tcp != null) tcp.Close(); } catch { }

                if (_run && gen == _gen)
                {
                    State(false, "连接断开，5 秒后重连");
                    Log("连接断开，5 秒后重连…");
                    for (int i = 0; i < 50 && _run && gen == _gen; i++) Thread.Sleep(100);
                }
            }
        }

        void SendLoop(int gen, int txGen)
        {
            // 状态包只在登录成功后发一次，之后按 StatusIntervalMin 走长周期心跳。
            // 原来它跟着每个位置包一起发：10 分钟一条 >...online，APRS-IS 对同一台站的
            // 同类报文有节流，重复发多了会被服务器罚。
            DateTime lastStatus;
            Send(NextPosition());
            Send(StatusPacket());
            lastStatus = DateTime.Now;
            while (_run && gen == _gen && txGen == _txGen)
            {
                Thread.Sleep(30000);
                if (!_run || gen != _gen || txGen != _txGen) break;
                if ((DateTime.Now - _last).TotalMinutes >= Math.Max(1, IntervalMin))
                    Send(NextPosition());
                if ((DateTime.Now - lastStatus).TotalMinutes >= Math.Max(60, StatusIntervalMin))
                {
                    Send(StatusPacket());
                    lastStatus = DateTime.Now;
                }
            }
        }

        /// <summary>
        /// 下一次位置包。GPS 模式下每次重新读系统定位，取不到就退回固定坐标；
        /// 原来 UseGps 只在 StartAprs 里读一次，跑一小时还是起点坐标。
        /// </summary>
        string NextPosition()
        {
            if (!UseGps) return PositionPacket();
            double la, lo;
            if (WinGps.TryGet(out la, out lo))
            {
                if (Math.Abs(la - _lastGpsLa) > 0.0001 || Math.Abs(lo - _lastGpsLo) > 0.0001)
                {
                    _lastGpsLa = la; _lastGpsLo = lo;
                    Log("位置已更新：" + la.ToString("0.0000") + ", " + lo.ToString("0.0000"));
                }
                return PositionPacket(la, lo);
            }
            if (Lat == 0 && Lon == 0)
            {
                Log("系统定位不可用，且没有固定坐标可退，本次不发位置包");
                return null;
            }
            Log("系统定位暂不可用，本次用固定坐标 " + Lat.ToString("0.0000") + ", " + Lon.ToString("0.0000"));
            return PositionPacket();
        }

        /// <summary>
        /// 停止时补一条状态报文。注意 APRS-IS 没有「下线」报文，这条只是把台站的状态文本
        /// 改成 offline；服务器上的「在线」按 last heard 时间算，会在一段时间后自然过期。
        /// </summary>
        public void SendOffline()
        {
            try
            {
                StreamWriter w;
                lock (_sendLock) { w = _w; }
                if (w == null || Call.Length == 0) return;
                lock (_writeLock) { w.WriteLine(Call + ">APRS,TCPIP*:>offline"); }
                Log("> " + Call + ">APRS,TCPIP*:>offline");
            }
            catch { }
        }
    }

    // Windows 系统定位（System.Device），用反射调，不依赖编译期引用
    static class WinGps
    {
        static object _watcher;
        static Type _type;
        static bool _started;

        public static bool TryGet(out double lat, out double lon)
        {
            lat = 0; lon = 0;
            try
            {
                if (!_started)
                {
                    _type = Type.GetType("System.Device.Location.GeoCoordinateWatcher, System.Device", false);
                    if (_type == null) return false;
                    _watcher = Activator.CreateInstance(_type);
                    _type.GetMethod("Start").Invoke(_watcher, null);
                    _started = true;
                }
                object pos = _type.GetProperty("Position").GetValue(_watcher, null);
                if (pos == null) return false;
                object loc = pos.GetType().GetProperty("Location").GetValue(pos, null);
                if (loc == null) return false;
                var la = loc.GetType().GetProperty("Latitude");
                var lo = loc.GetType().GetProperty("Longitude");
                if (la == null || lo == null) return false;
                lat = (double)la.GetValue(loc, null);
                lon = (double)lo.GetValue(loc, null);
                return Math.Abs(lat) > 0.0001 && Math.Abs(lon) > 0.0001;
            }
            catch { return false; }
        }
    }

    class IniFile
    {
        readonly List<string> _lines = new List<string>();
        public string Path { get; private set; }

        public IniFile(string path)
        {
            Path = path;
            if (File.Exists(path))
            {
                string[] all = File.ReadAllLines(path, new UTF8Encoding(false));
                _lines.AddRange(all);
            }
        }

        static bool IsSection(string line, out string name)
        {
            name = null;
            string s = line.Trim();
            if (s.Length > 2 && s[0] == '[' && s[s.Length - 1] == ']')
            {
                name = s.Substring(1, s.Length - 2);
                return true;
            }
            return false;
        }

        void Bounds(string section, out int start, out int end)
        {
            start = -1; end = _lines.Count;
            string n;
            for (int i = 0; i < _lines.Count; i++)
            {
                if (IsSection(_lines[i], out n) && string.Equals(n, section, StringComparison.OrdinalIgnoreCase))
                {
                    start = i;
                    for (int j = i + 1; j < _lines.Count; j++)
                    {
                        string s2;
                        if (IsSection(_lines[j], out s2)) { end = j; break; }
                    }
                    return;
                }
            }
        }

        public string Get(string section, string key, string def = "")
        {
            int start, end;
            Bounds(section, out start, out end);
            if (start < 0) return def;
            for (int i = start + 1; i < end; i++)
            {
                string s = _lines[i];
                int eq = s.IndexOf('=');
                if (eq <= 0) continue;
                if (string.Equals(s.Substring(0, eq).Trim(), key, StringComparison.OrdinalIgnoreCase))
                    return s.Substring(eq + 1).Trim();
            }
            return def;
        }

        public void Set(string section, string key, string value)
        {
            int start, end;
            Bounds(section, out start, out end);
            if (start < 0)
            {
                _lines.Add("");
                _lines.Add("[" + section + "]");
                _lines.Add(key + "=" + value);
                return;
            }
            int insertAt = end;
            for (int i = start + 1; i < end; i++)
            {
                string s = _lines[i];
                int eq = s.IndexOf('=');
                if (eq <= 0) continue;
                if (string.Equals(s.Substring(0, eq).Trim(), key, StringComparison.OrdinalIgnoreCase))
                {
                    _lines[i] = key + "=" + value;
                    return;
                }
            }
            // 插入到该段最后一个非空行之后
            int last = start;
            for (int i = start + 1; i < end; i++)
                if (_lines[i].Trim().Length > 0) last = i;
            _lines.Insert(last + 1, key + "=" + value);
        }

        public void Save()
        {
            File.WriteAllText(Path, string.Join("\r\n", _lines.ToArray()) + "\r\n", new UTF8Encoding(false));
        }
    }
}
