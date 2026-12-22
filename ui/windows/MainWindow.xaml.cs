using System.Diagnostics;
using System.Numerics;
using System.Runtime.InteropServices;
using System.Text.Json;
using Drift.Core;
using Drift.Stage;
using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Path = Microsoft.UI.Xaml.Shapes.Path;
using Windows.ApplicationModel.DataTransfer;
using Windows.Graphics;
using VirtualKey = Windows.System.VirtualKey;
using VirtualKeyModifiers = Windows.System.VirtualKeyModifiers;
using Windows.UI;
using D = Drift.Design.Design;
using CoreFile = Drift.Core.FileInfo;

namespace Drift;

/// The window: routes (home, devices, waiting, request, transfer, done, activity, settings), the
/// dock of running transfers, and the stage. Ported from design/prototype/motion-studies.html.
public sealed partial class MainWindow : Window
{
    private enum Route { Home, Devices, Waiting, Request, Transfer, Done, Activity, Settings }
    private enum TState { Connecting, Request, Waiting, Xfer, Done, Declined, Cancelled, Failed }

    private sealed class Transfer
    {
        public ulong Share;
        public bool Incoming;
        public string Peer = "Phone";
        public CoreFile[] Files = [];
        public string? Pin;
        public TState State;
        public long Done, Total;
        public double Bps;
        public string Medium = "bluetooth";
        public string? SavedPath;
        public List<string> SavedPaths = new();
        public int[] Results()
        {
            if (State == TState.Done) return Files.Select(_ => 1).ToArray();
            long left = Done;
            var broken = false;
            var res = new List<int>();
            foreach (var f in Files)
            {
                if (!broken && left >= f.Size) { left -= f.Size; res.Add(1); }
                else if (!broken && left > 0) { broken = true; left = 0; res.Add(2); }
                else { broken = true; res.Add(0); }
            }
            return res.ToArray();
        }
        public int Texts;
        public long SetupMs;       // how long the fast link took to set up
        public bool? StayedOnline; // measured while on a direct/hosted link (null = not measured)
        public bool Drift, Trusted;  // the other side runs Drift / is a trusted Drift device
        public string? TextKind;   // url | text | address | phone
        public string? TextBody;   // what arrived
        public List<string>? SendPaths; // outgoing: what was sent (Try again after a failure)
        public List<string>? SendNames;
        public List<string>? SendKinds;
        public long MovingSinceMs;       // when it started moving (to notice it's stuck on Bluetooth)
        public bool WarnedSlow;
        public long SlowSinceMs;         // on a fast link: since when it has been slow (0 = it isn't)
        public bool WarnedWeak;
        public bool Warned24, WarnedCoChannel;
        public bool IsLink => TextKind == "url" && TextBody is { } u && (u.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || u.StartsWith("https://", StringComparison.OrdinalIgnoreCase));
        public long EndedMs;
        public double P => Total > 0 ? Math.Clamp((double)Done / Total, 0, 1) : 0;
        public long Size => Total > 0 ? Total : Files.Sum(f => f.Size);
        private string TextNoun => TextKind switch { "url" => "a link", "phone" => "a phone number", "address" => "an address", _ => "some text" };
        public string Title => Files.Length == 0 && Texts > 0 ? char.ToUpper(TextNoun[0]) + TextNoun[1..]
            : (Files.Length == 1 ? Files[0].Name : Files.Length > 1 ? $"{Files.Length} files" : "Files") + (Texts > 0 ? $" and {TextNoun}" : "");
        public bool TextOnly => Files.Length == 0 && Texts > 0;
        public bool Active => State is TState.Connecting or TState.Request or TState.Waiting or TState.Xfer;
    }

    private sealed class Settings
    {
        public string Name { get; set; } = Environment.MachineName;
        public string Look { get; set; } = "ink";
        public bool Details { get; set; }
        /// Visible to everyone nearby all the time (a tray app that can always receive).
        public bool AlwaysVisible { get; set; }
        /// Start Drift when you sign in to Windows.
        public bool OpenAtSignIn { get; set; }
        public bool KeepInTray { get; set; } = true;
        public string Folder { get; set; } = System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "DriftX");
        public string CollisionMode { get; set; } = "rename";
        public List<string> CustomFolders { get; set; } = new();
    }

    private readonly ICore _core;
    private readonly DispatcherQueue _dq;
    private readonly StageModel _m = new();
    private IStageRenderer _renderer = new InkRenderer();
    private Palette _pal;
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private double _last, _tick, _lastDraw;
    private int _cancelledBeforeId;                 // sends cancelled before the core gave them an id
    private readonly HashSet<ulong> _ignoredShares = new();
    private Settings _s = new();
    private bool _everyone = true;
    private double _visLeft = 600;
    private double _scale = 1, _largeW = 720, _largeH = 1000;
    private bool _isLarge = true;
    private PointInt32? _largePos, _smallPos;
    private bool _presetChanging;
    private DispatcherQueueTimer? _animTimer;
    private double _animT;
    private int _animFromX, _animFromY, _animFromW, _animFromH;
    private int _animToX, _animToY, _animToW, _animToH;
    private const double StageLift = 64;

    private Route _route = Route.Home;
    private Transfer? _focus;
    private readonly List<Transfer> _transfers = new();
    private List<string> _sendPaths = new();
    private List<string> _sendNames = new();
    private List<string> _sendKinds = new();
    private (string kind, string body)? _sendText; // a link or some text to send instead of files

    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(nint hwnd);

    public MainWindow(ICore core)
    {
        InitializeComponent();
        _core = core;
        _dq = DispatcherQueue.GetForCurrentThread();
        _pal = new Palette(D.Fg, D.Bg, D.Grey1, D.Grey2);
        Shell.DataDir.Migrate();
        LoadSettings();
        SetLook(_s.Look);
        SetupChrome();
        SetupShell();
        // updates: Drift only says there's one (never mid-transfer); the user decides
        _ = Shell.Updates.Run(v => _dq.TryEnqueue(() => { if (!_transfers.Any(t => t.Active)) OfferUpdate(v); }));

        Root.KeyboardAccelerators.Add(Accel(VirtualKey.Escape, VirtualKeyModifiers.None, () => Back()));
        // Ctrl+V sends what's copied, except while typing in a text box (that's a normal paste)
        var paste = new KeyboardAccelerator { Key = VirtualKey.V, Modifiers = VirtualKeyModifiers.Control };
        paste.Invoked += (sender, e) =>
        {
            if (Content.XamlRoot != null && FocusManager.GetFocusedElement(Content.XamlRoot) is TextBox) return;
            e.Handled = true;
            _ = PasteToSend();
        };
        Root.KeyboardAccelerators.Add(paste);
        if (core is MockCore mock)
        {
            // Dev: Ctrl+1 a phone sends a photo, Ctrl+2 an album.
            Root.KeyboardAccelerators.Add(Accel(VirtualKey.Number1, VirtualKeyModifiers.Control, () => mock.SimulateIncoming(1)));
            Root.KeyboardAccelerators.Add(Accel(VirtualKey.Number2, VirtualKeyModifiers.Control, () => mock.SimulateIncoming(2)));
            Root.KeyboardAccelerators.Add(Accel(VirtualKey.Number4, VirtualKeyModifiers.Control, () => mock.SimulateIncoming(3)));
            Root.KeyboardAccelerators.Add(Accel(VirtualKey.Number5, VirtualKeyModifiers.Control, () => mock.SimulateDrift()));
            // Ctrl+3: the notice card, as when Google's Quick Share is running
            Root.KeyboardAccelerators.Add(Accel(VirtualKey.Number3, VirtualKeyModifiers.Control, () => ShowNotice("Quit Google Quick Share", "Phones may reach it instead of DriftX.", action: ("Quit it", QuitGoogleQuickShare))));
        }

        _core.Event += e => _dq.TryEnqueue(() => OnCore(e));
        var window = AppWindow;
        Closed += (_, _) =>
        {
            window.Changed -= OnAppWindowChanged;
            Activated -= OnWindowActivated;
            SetFrameLoop(false);
            _visTimer?.Stop();
            _tray?.Dispose();
            _notices?.Dispose();
            _core.Dispose();
        };
        _core.Start(_s.Name, _s.Folder); // the name phones show
        _core.SetVisible(_everyone);     // the app opens visible for 10 minutes
        Go(Route.Home);
        window.Changed += OnAppWindowChanged;
        Activated += OnWindowActivated;
        SyncFrameLoop();
        if (Environment.GetCommandLineArgs().Contains("--demo")) _ = Demo();
        // Dev: `--notice` shows the notice card 1 s after start (for frame captures).
        if (Environment.GetCommandLineArgs().Contains("--notice")) Once(1000, () => ShowNotice("Quit Google Quick Share", "Phones may reach it instead of DriftX.", action: ("Quit it", QuitGoogleQuickShare)));
        // Dev: `--link` makes the mock phone send a link 1 s after start.
        if (Environment.GetCommandLineArgs().Contains("--link") && _core is MockCore lm) Once(1000, () => lm.SimulateIncoming(3));
        // Dev: `--drift` has a mock Drift device send at 1 s and again at 9 s (trust flow).
        if (Environment.GetCommandLineArgs().Contains("--drift") && _core is MockCore dm) { Once(1000, dm.SimulateDrift); Once(9000, dm.SimulateDrift); }
        // Dev: `--send <file>...` goes straight to choosing a device (for testing without a picker).
        var args = Environment.GetCommandLineArgs();
        var si = Array.IndexOf(args, "--send");
        if (si >= 0) ChooseDevice(args.Skip(si + 1).TakeWhile(a => !a.StartsWith("--")).ToList());
    }

    private static KeyboardAccelerator Accel(VirtualKey k, VirtualKeyModifiers mods, Action a)
    {
        var acc = new KeyboardAccelerator { Key = k, Modifiers = mods };
        acc.Invoked += (_, e) => { e.Handled = true; a(); };
        return acc;
    }

    private void SetupChrome()
    {
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(DragRegion);
        _hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        _scale = GetDpiForWindow(_hwnd) / 96.0;
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        _largeH = Math.Min(960, Math.Max(520, area.Height / _scale - 64));
        _largeW = Math.Min(Math.Min(700, area.Width / _scale - 24), Math.Max(460, Math.Round(_largeH * 0.70)));
        if (AppWindow.Presenter is OverlappedPresenter p)
        {
            p.IsResizable = false;
            p.IsMaximizable = false;
            p.IsMinimizable = true;
            p.SetBorderAndTitleBar(true, false);
        }
        _isLarge = true;
        ApplyPresetSize();
        AppWindow.Title = "DriftX";
        if (MaxButton != null) MaxButton.Content = "\u2750";
    }

        private void ApplyPresetSize()
    {
        if (_hwnd == 0) _hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        _scale = GetDpiForWindow(_hwnd) / 96.0;
        double w = _isLarge ? _largeW : 460;
        double h = _isLarge ? _largeH : 600;
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        int pw = (int)(w * _scale), ph = (int)(h * _scale);
        AppWindow.ResizeClient(new SizeInt32(pw, ph));
        var want = _isLarge ? _largePos : _smallPos;
        int newX, newY;
        if (want is PointInt32 wp)
        {
            newX = wp.X; newY = wp.Y;
        }
        else if (_largePos == null && _smallPos == null)
        {
            newX = area.X + (area.Width - pw) / 2;
            newY = area.Y + (area.Height - ph) / 2;
        }
        else
        {
            var pos = AppWindow.Position;
            var sz = AppWindow.Size;
            newX = (int)Math.Round(pos.X + sz.Width / 2.0 - pw / 2.0);
            newY = (int)Math.Round(pos.Y + sz.Height / 2.0 - ph / 2.0);
        }
        newX = Math.Max(area.X, Math.Min(newX, area.X + area.Width - pw));
        newY = Math.Max(area.Y, Math.Min(newY, area.Y + area.Height - ph));
        AppWindow.Move(new PointInt32(newX, newY));
        if (_isLarge) _largePos = new PointInt32(newX, newY); else _smallPos = new PointInt32(newX, newY);
    }

    // =========================================================================== core events

    private Transfer? Find(ulong share) => _transfers.FirstOrDefault(t => t.Share == share);

    private void OnCore(CoreEvent e)
    {
        switch (e.T)
        {
            case "warning":
                ShowNotice(e.Text ?? "Something needs a look", e.Detail,
                    action: e.Code == "quick_share" ? ("Quit it", QuitGoogleQuickShare) : null);
                if (!InFront) _notices?.Failed(e.Text ?? "DriftX needs a look");
                break;
            case "device_found" when e.Id != null && _route == Route.Devices:
                // Link details adds whether it runs Drift; otherwise just the name and kind
                AddDevice(e.Id, e.Name ?? e.Id, (e.Kind ?? "") + (_s.Details && e.Drift ? " · drift" : ""));
                break;
            case "device_lost" when e.Id != null:
                _m.RemoveNode(e.Id);
                break;
            case "incoming":
            {
                var t = new Transfer { Share = e.Share, Incoming = true, Peer = e.From ?? "A phone", Files = e.Files ?? [], Pin = e.Pin, State = TState.Request, Texts = e.Texts, TextKind = e.TextKind, Drift = e.Drift, Trusted = e.Trusted };
                _transfers.Insert(0, t);
                if (e.Auto)
                {
                    // a trusted Drift device: no prompt, straight to the transfer
                    t.State = TState.Xfer;
                    if (_route is Route.Home or Route.Done or Route.Activity) Go(Route.Transfer, t); else RenderDock();
                    break;
                }
                if (_route is Route.Home or Route.Done or Route.Activity) Go(Route.Request, t);
                else RenderDock(); // it waits in the dock, pulsing
                if (!InFront) _notices?.Incoming(t.Share, t.Peer, $"{t.Title}", t.Pin);
                break;
            }
            case "trusted":
                _trustedDevices = e.Devices ?? [];
                if (_route == Route.Settings) { _sheetSig = ""; RenderSheet(); }
                break;
            case "waiting":
            {
                // Our send got through to the phone: it now shows the same code.
                var t = _transfers.FirstOrDefault(t => !t.Incoming && t.Share == 0 && t.State == TState.Connecting)
                        ?? Find(e.Share);
                if (t == null && _cancelledBeforeId > 0)
                {
                    // the send the user cancelled before it had an id: stop it now, show nothing
                    _cancelledBeforeId--;
                    _ignoredShares.Add(e.Share);
                    _core.Cancel(e.Share);
                    break;
                }
                if (t == null) { t = new Transfer { Incoming = false }; _transfers.Insert(0, t); }
                t.Share = e.Share; t.Pin = e.Pin; t.State = TState.Waiting;
                if (e.Name != null) t.Peer = e.Name;
                if (e.Files is { Length: > 0 }) t.Files = e.Files;
                if (_focus == t && _route == Route.Waiting) Go(Route.Waiting, t);
                else RenderDock();
                break;
            }
            case "accepted" when Find(e.Share) is { } t:
                t.State = TState.Xfer;
                if (_focus == t && _route is Route.Waiting or Route.Request) Go(Route.Transfer, t);
                else RenderDock();
                break;
            case "medium" when Find(e.Share) is { } t:
                t.Medium = e.Medium ?? t.Medium;
                if (e.SetupMs > 0) t.SetupMs = e.SetupMs;
                if (t.Medium is "direct" or "hotspot" or "phone_hosted")
                {
                    var target = t;
                    Once(1500, () => CheckWindowsLink(target));
                }
                if (t.Medium is "direct" or "hotspot" or "phone_hosted")
                {
                    var target = t;
                    Once(1500, () => CheckWindowsLink(target));
                }
                if (t.Medium == "bluetooth" && t.Size >= 20_000_000 && !t.WarnedSlow)
                {
                    t.WarnedSlow = true;
                    ShowNotice("Using Bluetooth (slow)", "Wi-Fi Direct didn't connect. Cancel and retry after enabling Wi-Fi on both devices.", 0, ("Cancel", () => _core.Cancel(t.Share)));
                }
                break;
            case "progress" when Find(e.Share) is { } t:
                t.Done = e.Done; t.Total = e.Total; t.Bps = e.Bps;
                if (t.State is TState.Waiting or TState.Request or TState.Connecting) t.State = TState.Xfer;
                break;
            case "text" when Find(e.Share) is { } t:
                t.TextBody = e.Text;
                t.TextKind = e.TextKind ?? t.TextKind;
                break;
            case "saved" when Find(e.Share) is { } t:
            {
                if (string.IsNullOrEmpty(e.Path)) break;
                var finalPath = CategorizeSaved(e.Path);
                t.SavedPath = finalPath;
                t.SavedPaths.Add(finalPath);
                break;
            }
            case "done":
            {
                var t = Find(e.Share);
                if (t == null)
                {
                    if (_ignoredShares.Remove(e.Share)) break;
                    if (_cancelledBeforeId > 0) { _cancelledBeforeId--; break; } // the cancelled one, ended before it got far
                    // our send that never reached the phone: it waits as "Connecting" with no id
                    t = _transfers.LastOrDefault(x => !x.Incoming && x.Share == 0 && x.State == TState.Connecting);
                    if (t == null) break;
                    t.Share = e.Share;
                }
                switch (e.Outcome)
                {
                    case "completed": Finish(t, TState.Done, null); break;
                    case "declined": Finish(t, TState.Declined, t.Incoming ? null : $"{t.Peer} didn't accept"); break;
                    case "cancelled": Finish(t, TState.Cancelled, null); break;
                    case "stalled": Finish(t, TState.Failed, "The link stopped. Try again: Drift will use another one"); break;
                    default: Finish(t, TState.Failed, e.Error ?? "Something went wrong"); break;
                }
                break;
            }
        }
    }

    // ----------------------------------------------------------------- Blitz (easter egg)
    private readonly List<long> _blitzTaps = new();
    private readonly HashSet<ulong> _blitzUnlocked = new();
    private long _blitzAt;
    /// The Wi-Fi network Blitz took us off, to reconnect when the transfer ends.
    private string? _blitzProfile;

    private void OnBlitzTap(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
    {
        if (_route != Route.Transfer || _focus is not { State: TState.Xfer } t || _blitzUnlocked.Contains(t.Share)) return;
        var now = _clock.ElapsedMilliseconds;
        _blitzTaps.RemoveAll(x => now - x > 3000);
        _blitzTaps.Add(now);
        if (_blitzTaps.Count < 7) return;
        _blitzTaps.Clear();
        _blitzUnlocked.Add(t.Share);
        _blitzAt = now;
        RenderFooter(false);
    }

    /// Free the radio of the side that splits its airtime. On a Wi-Fi Direct link that's this PC (its
    /// Wi-Fi network on one channel, the phone's group on another): drop our Wi-Fi for the transfer
    /// (no admin needed) and reconnect when it ends. On the phone's own hotspot the phone is the one.
    private void RunBlitz(Transfer t)
    {
        if (t.Medium == "same_hotspot") { ShowNotice("Blitz is on the phone's side here", "On the phone: turn Wi-Fi off for this transfer. Its hotspot then runs at full speed.", 7000); return; }
        if (!IsDirect(t.Medium)) { ShowNotice("Blitz needs a direct link", "This transfer runs over your network or Bluetooth.", 5000); return; }
        try
        {
            var o = Netsh("wlan show interfaces");
            var line = o.Split('\n').FirstOrDefault(l => l.TrimStart().StartsWith("Profile ") || l.TrimStart().StartsWith("Profile\t"));
            var profile = line?.Split(':', 2).ElementAtOrDefault(1)?.Trim();
            if (string.IsNullOrEmpty(profile)) { ShowNotice("Already at full speed", "This PC isn't on another Wi-Fi network.", 5000); return; }
            _blitzProfile = profile;
            Netsh("wlan disconnect");
            ShowNotice("Blitz: Wi-Fi off for this transfer", $"The direct link gets the whole radio. Back on {profile} when it's done.", 6000);
        }
        catch { ShowNotice("Couldn't turn Wi-Fi off", "Try it from Quick Settings instead.", 6000); }
    }

    private void EndBlitz()
    {
        if (_blitzProfile is not { } p) return;
        _blitzProfile = null;
        try { Netsh($"wlan connect name=\"{p}\""); } catch { }
    }

    private static string Netsh(string args)
    {
        using var proc = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("netsh", args)
        {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true,
        })!;
        var o = proc.StandardOutput.ReadToEnd();
        proc.WaitForExit(5000);
        return o;
    }

    private void Finish(Transfer t, TState state, string? msg)
    {
        _notices?.Remove(t.Share);
        EndBlitz();
        if (!InFront)
        {
            if (state == TState.Done && t.Incoming && t.TextOnly && t.TextBody != null) _notices?.TextReceived(t.Share, $"{t.Title} from {t.Peer}", t.TextBody, t.IsLink);
            else if (state == TState.Done && t.Incoming) _notices?.Saved(t.Share, t.Title, t.SavedPath);
            else if (msg != null) _notices?.Failed(msg);
        }
        t.State = state;
        t.EndedMs = _clock.ElapsedMilliseconds;
        if (_focus == t && _route is Route.Transfer or Route.Waiting or Route.Request)
        {
            if (state == TState.Done) Go(Route.Done, t);
            else { Go(Route.Home); Toast(msg, Retry(t, state)); }
        }
        else { Toast(msg, Retry(t, state)); RenderDock(); }
    }

    // =========================================================================== routes

    private void Back()
    {
        if (_route == Route.Home) return;
        if (_route == Route.Devices) _core.Scan(false);
        Go(Route.Home);
    }

    private void Go(Route route, Transfer? focus = null)
    {
        _route = route;
        if (focus != null) _focus = focus;
        var t = _focus;

        BackButton.Visibility = route == Route.Home ? Visibility.Collapsed : Visibility.Visible;
        Mark.Visibility = route == Route.Home ? Visibility.Visible : Visibility.Collapsed;
        HomeIcons.Visibility = route == Route.Home ? Visibility.Visible : Visibility.Collapsed;
        Meta.Margin = new Thickness(12, 0, route == Route.Home ? 6 : 0, 0);
        Crumb.Visibility = route == Route.Home ? Visibility.Collapsed : Visibility.Visible;
        Crumb.Text = route switch
        {
            Route.Devices or Route.Waiting => "Send",
            Route.Request => "Receive",
            Route.Transfer => t?.Incoming == true ? "Receiving" : "Sending",
            Route.Activity => "Activity",
            Route.Settings => "Settings",
            _ => "",
        };

        var sheet = route is Route.Activity or Route.Settings;
        switch (route)
        {
            case Route.Home or Route.Activity or Route.Settings: _m.Pose(StageMode.Idle, dim: sheet); break;
            case Route.Devices: _m.Pose(StageMode.Devices); break;
            case Route.Waiting when t?.Pin == null: _m.Pose(StageMode.Devices); break;
            case Route.Waiting or Route.Request: _m.Pose(StageMode.Pin, pin: t!.Pin, peer: t.Peer); break;
            case Route.Transfer: _m.Pose(StageMode.Ring, peer: t!.Peer, p: t.P); break;
            case Route.Done: _m.Pose(StageMode.Done); break;
        }
        if (route != Route.Devices && !(route == Route.Waiting && t?.Pin == null)) { Nodes.Children.Clear(); }

        SetInverted(false);
        _doneTimer?.Stop();
        if (route == Route.Done)
        {
            // Dark mode only: keep the screen black, no white flood/inversion.
            _doneTimer = Once(6000, () => { if (_route == Route.Done) Go(Route.Home); });
        }

        ShowSheet(sheet);
        var isSettings = route == Route.Settings;
        Headline.Visibility = sheet ? Visibility.Collapsed : Visibility.Visible;
        Subline.Visibility = route == Route.Activity ? Visibility.Collapsed : Visibility.Visible;
        Credits.Visibility = isSettings ? Visibility.Visible : Visibility.Collapsed;
        Credits.Text = "DriftX by IaemTary  ·  based on Drift by dan-el-7";
        Credits.Foreground = Brush(D.Grey1);
        Credits.Opacity = 0.90;
        Credits.Foreground = Brush(D.Grey1);
        Credits.Opacity = 0.90;
        Actions.Visibility = Visibility.Visible;
        Sheet.Margin = new Thickness(0, 48, 0, isSettings ? 88 : (route == Route.Activity ? 56 : 44));
        Footer.Padding = new Thickness(24, 0, 24, isSettings ? 12 : 70);
        if (sheet) { _sheetSig = ""; RenderSheet(); }
        RenderFooter(fresh: true);
        RenderDock();
    }

    private DispatcherQueueTimer? _doneTimer, _invertTimer;
    // Pending one-shot timers are held here until they fire: a DispatcherQueueTimer nobody
    // references can be collected before it ticks, and its callback silently never runs.
    private readonly HashSet<DispatcherQueueTimer> _pending = new();
    private DispatcherQueueTimer Once(double ms, Action a)
    {
        var t = _dq.CreateTimer();
        t.Interval = TimeSpan.FromMilliseconds(Math.Max(1, ms));
        t.IsRepeating = false;
        t.Tick += (_, _) => { _pending.Remove(t); a(); };
        _pending.Add(t);
        t.Start();
        return t;
    }

    // =========================================================================== footer

    private void RenderFooter(bool fresh)
    {
        var t = _focus;
        string h = "", p = "";
        var acts = new List<Button>();
        switch (_route)
        {
            case Route.Home:
                h = _everyone ? $"Visible as {_s.Name}" : "Hidden";
                p = !_everyone ? "Only you can send from here · drop or paste to send"
                    : _s.AlwaysVisible ? "Everyone nearby can see you · drop or paste to send"
                    : $"Everyone can see you for {Clock(_visLeft)} · drop or paste to send";
                acts.Add(Pill(!_everyone ? "Hidden" : _s.AlwaysVisible ? "Always" : "10 min", false, CycleVisibility));
                acts.Add(Pill("Media", false, () => _ = PickFiles("media")));
                acts.Add(Pill("Apps", false, () => _ = PickFiles("apps")));
                acts.Add(Link("History \u203a", () => Go(Route.Activity)));
                acts.Add(Pill("Files", false, () => _ = PickFiles("files")));
                acts.Add(Pill("Folder", false, () => _ = PickFolderToSend(), soft: true));
                break;
            case Route.Devices:
                h = _sendText is { } st ? (st.kind == "url" ? "Send a link" : "Send some text")
                    : $"Send {SendTitle()}";
                p = _m.Nodes.Count > 0 ? "Choose a device" : "Looking for nearby devices…";
                acts.Add(Pill("Cancel", false, () => { _core.Scan(false); Go(Route.Home); }));
                if (_sendText == null)
                {
                    acts.Add(Pill("Add media", false, () => _ = PickFiles("media", add: true)));
                    acts.Add(Pill("Add apps", false, () => _ = PickFiles("apps", add: true)));
                    acts.Add(Link("History \u203a", () => Go(Route.Activity)));
                    acts.Add(Pill("Add files", false, () => _ = PickFiles("files", add: true)));
                    acts.Add(Pill("Add folder", false, () => _ = PickFolderToSend(add: true)));
                }
                break;
            case Route.Waiting when t != null:
                h = t.Pin == null ? $"Connecting to {t.Peer}…" : $"Waiting for {t.Peer}";
                p = t.Pin == null ? "Hold on, this takes a moment" : "Check the code matches, then accept on the phone";
                acts.Add(Pill("Hide", false, Back));
                acts.Add(Pill("Cancel send", false, () =>
                {
                    if (t.Share != 0) _core.Cancel(t.Share);
                    else _cancelledBeforeId++;
                    Finish(t, TState.Cancelled, null);
                }));
                break;
            case Route.Request when t != null:
                h = $"{t.Peer} wants to send";
                p = t.TextOnly ? t.Title : $"{t.Title} · {Mb(t.Size)}";
                acts.Add(Pill("Decline", false, () => { _core.Respond(t.Share, false); Finish(t, TState.Declined, null); }));
                if (t.Drift && !t.Trusted)
                    acts.Add(Pill("Always accept", false, () => { _core.Respond(t.Share, true); _core.Trust(t.Share); t.Trusted = true; _notices?.Remove(t.Share); t.State = TState.Xfer; Go(Route.Transfer, t); }));
                acts.Add(Pill("Accept", true, () =>
                {
                    if (!HasSpace(t))
                    {
                        ShowNotice("Not enough space", $"Need {Mb(t.Size)} but there isn't enough free space in {_s.Folder}.", 6000);
                        return;
                    }
                    _core.Respond(t.Share, true); _notices?.Remove(t.Share); t.State = TState.Xfer; Go(Route.Transfer, t);
                }));
                break;
            case Route.Transfer when t != null:
                h = t.Title;
                p = XferLine(t);
                acts.Add(Pill("Hide", false, Back));
                acts.Add(Pill("Cancel", false, () => _core.Cancel(t.Share)));
                if (_blitzUnlocked.Contains(t.Share) && t.State == TState.Xfer) acts.Add(Pill("Blitz", true, () => RunBlitz(t)));
                break;
            case Route.Done when t is { Incoming: true, TextOnly: true }:
            {
                h = t.TextKind == "url" ? "Link received" : t.TextKind == "phone" ? "Number received" : t.TextKind == "address" ? "Address received" : "Text received";
                p = (t.TextBody ?? "").ReplaceLineEndings(" ");
                var body = t.TextBody ?? "";
                if (t.IsLink) acts.Add(Pill("Open", true, () => Launch(body), inverted: true));
                acts.Add(Pill("Copy", !t.IsLink, () => { CopyText(body); Go(Route.Home); }, inverted: true));
                break;
            }
            case Route.Done when t != null:
            {
                h = t.Incoming ? $"Saved to {System.IO.Path.GetFileName(_s.Folder.TrimEnd('\\'))}" : $"Sent to {t.Peer}";
                var res = t.Results();
                var okCount = res.Count(r => r == 1);
                if ((t.State == TState.Failed || t.State == TState.Cancelled) && t.Files.Length > 1)
                    p = $"{okCount} of {t.Files.Length} {(t.Incoming ? "received" : "sent")}";
                else
                    p = t.Title + (_s.Details && t.StayedOnline is { } stayed ? (stayed ? " · PC stayed online" : " · PC went offline") : "");
                if (t.Incoming)
                {
                    var saved = t.SavedPath;
                    acts.Add(Pill("Open", true, () => Launch(saved ?? _s.Folder), inverted: true));
                    acts.Add(Pill("Show in folder", false, () => Launch("explorer.exe", saved != null ? $"/select,\"{saved}\"" : $"\"{_s.Folder}\""), inverted: true));
                }
                else
                {
                    if ((t.State == TState.Failed || t.State == TState.Cancelled) && t.SendPaths is { Count: > 0 } sp)
                    {
                        var idxs = Enumerable.Range(0, sp.Count).Where(i => i >= res.Length || res[i] != 1).ToList();
                        var restPaths = idxs.Select(i => sp[i]).ToList();
                        if (restPaths.Count > 0 && restPaths.Count < sp.Count)
                        {
                            var restNames = idxs.Select(i => t.SendNames != null && i < t.SendNames.Count ? t.SendNames[i] : (System.IO.Path.GetFileName(sp[i]) ?? "")).ToList();
                            var restKinds = idxs.Select(i => t.SendKinds != null && i < t.SendKinds.Count ? t.SendKinds[i] : "file").ToList();
                            acts.Add(Pill("Send the rest", true, () => { Go(Route.Home); ChooseDevice(restPaths, names: restNames, kinds: restKinds); }, inverted: true));
                        }
                    }
                    acts.Add(Pill("Done", true, () => Go(Route.Home), inverted: true));
                }
                break;
            }
            case Route.Activity:
            {
                var a = _transfers.Count(t => t.Active);
                p = _transfers.Count == 0 ? "Nothing yet" : $"{a} running · {_transfers.Count - a} finished";
                break;
            }
            case Route.Settings:
                if (fresh) _settingsPage = "main";
                p = $"DriftX {Shell.Updates.Version ?? "dev"} · works with Quick Share";
                if (Shell.Updates.Available is { } upd) acts.Add(Pill($"Update to {upd}", true, () => _ = UpdateNow()));
                break;
        }
        Headline.Text = h;
        Subline.Text = p;
        var actSig = string.Join("|", acts.Select(b => b.Content as string)) + _route + (_isLarge ? "L" : "S");
        if (fresh || actSig != _actSig)
        {
            _actSig = actSig;
            var root = Content?.XamlRoot;
            var keyboard = root != null && Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(root) is Control { FocusState: FocusState.Keyboard };
            Actions.Children.Clear();
            if (_route is Route.Home or Route.Devices)
            {
                for (var i2 = 0; i2 < acts.Count; i2 += 3)
                {
                    var grid = new Grid { ColumnSpacing = 8, HorizontalAlignment = _isLarge ? HorizontalAlignment.Left : HorizontalAlignment.Stretch };
                    for (var k = 0; k < 3; k++)
                        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = _isLarge ? new GridLength(152) : new GridLength(1, GridUnitType.Star) });
                    for (var k = 0; k < 3 && i2 + k < acts.Count; k++)
                    {
                        var b = acts[i2 + k];
                        b.HorizontalAlignment = HorizontalAlignment.Stretch;
                        b.HorizontalContentAlignment = HorizontalAlignment.Center;
                        Grid.SetColumn(b, k);
                        grid.Children.Add(b);
                    }
                    Actions.Children.Add(grid);
                }
            }
            else
            {
                for (var i2 = 0; i2 < acts.Count; i2 += 3)
                {
                    var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
                    for (var j2 = i2; j2 < Math.Min(i2 + 3, acts.Count); j2++) row.Children.Add(acts[j2]);
                    Actions.Children.Add(row);
                }
            }
            Actions.Visibility = acts.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (root != null && acts.Count > 0) acts[0].Focus(keyboard ? FocusState.Keyboard : FocusState.Pointer);
        }
        if (fresh) Rise(Footer);
    }

    private string _actSig = "";

    /// Matches Android's outboxTitle(): app name(s), or fixed-order category counts.
    private string SendTitle()
    {
        if (_sendPaths.Count == 0) return "";
        var kinds = new List<string>();
        for (var i = 0; i < _sendPaths.Count; i++)
            kinds.Add(i < _sendKinds.Count ? _sendKinds[i] : "file");
        var appOrder = new List<string>();
        var appLabels = new Dictionary<string, string>();
        for (var i = 0; i < kinds.Count; i++)
        {
            var k = kinds[i];
            if (!k.StartsWith("app|")) continue;
            var parts = k.Split('|', 3);
            var key = parts.Length > 1 ? parts[1] : i.ToString();
            var label = parts.Length > 2 ? parts[2] : "";
            if (!appLabels.ContainsKey(key)) { appLabels[key] = label; appOrder.Add(key); }
        }
        var appCount = appOrder.Count;
        var mediaCount = kinds.Count(k => k == "media");
        var fileCount = kinds.Count(k => k == "file" || k.Length == 0);
        var folderNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        for (var i = 0; i < kinds.Count; i++)
        {
            if (kinds[i] != "folder") continue;
            var n = i < _sendNames.Count ? _sendNames[i] : "";
            var slash = n.IndexOf('/');
            var first = slash >= 0 ? n.Substring(0, slash) : n;
            if (!string.IsNullOrWhiteSpace(first)) folderNames.Add(first);
        }
        var folderCount = folderNames.Count;

        if (appCount > 0 && mediaCount == 0 && fileCount == 0 && folderCount == 0)
        {
            if (appCount == 1)
            {
                var only = appLabels[appOrder[0]];
                return string.IsNullOrWhiteSpace(only) ? "1 App" : only;
            }
            var firstApp = appLabels[appOrder[0]];
            var rest = appCount - 1;
            return string.IsNullOrWhiteSpace(firstApp)
                ? $"{appCount} Apps"
                : $"{firstApp} + {rest} app{(rest == 1 ? "" : "s")}";
        }
        var bits = new List<string>();
        if (appCount > 0) bits.Add($"{appCount} App{(appCount == 1 ? "" : "s")}");
        if (mediaCount > 0) bits.Add($"{mediaCount} Photo{(mediaCount == 1 ? "" : "s")}");
        if (fileCount > 0) bits.Add($"{fileCount} File{(fileCount == 1 ? "" : "s")}");
        if (folderCount > 0) bits.Add($"{folderCount} Folder{(folderCount == 1 ? "" : "s")}");
        return string.Join("•", bits);
    }

    private string XferLine(Transfer t)
    {
        if (t.State != TState.Xfer) return "Waiting";
        var line = $"{Mb(t.Done)} of {Mb(t.Size)} · {Math.Floor(t.P * 100)}%";
        if (t.Bps > 1)
        {
            var remaining = Math.Max(0, t.Size - t.Done);
            if (remaining > 0)
            {
                var sec = (long)(remaining / t.Bps);
                var eta = sec < 60 ? $"{sec}s" : sec < 3600 ? $"{sec / 60}m {sec % 60}s" : $"{sec / 3600}h {sec / 60 % 60}m";
                line += $" · ~{eta} left";
            }
            line += $" · {Rate(t.Bps)}";
        }
        // Link details: whether this PC kept its internet goes here (the title bar has no room)
        if (_s.Details && t.StayedOnline is { } on) line += on ? " · PC online" : " · PC went offline";
        return line;
    }

    private static string Clock(double s) => $"{(int)s / 60}:{(int)s % 60:00}";
    private static string Mb(long b) => b >= 1_000_000_000 ? $"{b / 1e9:0.00} GB" : b >= 10_000_000 ? $"{b / 1e6:0} MB" : $"{Math.Max(0.1, b / 1e6):0.0} MB";

    private string LinkName(Transfer t) => t.Medium switch
    {
        "bluetooth" => "Bluetooth",
        "lan" => "Wi-Fi",
        "hotspot" or "direct" or "phone_hosted" => "Direct link",
        "same_hotspot" => "Hotspot",
        _ => t.Medium,
    };

    /// Link details (Settings): which link, how fast it came up, and, measured, whether the PC
    /// stayed online while it ran (the point of a direct link).
    private string LinkDetail(Transfer t, bool live = false)
    {
        // live, in the title bar beside the rate (~27 mono characters): short names only
        if (live) return t.Medium switch
        {
            "lan" => "Wi-Fi LAN",
            "direct" or "hotspot" => "Wi-Fi Direct",
            "phone_hosted" => "Phone Direct",
            "same_hotspot" => "Phone hotspot",
            _ => LinkName(t),
        };
        var name = t.Medium switch
        {
            "bluetooth" => "Bluetooth",
            "lan" => "Wi-Fi LAN",
            "hotspot" => "Hotspot",
            "direct" => "Wi-Fi Direct",
            "phone_hosted" => "Phone Direct",
            "same_hotspot" => "Phone hotspot",
            _ => t.Medium,
        };
        var parts = new List<string> { name };
        if (!live && t.SetupMs > 0 && t.Medium != "bluetooth") parts.Add($"set up {t.SetupMs / 1000.0:0.0} s");
        return string.Join(" · ", parts);
    }

    private static string Rate(double bps) => bps >= 10e6 ? $"{bps / 1e6:0} MB/s" : $"{bps / 1e6:0.0} MB/s";

    /// Reads the Wi-Fi Direct adapter band and whether a normal Wi-Fi link is also up
    /// (netsh wlan show interfaces — same source as RunBlitz). Best-effort: some drivers don't
    /// expose band/channel for the virtual adapter, in which case no notice is shown.
    private void CheckWindowsLink(Transfer t)
    {
        if (t.State != TState.Xfer || t.Medium is not ("direct" or "hotspot" or "phone_hosted")) return;
        try
        {
            var o = Netsh("wlan show interfaces");
            var blocks = o.Replace("\r\n", "\n").Split("\n\n", StringSplitOptions.RemoveEmptyEntries);
            var virtualConnected = false;
            var virtual24 = false;
            var wifiConnected = false;
            string? wifiSsid = null;
            foreach (var raw in blocks)
            {
                string? desc = null, state = null, ssid = null, band = null, channel = null, name = null;
                foreach (var line in raw.Split('\n'))
                {
                    var idx = line.IndexOf(':');
                    if (idx < 0) continue;
                    var key = line[..idx].Trim();
                    var val = line[(idx + 1)..].Trim();
                    if (key.Equals("Name", StringComparison.OrdinalIgnoreCase)) name = val;
                    else if (key.Equals("Description", StringComparison.OrdinalIgnoreCase)) desc = val;
                    else if (key.Equals("State", StringComparison.OrdinalIgnoreCase)) state = val;
                    else if (key.Equals("SSID", StringComparison.OrdinalIgnoreCase)) ssid = val;
                    else if (key.Equals("Band", StringComparison.OrdinalIgnoreCase)) band = val;
                    else if (key.Equals("Channel", StringComparison.OrdinalIgnoreCase)) channel = val;
                }
                if (string.IsNullOrEmpty(desc) || !(state?.Contains("connected", StringComparison.OrdinalIgnoreCase) ?? false)) continue;
                var isVirtual = desc.Contains("Wi-Fi Direct", StringComparison.OrdinalIgnoreCase)
                                || desc.Contains("Virtual", StringComparison.OrdinalIgnoreCase)
                                || (name?.StartsWith("Local Area Connection", StringComparison.OrdinalIgnoreCase) ?? false)
                                || (ssid?.StartsWith("DIRECT-", StringComparison.OrdinalIgnoreCase) ?? false);
                if (isVirtual)
                {
                    virtualConnected = true;
                    var is24 = !string.IsNullOrEmpty(band) && band.Contains("2.4", StringComparison.OrdinalIgnoreCase);
                    if (!is24 && int.TryParse(channel, out var ch)) is24 = ch <= 14;
                    if (is24) virtual24 = true;
                }
                else if (!string.IsNullOrEmpty(ssid))
                {
                    wifiConnected = true;
                    wifiSsid = ssid;
                }
            }
            if (virtual24 && !t.Warned24)
            {
                t.Warned24 = true;
                ShowNotice("Wi-Fi Direct on 2.4 GHz", "5 GHz is much faster. If speed is low, try again.", 8000);
            }
            if (virtualConnected && wifiConnected && !t.WarnedCoChannel)
            {
                t.WarnedCoChannel = true;
                ShowNotice("PC is on Wi-Fi and Wi-Fi Direct",
                    $"Both share the radio, so speed may be halved. Disconnect from {wifiSsid ?? "your Wi-Fi network"} for full speed.",
                    0, ("Wi-Fi settings", () => Launch("ms-settings:network-wifi")));
            }
        }
        catch { }
    }

    /// A transfer still on Bluetooth 35 s after it started moving (and big enough to matter): say why,
    /// once. From here we can't see the phone's Wi-Fi or hotspot, so name both likely causes.
    private void CheckStuckOnBluetooth()
    {
        foreach (var t in _transfers)
        {
            if (t.WarnedSlow || t.State != TState.Xfer || t.Size < 4_000_000 || t.Medium != "bluetooth") continue;
            var now = _clock.ElapsedMilliseconds;
            if (t.MovingSinceMs == 0) { t.MovingSinceMs = now; continue; }
            // a first Wi-Fi Direct link waits on a tap on the phone (and Windows' search): give it time
            if (now - t.MovingSinceMs < 35_000) continue;
            t.WarnedSlow = true;
            ShowNotice("Still on Bluetooth",
                $"If {t.Peer} asks to connect, accept it for a direct link. Otherwise turn Wi-Fi on there (no network needed) and its hotspot off, or connect this PC to that hotspot.", 14000);
        }
        // a fast link that stays slow (under 8 MB/s for 10 s, on a big enough file): usually distance;
        // on the phone's hotspot, its Wi-Fi 6 mode can do it too (measured: ~3 MB/s vs 82 MB/s on Wi-Fi 5)
        foreach (var t in _transfers)
        {
            if (t.WarnedWeak || t.State != TState.Xfer || t.Size < 200_000_000 || t.Medium == "bluetooth") continue;
            var now = _clock.ElapsedMilliseconds;
            if (t.Bps >= 8_000_000 || t.Bps <= 0) { t.SlowSinceMs = 0; continue; }
            if (t.SlowSinceMs == 0) { t.SlowSinceMs = now; continue; }
            if (now - t.SlowSinceMs < 10_000) continue;
            t.WarnedWeak = true;
            var hotspot = t.Medium is "same_hotspot" or "hotspot";
            ShowNotice($"Slow link: you may be too far from {t.Peer}",
                "Move the devices closer." + (hotspot ? " (On the phone's hotspot, Wi-Fi 6 can slow it down too: set the hotspot to Wi-Fi 5.)" : ""), 12000);
        }
    }

    private static bool IsDirect(string medium) => medium is "hotspot" or "direct" or "phone_hosted";

    /// Once a second while a transfer runs on a direct link: does the PC still have internet?
    private void SampleOnline()
    {
        var running = _transfers.Where(t => t.State == TState.Xfer && IsDirect(t.Medium)).ToList();
        if (running.Count == 0) return;
        bool online;
        try
        {
            var p = Windows.Networking.Connectivity.NetworkInformation.GetInternetConnectionProfile();
            online = p != null && p.GetNetworkConnectivityLevel() == Windows.Networking.Connectivity.NetworkConnectivityLevel.InternetAccess;
        }
        catch { return; }
        foreach (var t in running) t.StayedOnline = (t.StayedOnline ?? true) && online;
    }

    private Button Pill(string text, bool solid, Action onClick, bool inverted = false, bool soft = false, bool small = false)
    {
        var b = new Button
        {
            Content = text,
            Style = (Style)Application.Current.Resources[solid ? "PillSolid" : "Pill"],
        };
        if (small)
        {
            b.FontSize = 12;
            b.Height = 34;
            b.Padding = new Thickness(12, 0, 12, 1);
            b.CornerRadius = new CornerRadius(17);
        }
        if (inverted)
        {
            b.Foreground = Brush(solid ? D.Fg : D.Bg);
            b.Background = Brush(solid ? D.Bg : Microsoft.UI.Colors.Transparent);
            b.BorderBrush = Brush(D.Bg);
        }
        else if (soft)
        {
            b.Background = Brush(D.Grey2);
            b.BorderBrush = Brush(D.Grey2);
            b.Foreground = Brush(D.Fg);
        }
        b.Click += (_, _) => onClick();
        return b;
    }

    private Button Link(string text, Action onClick)
    {
        var b = new Button
        {
            Content = text,
            Style = (Style)Application.Current.Resources["LinkBare"],
            FontFamily = (FontFamily)Application.Current.Resources["DriftText"],
            FontSize = 15,
            FontWeight = Microsoft.UI.Text.FontWeights.Medium,
            Foreground = Brush(D.Grey1),
            Padding = new Thickness(6, 6, 6, 6),
            Height = 46,
            VerticalContentAlignment = VerticalAlignment.Center,
            HorizontalContentAlignment = HorizontalAlignment.Center,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Background = Brush(Microsoft.UI.Colors.Transparent),
            BorderThickness = new Thickness(0),
        };
        b.Click += (_, _) => onClick();
        return b;
    }

    private static SolidColorBrush Brush(Color c) => new(c);

    private void SetInverted(bool on)
    {
        var fg = Brush(on ? D.Bg : D.Fg);
        var dim = Brush(on ? D.Grey2 : D.Grey1);
        Headline.Foreground = fg;
        Subline.Foreground = dim;
        Mark.Foreground = fg;
        Crumb.Foreground = fg;
        Meta.Foreground = dim;
        MinButton.Foreground = CloseButton.Foreground = dim;
        if (BackButton.Content is Path path) path.Stroke = fg;
        if (on && _route == Route.Done) RenderFooterInverted();
    }

    private void RenderFooterInverted()
    {
        // Pills were built for the inverted surface in RenderFooter(Done); nothing else to do.
    }

    private static void CopyText(string text)
    {
        var dp = new DataPackage();
        dp.SetText(text);
        Clipboard.SetContent(dp);
        Clipboard.Flush(); // keeps it after Drift quits
    }

    private static void Launch(string file, string? args = null)
    {
        try { Process.Start(new ProcessStartInfo(file, args ?? "") { UseShellExecute = true }); }
        catch { }
    }

    /// One continuous motion: new footer content rises 7 px into place (the settle spring).
    private void Rise(UIElement el)
    {
        if (D.ReducedMotion) return;
        var v = Visual(el);
        Settle(v, "Translation", new Vector3(0, 7, 0), Vector3.Zero, 520);
        Settle(v, "Opacity", 0, 1, 520);
    }

    /// A dock chip arriving (prototype @keyframes chip): up 6px, from 96% scale, fading in, 420 ms.
    private void ChipIn(FrameworkElement el)
    {
        if (D.ReducedMotion) return;
        var v = Visual(el);
        void Center() => v.CenterPoint = new Vector3((float)el.ActualWidth / 2, (float)el.ActualHeight / 2, 0);
        el.SizeChanged += (_, _) => Center();
        Center();
        Settle(v, "Translation", new Vector3(0, 6, 0), Vector3.Zero, 420);
        Settle(v, "Scale", new Vector3(0.96f, 0.96f, 1), Vector3.One, 420);
        Settle(v, "Opacity", 0, 1, 420);
    }

    private bool _sheetShown;
    private DispatcherQueueTimer? _sheetTimer;
    /// Activity and Settings (prototype .panel): in, it fades over 250 ms and rises 14px on the settle
    /// curve; out, it drops back and fades over 200 ms. Moving between the two doesn't re-animate.
    private void ShowSheet(bool on)
    {
        if (on == _sheetShown) return;
        _sheetShown = on;
        _sheetTimer?.Stop();
        var v = Visual(Sheet);
        Sheet.IsHitTestVisible = on;
        if (on)
        {
            Sheet.Visibility = Visibility.Visible;
            if (D.ReducedMotion) { v.Opacity = 1; v.Properties.InsertVector3("Translation", Vector3.Zero); return; }
            Ease(v, "Opacity", 0, 1, 250);
            Settle(v, "Translation", new Vector3(0, 14, 0), Vector3.Zero, 520);
        }
        else
        {
            if (D.ReducedMotion) { Sheet.Visibility = Visibility.Collapsed; return; }
            v.StopAnimation("Translation");
            v.Properties.InsertVector3("Translation", new Vector3(0, 14, 0));
            v.StopAnimation("Opacity");
            Ease(v, "Opacity", v.Opacity, 0, 200);
            _sheetTimer = Once(200, () => { if (!_sheetShown) Sheet.Visibility = Visibility.Collapsed; });
        }
    }

    // ---- DOM-transition equivalents on the compositor

    private static Microsoft.UI.Composition.Visual Visual(UIElement el)
    {
        Microsoft.UI.Xaml.Hosting.ElementCompositionPreview.SetIsTranslationEnabled(el, true);
        return Microsoft.UI.Xaml.Hosting.ElementCompositionPreview.GetElementVisual(el);
    }

    /// The settle spring sampled into 41 points over 520 ms, last point 1: the prototype's
    /// `--settle-ease` linear() curve, so DOM-style transitions follow the same spring.
    private static float[]? _settleCurve;
    private static float[] SettleCurve()
    {
        if (_settleCurve != null) return _settleCurve;
        var s = new Sp(0, "settle").Go(1);
        var k = new float[41];
        for (var i = 0; i <= 40; i++) { k[i] = (float)s.X; s.Step(0.52 / 40, false); }
        k[40] = 1;
        return _settleCurve = k;
    }

    private static void Settle(Microsoft.UI.Composition.Visual v, string prop, float from, float to, double ms)
    {
        var c = v.Compositor;
        var a = c.CreateScalarKeyFrameAnimation();
        var lin = c.CreateLinearEasingFunction();
        var k = SettleCurve();
        for (var i = 0; i <= 40; i++) a.InsertKeyFrame(i / 40f, from + (to - from) * k[i], lin);
        a.Duration = TimeSpan.FromMilliseconds(ms);
        v.StartAnimation(prop, a);
    }

    private static void Settle(Microsoft.UI.Composition.Visual v, string prop, Vector3 from, Vector3 to, double ms)
    {
        var c = v.Compositor;
        var a = c.CreateVector3KeyFrameAnimation();
        var lin = c.CreateLinearEasingFunction();
        var k = SettleCurve();
        for (var i = 0; i <= 40; i++) a.InsertKeyFrame(i / 40f, from + (to - from) * k[i], lin);
        a.Duration = TimeSpan.FromMilliseconds(ms);
        v.StartAnimation(prop, a);
    }

    /// CSS `ease` (cubic-bezier(.25,.1,.25,1)), the default for the prototype's plain transitions.
    private static void Ease(Microsoft.UI.Composition.Visual v, string prop, float from, float to, double ms)
    {
        var c = v.Compositor;
        var a = c.CreateScalarKeyFrameAnimation();
        a.InsertKeyFrame(0, from);
        a.InsertKeyFrame(1, to, c.CreateCubicBezierEasingFunction(new Vector2(0.25f, 0.1f), new Vector2(0.25f, 1f)));
        a.Duration = TimeSpan.FromMilliseconds(ms);
        v.StartAnimation(prop, a);
    }

    // =========================================================================== notice card

    private Microsoft.UI.Xaml.Media.Animation.Storyboard? _noticeSb;
    private DispatcherQueueTimer? _noticeAuto;
    private DispatcherQueueTimer? _noticeHide;

    /// A lasting problem (Google's Quick Share running, firewall, Bluetooth): one card under the bar
    /// until dismissed. The "i" draws itself: ring, then stem, then the dot drops in and breathes.
    private Action? _noticeDo;
    private void ShowNotice(string title, string? detail, int autoHideMs = 0, (string label, Action run)? action = null)
    {
        var liftY = _route == Route.Home ? -92f : 0f;
        Visual(NoticeCard).Properties.InsertVector3("Translation", new Vector3(0, liftY, 0));
        _noticeDo = action?.run;
        NoticeActionText.Text = action?.label ?? "";
        NoticeAction.Visibility = action == null ? Visibility.Collapsed : Visibility.Visible;
        _noticeAuto?.Stop();
        if (autoHideMs > 0) _noticeAuto = Once(autoHideMs, HideNotice);
        NoticeTitle.Text = title;
        NoticeDetail.Text = detail ?? "";
        NoticeDetail.Visibility = string.IsNullOrEmpty(detail) ? Visibility.Collapsed : Visibility.Visible;
        _noticeHide?.Stop();
        NoticeCard.Visibility = Visibility.Visible;
        NoticeCard.IsHitTestVisible = true;
        var card = Visual(NoticeCard);
        var dot = Visual(NoticeDot);
        dot.CenterPoint = new Vector3(1.25f, 1.25f, 0);
        if (D.ReducedMotion)
        {
            card.Opacity = 1; card.Properties.InsertVector3("Translation", Vector3.Zero); card.Scale = Vector3.One;
            NoticeRing.StrokeDashOffset = 0; NoticeStem.StrokeDashOffset = 0;
            dot.Scale = Vector3.One; dot.Properties.InsertVector3("Translation", Vector3.Zero);
            return;
        }
        card.CenterPoint = new Vector3((float)NoticeCard.ActualWidth / 2, 0, 0);
        Ease(card, "Opacity", 0, 1, 250);
        Settle(card, "Translation", new Vector3(0, -8, 0), Vector3.Zero, 520);
        Settle(card, "Scale", new Vector3(0.98f, 0.98f, 1), Vector3.One, 520);

        // ring and stem: dash offsets drawn down to zero
        _noticeSb?.Stop();
        NoticeRing.StrokeDashOffset = 42; NoticeStem.StrokeDashOffset = 3.3;
        var sb = new Microsoft.UI.Xaml.Media.Animation.Storyboard();
        void Draw(DependencyObject target, string prop, double from, double ms, double delay)
        {
            var a = new Microsoft.UI.Xaml.Media.Animation.DoubleAnimation
            {
                From = from, To = 0, Duration = TimeSpan.FromMilliseconds(ms), BeginTime = TimeSpan.FromMilliseconds(delay),
                EnableDependentAnimation = true,
                EasingFunction = new Microsoft.UI.Xaml.Media.Animation.CubicEase { EasingMode = Microsoft.UI.Xaml.Media.Animation.EasingMode.EaseOut },
            };
            Microsoft.UI.Xaml.Media.Animation.Storyboard.SetTarget(a, target);
            Microsoft.UI.Xaml.Media.Animation.Storyboard.SetTargetProperty(a, prop);
            sb.Children.Add(a);
        }
        Draw(NoticeRing, "StrokeDashOffset", 42, 620, 60);
        Draw(NoticeStem, "StrokeDashOffset", 3.3, 300, 420);
        sb.Begin();
        _noticeSb = sb;

        // the dot: drops in with a little overshoot, then breathes
        var c = dot.Compositor;
        dot.Scale = Vector3.Zero;
        var drop = c.CreateVector3KeyFrameAnimation();
        var overshoot = c.CreateCubicBezierEasingFunction(new Vector2(0.3f, 1.6f), new Vector2(0.5f, 1f));
        drop.InsertKeyFrame(0, Vector3.Zero);
        drop.InsertKeyFrame(1, Vector3.One, overshoot);
        drop.DelayTime = TimeSpan.FromMilliseconds(560);
        drop.Duration = TimeSpan.FromMilliseconds(560);
        drop.DelayBehavior = Microsoft.UI.Composition.AnimationDelayBehavior.SetInitialValueBeforeDelay;
        dot.StartAnimation("Scale", drop);
        var fall = c.CreateVector3KeyFrameAnimation();
        fall.InsertKeyFrame(0, new Vector3(0, -6, 0));
        fall.InsertKeyFrame(1, Vector3.Zero, overshoot);
        fall.DelayTime = TimeSpan.FromMilliseconds(560);
        fall.Duration = TimeSpan.FromMilliseconds(560);
        fall.DelayBehavior = Microsoft.UI.Composition.AnimationDelayBehavior.SetInitialValueBeforeDelay;
        dot.StartAnimation("Translation", fall);
        Once(1200, () =>
        {
            if (NoticeCard.Visibility != Visibility.Visible) return;
            var b = c.CreateVector3KeyFrameAnimation();
            var io = c.CreateCubicBezierEasingFunction(new Vector2(0.42f, 0), new Vector2(0.58f, 1));
            b.InsertKeyFrame(0, Vector3.One);
            b.InsertKeyFrame(0.5f, new Vector3(1.35f, 1.35f, 1), io);
            b.InsertKeyFrame(1, Vector3.One, io);
            b.Duration = TimeSpan.FromMilliseconds(2400);
            b.IterationBehavior = Microsoft.UI.Composition.AnimationIterationBehavior.Forever;
            dot.StartAnimation("Scale", b);
        });
    }

    private void HideNotice()
    {
        if (NoticeCard.Visibility != Visibility.Visible) return;
        NoticeCard.IsHitTestVisible = false;
        if (D.ReducedMotion) { NoticeCard.Visibility = Visibility.Collapsed; return; }
        var card = Visual(NoticeCard);
        Ease(card, "Opacity", card.Opacity, 0, 200);
        card.StopAnimation("Translation");
        Settle(card, "Translation", Vector3.Zero, new Vector3(0, -6, 0), 300);
        _noticeHide = Once(200, () => { NoticeCard.Visibility = Visibility.Collapsed; Visual(NoticeCard).Properties.InsertVector3("Translation", Vector3.Zero); Visual(NoticeDot).StopAnimation("Scale"); });
    }

    private void OnNoticeDismiss(object sender, RoutedEventArgs e) { _noticeAuto?.Stop(); HideNotice(); }
    private void OnNoticeAction(object sender, RoutedEventArgs e) { var a = _noticeDo; _noticeAuto?.Stop(); HideNotice(); a?.Invoke(); }

    /// F11: Google's Quick Share holds the same Bluetooth service. Quit it (your click), then
    /// re-register Drift's service so phones reach Drift.
    private void QuitGoogleQuickShare()
    {
        var any = false;
        foreach (var p in Process.GetProcessesByName("nearby_share"))
        {
            try { p.Kill(entireProcessTree: true); any = true; } catch { }
        }
        if (!any) return;
        if (_everyone) { _core.SetVisible(false); Once(800, () => { if (_everyone) _core.SetVisible(true); }); }
    }

    // =========================================================================== toast

    /// A send that failed: "Try again" opens the device picker with the same files (or text), so
    /// nobody has to find them again. The device is picked again too: it may have moved or renamed.
    private (string, Action)? Retry(Transfer t, TState state)
    {
        if (state != TState.Failed || t.Incoming) return null;
        if (t.SendPaths is { Count: > 0 } paths)
        {
            var idxs = Enumerable.Range(0, paths.Count).Where(i => File.Exists(paths[i])).ToList();
            if (idxs.Count == 0) return null;
            var still = idxs.Select(i => paths[i]).ToList();
            var stillNames = idxs.Select(i => t.SendNames != null && i < t.SendNames.Count ? t.SendNames[i] : (System.IO.Path.GetFileName(paths[i]) ?? "")).ToList();
            var stillKinds = idxs.Select(i => t.SendKinds != null && i < t.SendKinds.Count ? t.SendKinds[i] : "file").ToList();
            return ("Try again", () => { HideNotice(); ChooseDevice(still, names: stillNames, kinds: stillKinds); });
        }
        if (t.TextKind is { } k && t.TextBody is { } b) return ("Try again", () => { HideNotice(); ChooseDeviceText(k, b); });
        return null;
    }

    /// One-off failures use the notice card too, and leave on their own after a few seconds.
    /// "Title. Detail" or "Title: detail" splits into the card's two lines.
    private void Toast(string? msg, (string label, Action run)? action = null)
    {
        if (string.IsNullOrEmpty(msg)) return;
        var cut = msg.IndexOfAny(['.', ':']);
        var (title, detail) = cut > 0 && cut < msg.Length - 1
            ? (msg[..cut].Trim(), msg[(cut + 1)..].Trim().TrimEnd('.') is var d && d.Length > 0 ? char.ToUpper(d[0]) + d[1..] + "." : null)
            : (msg.TrimEnd('.'), null);
        // with Try again it stays until used or dismissed
        ShowNotice(title, detail, autoHideMs: action == null ? 5000 : 0, action: action);
    }

    // =========================================================================== dock

    private string _dockSig = "";
    private readonly Dictionary<Transfer, (Grid ring, TextBlock num)> _dockLive = new();

    private void RenderDock()
    {
        var now = _clock.ElapsedMilliseconds;
        var onScreen = _route is Route.Transfer or Route.Waiting or Route.Request or Route.Done ? _focus : null;
        var show = _route is Route.Home or Route.Devices or Route.Transfer or Route.Waiting or Route.Request;
        // Requests first (they need you), then running, then just finished.
        var list = _transfers.Where(t => t != onScreen && (t.Active || (t.State == TState.Done && now - t.EndedMs < 6000)))
            .OrderBy(t => t.State switch { TState.Request => 0, TState.Xfer => 1, TState.Waiting or TState.Connecting => 2, _ => 3 }).ToList();
        if (!show) list.Clear();
        // The dock is one line, 344 px wide: two chips at most, sized so both fit; the rest fold
        // into "+N", which opens Activity.
        var shown = list.Count <= 2 ? list : list.Take(1).ToList();
        var extra = list.Count - shown.Count;
        var textMax = shown.Count == 2 ? 92 : extra > 0 ? 196 : 250;
        var sig = string.Join("|", shown.Select(t => $"{t.GetHashCode()}:{t.State}")) + $"+{extra}";
        if (sig == _dockSig)
        {
            foreach (var (t, (ring, num)) in _dockLive)
            {
                MiniRing(ring, t.P);
                num.Text = $"{Math.Floor(t.P * 100)}%";
            }
            return;
        }
        _dockSig = sig;
        _dockLive.Clear();
        Dock.Children.Clear();
        foreach (var t in shown)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7, VerticalAlignment = VerticalAlignment.Center };
            string txt;
            TextBlock? num = null;
            if (t.State is TState.Request or TState.Waiting or TState.Connecting)
            {
                row.Children.Add(Pulse());
                txt = t.State == TState.Request ? $"{t.Peer} wants to send" : $"Waiting for {t.Peer}";
            }
            else if (t.State == TState.Xfer)
            {
                var ring = new Grid { Width = 14, Height = 14 };
                MiniRing(ring, t.P);
                row.Children.Add(ring);
                txt = t.Title;
                num = new TextBlock { FontFamily = (FontFamily)Application.Current.Resources["DriftMono"], FontSize = 10.5, Foreground = Brush(D.Grey1), VerticalAlignment = VerticalAlignment.Center, Text = $"{Math.Floor(t.P * 100)}%" };
                _dockLive[t] = (ring, num);
            }
            else
            {
                row.Children.Add(DoneIcon());
                txt = t.Incoming ? $"Saved {t.Title}" : $"Sent to {t.Peer}";
            }
            row.Children.Add(new TextBlock { Text = txt, FontFamily = (FontFamily)Application.Current.Resources["DriftText"], FontSize = 11.5, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Foreground = Brush(D.Fg), MaxWidth = textMax, TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center });
            if (num != null) row.Children.Add(num);
            var chip = Chip(row);
            var target = t;
            chip.Click += (_, _) =>
            {
                if (_route == Route.Devices) _core.Scan(false);
                Go(target.State switch { TState.Request => Route.Request, TState.Waiting or TState.Connecting => Route.Waiting, TState.Xfer => Route.Transfer, _ => Route.Activity }, target);
            };
            Dock.Children.Add(chip);
            ChipIn(chip);
        }
        if (extra > 0)
        {
            var more = Chip(new TextBlock { Text = $"+{extra} more", FontSize = 11.5, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Foreground = Brush(D.Fg), VerticalAlignment = VerticalAlignment.Center, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
            more.Click += (_, _) => Go(Route.Activity);
            Dock.Children.Add(more);
            ChipIn(more);
        }
    }

    private static Button Chip(UIElement content) => new()
    {
        Style = Bare,
        Content = content,
        Height = 28,
        Padding = new Thickness(8, 0, 11, 0),
        CornerRadius = new CornerRadius(14),
        BorderThickness = new Thickness(1),
        BorderBrush = Brush(D.Grey2),
        Background = Brush(D.Bg),
        VerticalContentAlignment = VerticalAlignment.Center,
    };

    private static Style Bare => (Style)Application.Current.Resources["Bare"];

    /// The self-eating ring at 14 px: a XAML ellipse strokes inside its bounds, so a ring from
    /// radius Ro inward to Ri is just an ellipse of diameter 2·Ro with stroke Ro − Ri.
    private static void MiniRing(Grid g, double p)
    {
        const double s = 14.0 / 16;
        var ro = (6.5 + (2.4 - 6.5) * Math.Pow(p, 1.6)) * s;
        var ri = 5.5 * (1 - p) * s;
        if (g.Children.Count == 0)
        {
            g.Children.Add(new Ellipse { Width = 13 * s, Height = 13 * s, Stroke = Brush(D.Grey2), StrokeThickness = 1 });
            g.Children.Add(new Ellipse { Fill = null, Stroke = Brush(D.Fg) });
        }
        var e = (Ellipse)g.Children[1];
        e.Width = e.Height = 2 * ro;
        e.StrokeThickness = Math.Max(1, ro - ri);
    }

    private static UIElement Pulse()
    {
        var dot = new Ellipse { Width = 7, Height = 7, Fill = Brush(D.Fg), VerticalAlignment = VerticalAlignment.Center };
        if (!D.ReducedMotion)
        {
            var v = Microsoft.UI.Xaml.Hosting.ElementCompositionPreview.GetElementVisual(dot);
            var c = v.Compositor;
            v.CenterPoint = new Vector3(3.5f, 3.5f, 0);
            var io = c.CreateCubicBezierEasingFunction(new Vector2(0.42f, 0), new Vector2(0.58f, 1));
            var o = c.CreateScalarKeyFrameAnimation();
            o.InsertKeyFrame(0f, 1f);
            o.InsertKeyFrame(0.5f, 0.5f, io);
            o.InsertKeyFrame(1f, 1f, io);
            o.Duration = TimeSpan.FromMilliseconds(1200);
            o.IterationBehavior = Microsoft.UI.Composition.AnimationIterationBehavior.Forever;
            v.StartAnimation("Opacity", o);
            var sc = c.CreateVector3KeyFrameAnimation();
            sc.InsertKeyFrame(0f, Vector3.One);
            sc.InsertKeyFrame(0.5f, new Vector3(0.55f, 0.55f, 1), io);
            sc.InsertKeyFrame(1f, Vector3.One, io);
            sc.Duration = TimeSpan.FromMilliseconds(1200);
            sc.IterationBehavior = Microsoft.UI.Composition.AnimationIterationBehavior.Forever;
            v.StartAnimation("Scale", sc);
        }
        return dot;
    }

    private static UIElement DoneIcon()
    {
        var g = new Grid { Width = 14, Height = 14, VerticalAlignment = VerticalAlignment.Center };
        g.Children.Add(new Ellipse { Fill = Brush(D.Fg) });
        g.Children.Add(new Path
        {
            Data = (Geometry)Microsoft.UI.Xaml.Markup.XamlBindingHelper.ConvertValue(typeof(Geometry), "M4.4,7.2 L6.1,8.8 L9.6,5.1"),
            Stroke = Brush(D.Bg), StrokeThickness = 1.4, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round,
        });
        return g;
    }

    // =========================================================================== sheets

    private string _sheetSig = "";
    /// Settings shows its list, or one of its cards ("trusted").
    private string _settingsPage = "main";
    private readonly Dictionary<Transfer, TextBlock> _activityStatus = new();
    private ulong _activityOpenShare;

    private void RenderSheet()
    {
        if (_route == Route.Activity)
        {
            var sig = "activity|" + _activityOpenShare + "|" + string.Join("|", _transfers.Select(t => $"{t.GetHashCode()}:{t.State}:{t.SavedPaths.Count}"));
            if (sig == _sheetSig)
            {
                foreach (var (t, tb) in _activityStatus) tb.Text = Status(t);
                return;
            }
            _sheetSig = sig;
            _activityStatus.Clear();
            SheetBody.Children.Clear();
            if (_transfers.Count == 0)
            {
                SheetBody.Children.Add(new TextBlock { Text = "Nothing yet. Things you send and receive show up here.", Foreground = Brush(D.Grey1), FontSize = 13, Margin = new Thickness(8, 20, 8, 0), TextWrapping = TextWrapping.Wrap, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
                return;
            }
            foreach (var t in _transfers)
            {
                var status = new TextBlock { Text = Status(t), FontFamily = (FontFamily)Application.Current.Resources["DriftMono"], FontSize = 10.5, Foreground = Brush(D.Grey1), VerticalAlignment = VerticalAlignment.Center, CharacterSpacing = 40 };
                _activityStatus[t] = status;
                var row = Row(t.State == TState.Done ? DoneIcon() : new Ellipse { Width = 13, Height = 13, Stroke = Brush(D.Grey1), StrokeThickness = 1 },
                    t.Title, $"{(t.Incoming ? "From" : "To")} {t.Peer} · {Mb(t.Size)}", status);
                var target = t;
                row.Click += (_, _) =>
                {
                    if (target.State == TState.Xfer) Go(Route.Transfer, target);
                    else if (target.State == TState.Request) Go(Route.Request, target);
                    else if (target.State is TState.Waiting or TState.Connecting) Go(Route.Waiting, target);
                    else if (target.Incoming && target.SavedPaths.Count > 0)
                    {
                        _activityOpenShare = _activityOpenShare == target.Share ? 0 : target.Share;
                        _sheetSig = "";
                        RenderSheet();
                    }
                };
                SheetBody.Children.Add(row);
                if (t.Incoming && _activityOpenShare == t.Share && t.SavedPaths.Count > 0)
                {
                    var detail = new StackPanel { Spacing = 4, Margin = new Thickness(14, 2, 14, 8) };
                    foreach (var sp in t.SavedPaths)
                    {
                        var filePath = sp;
                        var fname = System.IO.Path.GetFileName(sp);
                        if (string.IsNullOrEmpty(fname)) fname = sp;
                        var fb = new Button
                        {
                            Style = Bare,
                            Content = fname,
                            FontSize = 12,
                            Padding = new Thickness(10, 6, 10, 6),
                            CornerRadius = new CornerRadius(10),
                            Foreground = Brush(D.Fg),
                            FontFamily = (FontFamily)Application.Current.Resources["DriftText"],
                            HorizontalAlignment = HorizontalAlignment.Stretch,
                            HorizontalContentAlignment = HorizontalAlignment.Left,
                        };
                        fb.Click += (_, _) => Launch(filePath);
                        detail.Children.Add(fb);
                    }
                    var firstPath = t.SavedPaths[0];
                    var folderBtn = new Button
                    {
                        Style = Bare,
                        Content = "Open folder",
                        FontSize = 12,
                        Padding = new Thickness(10, 6, 10, 6),
                        CornerRadius = new CornerRadius(10),
                        Foreground = Brush(D.Grey1),
                        FontFamily = (FontFamily)Application.Current.Resources["DriftText"],
                        HorizontalAlignment = HorizontalAlignment.Left,
                    };
                    folderBtn.Click += (_, _) => Launch("explorer.exe", $"/select,\"{firstPath}\"");
                    detail.Children.Add(folderBtn);
                    SheetBody.Children.Add(detail);
                }
            }
        }
        else if (_route == Route.Settings && _settingsPage == "trusted")
        {
            // Trusted devices open as their own card, so the settings list never grows with them.
            SheetBody.Children.Clear();
            var back = new Button
            {
                Style = Bare, Content = "\u2039  Trusted devices", FontSize = 13, Padding = new Thickness(8, 6, 10, 6), CornerRadius = new CornerRadius(12),
                Foreground = Brush(D.Fg), FontFamily = (FontFamily)Application.Current.Resources["DriftText"], Margin = new Thickness(0, 0, 0, 8),
            };
            back.Click += (_, _) => { _settingsPage = "main"; RenderSheet(); };
            SheetBody.Children.Add(back);
            var list = TrustedList();
            list.Margin = new Thickness(8, 0, 8, 0);
            SheetBody.Children.Add(list);
        }
        else if (_route == Route.Settings)
        {
            SheetBody.Children.Clear();
            var name = new TextBox { Text = _s.Name, MaxLength = 24, FontFamily = (FontFamily)Application.Current.Resources["DriftText"], FontSize = 13, Background = Brush(Microsoft.UI.Colors.Transparent), BorderThickness = new Thickness(0, 0, 0, 1), BorderBrush = Brush(D.Grey2), Foreground = Brush(D.Fg), Padding = new Thickness(0, 4, 0, 4) };
            void Commit() { var v = name.Text.Trim(); if (v.Length > 0 && v != _s.Name) { _s.Name = v; SaveSettings(); _core.Configure(_s.Name, _s.Folder); RenderSheet(); RenderFooter(false); } }
            name.LostFocus += (_, _) => Commit();
            name.KeyDown += (_, e) => { if (e.Key == VirtualKey.Enter) { e.Handled = true; Commit(); } };
            SheetBody.Children.Add(Setting("Name", name, $"Phones see \"{_s.Name}\"."));

            const int MaxCustom = 4;
            static string ShortName(string path)
            {
                var n = System.IO.Path.GetFileName(path.TrimEnd('\\', '/'));
                if (string.IsNullOrEmpty(n)) n = path;
                if (n.Length > 30) n = n.Substring(0, 27) + "...";
                return n;
            }
            void SetPreset(string preset)
            {
                var up = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
                _s.Folder = preset switch
                {
                    "DriftX" => System.IO.Path.Combine(up, "DriftX"),
                    "Quick Share" => System.IO.Path.Combine(up, "Downloads", "Quick Share"),
                    _ => System.IO.Path.Combine(up, "Downloads"),
                };
                SaveSettings();
                _core.Configure(_s.Name, _s.Folder);
                RenderSheet();
            }
            var saveStack = new StackPanel { Spacing = 8 };
            var presetRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            presetRow.Children.Add(Pill("DriftX", _s.Folder.EndsWith("DriftX"), () => SetPreset("DriftX"), small: true));
            presetRow.Children.Add(Pill("Download", _s.Folder.EndsWith("Downloads"), () => SetPreset("Download"), small: true));
            presetRow.Children.Add(Pill("Quick Share", _s.Folder.EndsWith("Quick Share"), () => SetPreset("Quick Share"), small: true));
            var customBtn = Pill("Custom Locations", false, () => _ = PickFolder(), small: true);
            customBtn.IsEnabled = _s.CustomFolders.Count < MaxCustom;
            if (!customBtn.IsEnabled) customBtn.Opacity = 0.4;
            presetRow.Children.Add(customBtn);
            saveStack.Children.Add(presetRow);
            if (_s.CustomFolders.Count > 0)
            {
                var cfRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
                foreach (var cf in _s.CustomFolders.ToList())
                {
                    var path = cf;
                    var selected = _s.Folder == cf;
                    var pill = new Border
                    {
                        CornerRadius = new CornerRadius(17),
                        Height = 34,
                        BorderThickness = new Thickness(1),
                        BorderBrush = Brush(D.Grey2),
                        Background = selected ? Brush(D.Fg) : Brush(Microsoft.UI.Colors.Transparent),
                        Padding = new Thickness(12, 0, 4, 0),
                    };
                    var inner = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
                    var nameBtn = new Button
                    {
                        Style = Bare,
                        Content = new TextBlock { Text = ShortName(cf), FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Foreground = selected ? Brush(D.Bg) : Brush(D.Fg), FontFamily = (FontFamily)Application.Current.Resources["DriftText"] },
                        Padding = new Thickness(0),
                        BorderThickness = new Thickness(0),
                        Background = Brush(Microsoft.UI.Colors.Transparent),
                        VerticalAlignment = VerticalAlignment.Center,
                    };
                    nameBtn.Click += (_, _) => { _s.Folder = cf; SaveSettings(); _core.Configure(_s.Name, _s.Folder); RenderSheet(); };
                    var rm = new Button
                    {
                        Style = Bare,
                        Content = "×",
                        FontSize = 14,
                        Padding = new Thickness(4, 0, 4, 0),
                        Foreground = selected ? Brush(D.Bg) : Brush(D.Grey1),
                        FontFamily = (FontFamily)Application.Current.Resources["DriftText"],
                        VerticalAlignment = VerticalAlignment.Center,
                    };
                    rm.Click += (_, _) => { _s.CustomFolders.Remove(path); if (_s.Folder == path) { var up = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile); _s.Folder = System.IO.Path.Combine(up, "DriftX"); _core.Configure(_s.Name, _s.Folder); } SaveSettings(); RenderSheet(); };
                    inner.Children.Add(nameBtn);
                    inner.Children.Add(rm);
                    pill.Child = inner;
                    cfRow.Children.Add(pill);
                }
                saveStack.Children.Add(cfRow);
            }
            saveStack.Children.Add(new TextBlock { Text = _s.Folder, FontSize = 12, Foreground = Brush(D.Grey1), TextWrapping = TextWrapping.Wrap, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
            SheetBody.Children.Add(Setting("Look", Seg([("Ink", _s.Look == "ink"), ("Monolith", _s.Look == "mono"), ("Field", _s.Look == "field")], i => { SetLook(i switch { 1 => "mono", 2 => "field", _ => "ink" }); SaveSettings(); RenderSheet(); }), null));
            SheetBody.Children.Add(Setting("Save to", saveStack, null));

            SheetBody.Children.Add(Setting("If file exists", Seg([("Rename", _s.CollisionMode == "rename"), ("Overwrite", _s.CollisionMode == "overwrite"), ("Skip", _s.CollisionMode == "skip")], i => { _s.CollisionMode = i == 0 ? "rename" : i == 1 ? "overwrite" : "skip"; SaveSettings(); RenderSheet(); }), null));
            SheetBody.Children.Add(Setting("Link details", Toggle("Link details", _s.Details, v => { _s.Details = v; SaveSettings(); }), "Adds the link type and whether your Wi-Fi stayed on."));

            Button? wfd = null;
            wfd = Pill(_wfdResetting ? "Resetting…" : "Reset pairing", false, () => _ = ResetWifiDirect(wfd!));
            wfd.IsEnabled = !_wfdResetting;
            SheetBody.Children.Add(Setting("Wi-Fi Direct", wfd, "If a phone's direct link stops connecting. The phone asks once more next time."));

            Button? reset = null;
            reset = Pill(_btResetting ? "Restarting…" : "Restart Bluetooth", false, () => _ = ResetBluetooth(reset!));
            reset.IsEnabled = !_btResetting;
            SheetBody.Children.Add(Setting("Bluetooth", reset, "If a phone sees this PC but can't connect. Your other Bluetooth devices will reconnect."));
            var trusted = new Button
            {
                Style = Bare, FontSize = 13, Padding = new Thickness(10, 4, 8, 5), CornerRadius = new CornerRadius(12),
                Foreground = Brush(D.Grey1), FontFamily = (FontFamily)Application.Current.Resources["DriftText"],
                Content = (_trustedDevices.Length == 0 ? "None" : _trustedDevices.Length == 1 ? _trustedDevices[0].Name : $"{_trustedDevices.Length} devices") + "  \u203a",
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(trusted, "Trusted devices");
            trusted.Click += (_, _) => { _settingsPage = "trusted"; RenderSheet(); };
            SheetBody.Children.Add(Setting("Trusted devices", trusted, null));

            SheetBody.Children.Add(Setting("Open at sign-in", Toggle("Open at sign-in", _s.OpenAtSignIn, v => { _s.OpenAtSignIn = v; SaveSettings(); SetOpenAtSignIn(v); }), "Starts DriftX when you sign in to Windows."));

            SheetBody.Children.Add(Setting("Keep in tray when closed", Toggle("Keep in tray when closed", _s.KeepInTray, v =>
            {
                _s.KeepInTray = v;
                SaveSettings();
                UpdateTray();
            }), "Keeps DriftX running and ready to receive after you close the window."));

            SheetBody.Children.Add(Setting("Updates", Pill("Check for updates", false, () => _ = ManualCheckUpdates(), small: true), null));




        }
    }

    private bool _wfdResetting;

    /// Forget every Wi-Fi Direct pairing (and the device ids Drift remembered, p2p-devices.txt), so the
    /// next direct link pairs from scratch. Windows' lookup of Wi-Fi Direct devices takes ~10 s.
    private async Task ResetWifiDirect(Button b)
    {
        if (_wfdResetting) return;
        _wfdResetting = true;
        b.Content = "Resetting…"; b.IsEnabled = false;
        var n = 0;
        try
        {
            var sel = Windows.Devices.WiFiDirect.WiFiDirectDevice.GetDeviceSelector(Windows.Devices.WiFiDirect.WiFiDirectDeviceSelectorType.AssociationEndpoint)
                + " AND System.Devices.Aep.IsPaired:=System.StructuredQueryType.Boolean#True";
            foreach (var d in await Windows.Devices.Enumeration.DeviceInformation.FindAllAsync(sel))
            {
                var r = await d.Pairing.UnpairAsync();
                if (r.Status == Windows.Devices.Enumeration.DeviceUnpairingResultStatus.Unpaired) n++;
            }
            var ids = System.IO.Path.Combine(Shell.DataDir.Path, "p2p-devices.txt");
            if (System.IO.File.Exists(ids)) System.IO.File.Delete(ids);
            ShowNotice(n == 0 ? "Wi-Fi Direct was already clear" : $"Forgot {n} Wi-Fi Direct pairing{(n == 1 ? "" : "s")}", "The phone asks once to connect next time.", 5000);
        }
        catch { ShowNotice("Couldn't reset Wi-Fi Direct", "Try again in a moment.", 6000); }
        finally
        {
            _wfdResetting = false;
            if (_route == Route.Settings) RenderSheet();
        }
    }

    private string Status(Transfer t) => t.State switch
    {
        TState.Request => "WAITING FOR YOU",
        TState.Waiting or TState.Connecting => "WAITING",
        TState.Xfer => $"{Math.Floor(t.P * 100)}%",
        TState.Done => t.Incoming ? "SAVED" : "SENT",
        TState.Declined => "DECLINED",
        TState.Cancelled => "CANCELLED",
        _ => "FAILED",
    };

    private Button Row(UIElement icon, string title, string sub, UIElement right)
    {
        var g = new Grid { ColumnSpacing = 12 };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(22) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        if (icon is FrameworkElement fe) fe.VerticalAlignment = VerticalAlignment.Center;
        g.Children.Add(icon);
        var texts = new StackPanel { Spacing = 1 };
        texts.Children.Add(new TextBlock { Text = title, FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Foreground = Brush(D.Fg), TextTrimming = TextTrimming.CharacterEllipsis, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
        texts.Children.Add(new TextBlock { Text = sub, FontSize = 11.5, Foreground = Brush(D.Grey1), TextTrimming = TextTrimming.CharacterEllipsis, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
        Grid.SetColumn(texts, 1);
        g.Children.Add(texts);
        Grid.SetColumn((FrameworkElement)right, 2);
        g.Children.Add(right);
        return new Button
        {
            Style = Bare,
            Content = g, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Background = Brush(Microsoft.UI.Colors.Transparent), BorderThickness = new Thickness(0, 0, 0, 1), BorderBrush = Brush(D.Grey2),
            CornerRadius = new CornerRadius(0), Padding = new Thickness(8, 11, 8, 11),
        };
    }

    private TrustedDevice[] _trustedDevices = [];

    private FrameworkElement TrustedList()
    {
        var list = new StackPanel { Spacing = 4 };
        if (_trustedDevices.Length == 0)
        {
            list.Children.Add(new TextBlock { Text = "None yet", FontSize = 12.5, Foreground = Brush(D.Grey1), FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
            return list;
        }
        foreach (var d in _trustedDevices)
        {
            var row = new Grid { ColumnSpacing = 8 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var name = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            name.Children.Add(new TextBlock { Text = d.Name, FontSize = 13, Foreground = Brush(D.Fg), FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
            name.Children.Add(new TextBlock { Text = d.Id.ToUpperInvariant(), FontSize = 10.5, CharacterSpacing = 40, Foreground = Brush(D.Grey1), FontFamily = (FontFamily)Application.Current.Resources["DriftMono"] });
            row.Children.Add(name);
            var id = d.Id;
            var remove = new Button
            {
                Style = Bare, Content = "Remove", FontSize = 12, Padding = new Thickness(10, 4, 10, 5), CornerRadius = new CornerRadius(12),
                Foreground = Brush(D.Grey1), FontFamily = (FontFamily)Application.Current.Resources["DriftText"], VerticalAlignment = VerticalAlignment.Center,
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(remove, $"Remove {d.Name}");
            remove.Click += (_, _) => _core.Untrust(id);
            Grid.SetColumn(remove, 1);
            row.Children.Add(remove);
            list.Children.Add(row);
        }
        return list;
    }

    private FrameworkElement Setting(string label, FrameworkElement control, string? note)
    {
        var p = new StackPanel { Spacing = 8, Padding = new Thickness(8, 14, 8, 14), BorderThickness = new Thickness(0, 0, 0, 1), BorderBrush = Brush(D.Grey2) };
        p.Children.Add(new TextBlock { Text = label, FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Foreground = Brush(D.Fg), FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
        p.Children.Add(control);
        if (note != null) p.Children.Add(new TextBlock { Text = note, FontSize = 12, Foreground = Brush(D.Grey1), TextWrapping = TextWrapping.Wrap, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
        return p;
    }

    private FrameworkElement Seg((string label, bool on)[] items, Action<int> pick)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 2 };
        for (var i = 0; i < items.Length; i++)
        {
            var idx = i;
            var b = new Button
            {
                Style = Bare, Height = 26, VerticalContentAlignment = VerticalAlignment.Center,
                Content = items[i].label, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Padding = new Thickness(12, 0, 12, 1), CornerRadius = new CornerRadius(13), BorderThickness = new Thickness(0),
                Background = Brush(items[i].on ? D.Fg : Microsoft.UI.Colors.Transparent), Foreground = Brush(items[i].on ? D.Bg : D.Grey1),
                FontFamily = (FontFamily)Application.Current.Resources["DriftText"],
            };
            b.Click += (_, _) => pick(idx);
            row.Children.Add(b);
        }
        return new Border { Child = row, BorderThickness = new Thickness(1), BorderBrush = Brush(D.Grey2), CornerRadius = new CornerRadius(16), Padding = new Thickness(2), HorizontalAlignment = HorizontalAlignment.Left };
    }

    private FrameworkElement Toggle(string name, bool on, Action<bool> set)
    {
        var thumb = new Border { Width = 14, Height = 14, CornerRadius = new CornerRadius(7), HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(3, 0, 0, 0) };
        var track = new Border { Width = 34, Height = 20, CornerRadius = new CornerRadius(10), Child = thumb };
        var first = true;
        void Paint()
        {
            track.Background = Brush(on ? D.Fg : D.Grey2);
            thumb.Background = Brush(on ? D.Bg : D.Grey1);
            var v = Visual(thumb);
            var to = new Vector3(on ? 14 : 0, 0, 0);
            if (first || D.ReducedMotion) v.Properties.InsertVector3("Translation", to);
            else Settle(v, "Translation", new Vector3(on ? 0 : 14, 0, 0), to, 250);
            if (first && !D.ReducedMotion)
            {
                track.BackgroundTransition = new BrushTransition { Duration = TimeSpan.FromMilliseconds(200) };
                thumb.BackgroundTransition = new BrushTransition { Duration = TimeSpan.FromMilliseconds(200) };
            }
            first = false;
        }
        Paint();
        var b = new Button { Style = Bare, Content = track, CornerRadius = new CornerRadius(10), HorizontalAlignment = HorizontalAlignment.Left };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, name);
        void DescribeState() => Microsoft.UI.Xaml.Automation.AutomationProperties.SetItemStatus(b, on ? "On" : "Off");
        DescribeState();
        b.Click += (_, _) => { on = !on; Paint(); DescribeState(); set(on); };
        return b;
    }

    // =========================================================================== looks + settings

    private void SetLook(string look)
    {
        _s.Look = look;
        _renderer = look switch { "mono" => new MonolithRenderer(), "field" => new FieldRenderer(), _ => new InkRenderer() };
    }

    // =========================================================================== tray, notifications

    private Shell.Tray? _tray;
    private Shell.Notices? _notices;
    private DispatcherQueueTimer? _visTimer;
    private bool _quitting;
    private nint _hwnd;
    internal bool KeepInTray => _s.KeepInTray && _tray?.IsAdded == true;

    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern nint GetForegroundWindow();
    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern bool SetForegroundWindow(nint hWnd);

    private void SetupShell()
    {
        _hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        var icon = System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "Drift.ico");
        if (File.Exists(icon)) AppWindow.SetIcon(icon);
        UpdateTray();
        _notices = new Shell.Notices();
        _notices.Invoked += a => _dq.TryEnqueue(() => OnNotice(a));
        AppWindow.Closing += (_, e) => { if (!_quitting && KeepInTray) { e.Cancel = true; AppWindow.Hide(); } };
        if (_s.AlwaysVisible) _everyone = true;
        _visTimer = _dq.CreateTimer();
        _visTimer.Interval = TimeSpan.FromSeconds(1);
        _visTimer.Tick += (_, _) =>
        {
            if (_everyone && !_s.AlwaysVisible) { _visLeft -= 1; if (_visLeft <= 0) SetEveryone(false); }
            _tray?.SetTip(_everyone ? (_s.AlwaysVisible ? "DriftX · visible" : $"DriftX · visible {Clock(_visLeft)}") : "DriftX · hidden");
            SampleOnline();
            CheckStuckOnBluetooth();
        };
        _visTimer.Start();
    }

    private void UpdateTray()
    {
        if (!_s.KeepInTray)
        {
            _tray?.Dispose();
            _tray = null;
            return;
        }

        var icon = System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "Drift.ico");
        if (File.Exists(icon)) _tray ??= new Shell.Tray(_hwnd, icon, ShowFromTray, Quit);
    }

    /// In front and visible: no need for a Windows notification.
    private bool InFront => AppWindow.IsVisible && GetForegroundWindow() == _hwnd;

    private void ShowFromTray()
    {
        AppWindow.Show();
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } presenter)
            presenter.Restore();
        Activate();
        SetForegroundWindow(_hwnd);
    }

    private void OfferUpdate(string v) =>
        ShowNotice($"DriftX {v} is available", "Update now, or keep this version for now.", action: ("Update", () => _ = UpdateNow()));

    private async Task UpdateNow()
    {
        if (_transfers.Any(t => t.Active)) { ShowNotice("Finish the transfer first", "Then update from Settings.", 5000); return; }
        ShowNotice("Updating DriftX", "Downloading. Drift restarts when it's done.");
        if (!await Shell.Updates.Install()) ShowNotice("Couldn't update", "Check your connection and try again.", 6000);
    }

    private async Task ManualCheckUpdates()
    {
        ShowNotice("Checking for updates…", null, 3000);
        try
        {
            using var http = new System.Net.Http.HttpClient();
            http.DefaultRequestHeaders.UserAgent.ParseAdd("DriftX");
            var json = await http.GetStringAsync("https://api.github.com/repos/IaemTary/DriftX/releases/latest");
            using var doc = JsonDocument.Parse(json);
            var tag = doc.RootElement.GetProperty("tag_name").GetString()?.TrimStart('v') ?? "";
            var cur = Shell.Updates.Version ?? "";
            static int[] Ver(string v) => v.Split('-')[0].Split('.').Select(x => int.TryParse(x, out var n) ? n : 0).ToArray();
            var a = Ver(tag); var b = Ver(cur);
            var newer = false;
            for (var i = 0; i < Math.Max(a.Length, b.Length); i++) { var d = (i < a.Length ? a[i] : 0) - (i < b.Length ? b[i] : 0); if (d != 0) { newer = d > 0; break; } }
            if (newer) ShowNotice($"DriftX {tag} is available", "Update now, or keep this version for now.", action: ("Update", () => _ = UpdateNow()));
            else ShowNotice("You're up to date", $"DriftX {cur} is the latest release.", 5000);
        }
        catch { ShowNotice("Couldn't check for updates", "Check your connection and try again.", 5000); }
    }

    private void Quit()
    {
        _quitting = true;
        Close();
    }

    private void OnNotice(IDictionary<string, string> a)
    {
        a.TryGetValue("act", out var act);
        var t = a.TryGetValue("share", out var sid) && ulong.TryParse(sid, out var id) ? Find(id) : null;
        switch (act)
        {
            case "accept" when t is { State: TState.Request }:
                _core.Respond(t.Share, true);
                t.State = TState.Xfer;
                if (_route == Route.Request && _focus == t) Go(Route.Transfer, t); else RenderDock();
                break;
            case "decline" when t is { State: TState.Request }:
                _core.Respond(t.Share, false);
                Finish(t, TState.Declined, null);
                break;
            case "openlink" when t is { IsLink: true }:
                Launch(t.TextBody!);
                break;
            case "copy" when t?.TextBody != null:
                CopyText(t.TextBody);
                break;
            case "openfile" when t != null:
                Launch(t.SavedPath ?? _s.Folder);
                break;
            case "folder" when t != null:
                Launch("explorer.exe", t.SavedPath != null ? $"/select,\"{t.SavedPath}\"" : $"\"{_s.Folder}\"");
                break;
            default: // the notification itself: bring Drift up on that share
                ShowFromTray();
                if (t is { State: TState.Request }) Go(Route.Request, t);
                else if (t is { State: TState.Xfer }) Go(Route.Transfer, t);
                break;
        }
    }

    /// Running from the MSIX? (Package.Current throws when unpackaged.)
    public static bool IsPackaged
    {
        get { try { return Windows.ApplicationModel.Package.Current != null; } catch { return false; } }
    }

    /// Open at sign-in. Packaged: the manifest's startup task (Task Manager > Startup apps lists it).
    /// Dev builds: an HKCU Run entry (this user only, no admin).
    private async void SetOpenAtSignIn(bool on)
    {
        if (IsPackaged)
        {
            try
            {
                var task = await Windows.ApplicationModel.StartupTask.GetAsync("DriftXAtSignIn");
                if (!on) { task.Disable(); return; }
                var state = await task.RequestEnableAsync();
                if (state is Windows.ApplicationModel.StartupTaskState.DisabledByUser or Windows.ApplicationModel.StartupTaskState.DisabledByPolicy)
                {
                    _s.OpenAtSignIn = false; SaveSettings(); RenderSheet();
                    ShowNotice("Windows has DriftX off at sign-in", "Turn it on in Task Manager > Startup apps.", 7000);
                }
            }
            catch { }
            return;
        }
        try
        {
            using var run = Microsoft.Win32.Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run");
            if (on) run.SetValue("DriftX", $"\"{Environment.ProcessPath}\" --tray");
            else run.DeleteValue("DriftX", throwOnMissingValue: false);
        }
        catch { }
    }

    /// Bring the window up (from the tray, or when Drift is launched a second time).
    public void Summon() => ShowFromTray();

    private bool _btResetting;
    /// F8: Bluetooth stops taking connections (phone gets page timeouts) while our advert is still
    /// visible. Turning the radio off and on clears it. Drift's own Bluetooth service is stopped
    /// first and brought back after, so it re-registers on the fresh radio.
    private async Task ResetBluetooth(Button b)
    {
        if (_btResetting) return;
        _btResetting = true;
        b.Content = "Restarting…"; b.IsEnabled = false;
        var wasVisible = _everyone;
        try
        {
            if (await Windows.Devices.Radios.Radio.RequestAccessAsync() != Windows.Devices.Radios.RadioAccessStatus.Allowed)
            { ShowNotice("Windows didn't allow a Bluetooth restart", "Turn Bluetooth off and on in Quick Settings instead.", 6000); return; }
            // The adapter's own radio: Radio.GetRadiosAsync() comes back empty for an unpackaged app.
            var adapter = await Windows.Devices.Bluetooth.BluetoothAdapter.GetDefaultAsync();
            var radio = adapter != null ? await adapter.GetRadioAsync() : null;
            radio ??= (await Windows.Devices.Radios.Radio.GetRadiosAsync()).FirstOrDefault(r => r.Kind == Windows.Devices.Radios.RadioKind.Bluetooth);
            if (radio == null) { ShowNotice("Couldn't reach Bluetooth", "Turn it off and on in Quick Settings instead.", 6000); return; }
            if (wasVisible) _core.SetVisible(false);
            await radio.SetStateAsync(Windows.Devices.Radios.RadioState.Off);
            await Task.Delay(1500);
            await radio.SetStateAsync(Windows.Devices.Radios.RadioState.On);
            await Task.Delay(2000); // let the stack come back before we advertise again
        }
        catch { ShowNotice("Couldn't restart Bluetooth", "Turn it off and on in Quick Settings instead.", 6000); }
        finally
        {
            if (wasVisible && _everyone) _core.SetVisible(true);
            _btResetting = false;
            if (_route == Route.Settings) { _sheetSig = ""; RenderSheet(); }
        }
    }

    private void SetEveryone(bool on)
    {
        _everyone = on;
        _visLeft = 600;
        _core.SetVisible(on);
        if (_route == Route.Settings) RenderSheet();
        if (_route == Route.Home) RenderFooter(false);
    }

    private void CycleVisibility()
    {
        if (!_everyone) { _s.AlwaysVisible = false; SaveSettings(); SetEveryone(true); }
        else if (!_s.AlwaysVisible) { _s.AlwaysVisible = true; SaveSettings(); }
        else { _s.AlwaysVisible = false; SaveSettings(); SetEveryone(false); }
        RenderFooter(false);
    }

    private bool HasSpace(Transfer t)
    {
        try
        {
            var root = System.IO.Path.GetPathRoot(_s.Folder);
            if (root == null) return true;
            var drive = new DriveInfo(root);
            return drive.AvailableFreeSpace > t.Size + 50_000_000L;
        }
        catch { return true; }
    }

    private static string CategoryForName(string name)
    {
        var ext = System.IO.Path.GetExtension(name).TrimStart('.').ToLowerInvariant();
        return ext switch
        {
            "apk" or "apks" or "xapk" or "apkm" or "obb" or "aab" or "ipa" or "app" or "exe" or "msi" or "msix" or "msixbundle" or "appx" or "appxbundle" or "dmg" or "pkg" or "deb" or "rpm" => "Apps",
            "zip" or "rar" or "7z" or "tar" or "gz" or "tgz" or "bz2" or "xz" or "zst" or "lz4" or "iso" or "cab" => "Compressed",
            "mp4" or "mkv" or "webm" or "avi" or "mov" or "wmv" or "flv" or "m4v" or "3gp" or "3g2" or "ts" or "mts" or "m2ts" or "mpg" or "mpeg" or "ogv" or "rmvb" or "asf" or "vob" => "Videos",
            "jpg" or "jpeg" or "png" or "gif" or "webp" or "bmp" or "heic" or "heif" or "tif" or "tiff" or "svg" or "raw" or "dng" or "cr2" or "nef" or "arw" or "orf" or "rw2" or "avif" or "jfif" => "Photos",
            "mp3" or "m4a" or "aac" or "wav" or "flac" or "ogg" or "oga" or "opus" or "wma" or "amr" or "mid" or "midi" or "mka" or "aiff" or "ape" => "Audio",
            "pdf" or "doc" or "docx" or "xls" or "xlsx" or "ppt" or "pptx" or "txt" or "md" or "csv" or "tsv" or "epub" or "mobi" or "rtf" or "odt" or "ods" or "odp" => "Documents",
            _ => "Other",
        };
    }

    private string CategorizeSaved(string path)
    {
        try
        {
            if (!File.Exists(path)) return path;
            var root = _s.Folder.TrimEnd('\\', '/');
            var name = System.IO.Path.GetFileName(root);
            if (!string.Equals(name, "DriftX", StringComparison.OrdinalIgnoreCase) &&
                !string.Equals(name, "Quick Share", StringComparison.OrdinalIgnoreCase))
                return path;
            var cat = CategoryForName(System.IO.Path.GetFileName(path));
            var dir = System.IO.Path.Combine(root, cat);
            Directory.CreateDirectory(dir);
            var dest = System.IO.Path.Combine(dir, System.IO.Path.GetFileName(path));
            if (File.Exists(dest))
            {
                switch (_s.CollisionMode)
                {
                    case "skip": File.Delete(path); return dest;
                    case "overwrite": File.Delete(dest); break;
                    default:
                        var baseName = System.IO.Path.GetFileNameWithoutExtension(path);
                        var ext = System.IO.Path.GetExtension(path);
                        var i = 1;
                        while (File.Exists(dest)) dest = System.IO.Path.Combine(dir, $"{baseName} ({i++}){ext}");
                        break;
                }
            }
            File.Move(path, dest, overwrite: true);
            return dest;
        }
        catch { return path; }
    }

    private static string SettingsPath => System.IO.Path.Combine(Shell.DataDir.Path, "settings.json");

    private void LoadSettings()
    {
        try { if (File.Exists(SettingsPath)) _s = JsonSerializer.Deserialize<Settings>(File.ReadAllText(SettingsPath)) ?? new(); }
        catch { _s = new(); }
    }

    private void SaveSettings()
    {
        try
        {
            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(SettingsPath)!);
            File.WriteAllText(SettingsPath, JsonSerializer.Serialize(_s));
        }
        catch { }
    }

    // =========================================================================== sending

    /// add: while choosing a device, the picked files join the ones already chosen.
    private async Task PickFiles(string mode = "files", bool add = false)
    {
        IReadOnlyList<Windows.Storage.StorageFile> files;
        if (mode == "apps") files = await Shell.FileFilters.PickAppsAsync(this);
        else if (mode == "media") files = await Shell.FileFilters.PickMediaAsync(this);
        else files = await Shell.FileFilters.PickFilesAsync(this);
        if (files.Count == 0) return;
        var paths = files.Select(f => f.Path).ToList();
        var names = files.Select(f => f.Name).ToList();
        var kinds = new List<string>();
        foreach (var f in files)
        {
            if (mode == "apps")
            {
                var label = System.IO.Path.GetFileNameWithoutExtension(f.Name);
                kinds.Add($"app|{f.Path}|{label}");
            }
            else if (mode == "media") kinds.Add("media");
            else kinds.Add("file");
        }
        ChooseDevice(paths, add, names, kinds);
    }

    private async Task PickFolderToSend(bool add = false)
    {
        var picker = new Windows.Storage.Pickers.FolderPicker();
        picker.FileTypeFilter.Add("*");
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
        var folder = await picker.PickSingleFolderAsync();
        if (folder == null) return;
        var paths = new List<string>();
        var names = new List<string>();
        await CollectFolderFiles(folder, folder.Name, paths, names);
        if (paths.Count > 0)
            ChooseDevice(paths, add, names, Enumerable.Repeat("folder", paths.Count).ToList());
    }

    private static async Task CollectFolderFiles(Windows.Storage.StorageFolder folder, string prefix, List<string> paths, List<string> names)
    {
        try
        {
            var items = await folder.GetItemsAsync();
            foreach (var item in items)
            {
                if (item is Windows.Storage.StorageFile file)
                {
                    paths.Add(file.Path);
                    names.Add(prefix + "/" + file.Name);
                }
                else if (item is Windows.Storage.StorageFolder sub)
                {
                    await CollectFolderFiles(sub, prefix + "/" + sub.Name, paths, names);
                }
            }
        }
        catch { }
    }

    private async Task PickFolder()
    {
        var picker = new Windows.Storage.Pickers.FolderPicker();
        picker.FileTypeFilter.Add("*");
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
        var f = await picker.PickSingleFolderAsync();
        if (f == null) return;
        _s.Folder = f.Path;
        if (!_s.CustomFolders.Contains(f.Path) && _s.CustomFolders.Count < 4) _s.CustomFolders.Add(f.Path);
        SaveSettings();
        _core.Configure(_s.Name, _s.Folder);
        RenderSheet();
    }

    private void ChooseDevice(List<string> paths, bool add = false, List<string>? names = null, List<string>? kinds = null)
    {
        if (paths.Count == 0) return;
        var useNames = names ?? paths.Select(p => System.IO.Path.GetFileName(p) ?? "").ToList();
        var useKinds = kinds ?? Enumerable.Repeat("file", paths.Count).ToList();
        if (useKinds.Count < paths.Count)
            useKinds = useKinds.Concat(Enumerable.Repeat("file", paths.Count - useKinds.Count)).ToList();
        if (add && _route == Route.Devices && _sendText == null)
        {
            for (var i = 0; i < paths.Count; i++)
            {
                if (_sendPaths.Contains(paths[i], StringComparer.OrdinalIgnoreCase)) continue;
                _sendPaths.Add(paths[i]);
                _sendNames.Add(i < useNames.Count ? useNames[i] : (System.IO.Path.GetFileName(paths[i]) ?? ""));
                _sendKinds.Add(i < useKinds.Count ? useKinds[i] : "file");
            }
            RenderFooter(false);
            return;
        }
        _sendPaths = paths.ToList();
        _sendNames = useNames.ToList();
        _sendKinds = useKinds.ToList();
        _sendText = null;
        StartChoosing();
    }

    /// Send a link or some text: same device picker as files.
    private void ChooseDeviceText(string kind, string body)
    {
        body = body.Trim();
        if (body.Length == 0) return;
        if (body.Length > 20_000) body = body[..20_000];
        _sendPaths = new();
        _sendNames = new();
        _sendKinds = new();
        _sendText = (kind, body);
        StartChoosing();
    }

    private static bool IsWebLink(string s) =>
        Uri.TryCreate(s.Trim(), UriKind.Absolute, out var u) && (u.Scheme == Uri.UriSchemeHttp || u.Scheme == Uri.UriSchemeHttps) && !s.Trim().Contains(' ');

    /// Ctrl+V: copied files, a link, or some text, straight to the device picker.
    private async Task PasteToSend()
    {
        try
        {
            var c = Clipboard.GetContent();
            if (c.Contains(StandardDataFormats.StorageItems))
            {
                var items = await c.GetStorageItemsAsync();
                ChooseDevice(items.OfType<Windows.Storage.StorageFile>().Select(f => f.Path).Where(p => !string.IsNullOrEmpty(p)).ToList());
            }
            else if (c.Contains(StandardDataFormats.Text))
            {
                var text = await c.GetTextAsync();
                ChooseDeviceText(IsWebLink(text) ? "url" : "text", text);
            }
        }
        catch { }
    }

    private void StartChoosing()
    {
        _m.ClearNodes();
        Nodes.Children.Clear();
        Go(Route.Devices);
        _core.Scan(true);
    }

    private void AddDevice(string id, string name, string kind)
    {
        if (_m.Nodes.Any(n => n.Id == id && n.Tag != null)) return;
        var n = _m.AddNode(id, name, kind);
        var label = new StackPanel { Spacing = 2, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom };
        label.Children.Add(new TextBlock { Text = name, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.Medium, Foreground = Brush(D.Fg), HorizontalAlignment = HorizontalAlignment.Center, FontFamily = (FontFamily)Application.Current.Resources["DriftText"] });
        if (kind.Length > 0)
            label.Children.Add(new TextBlock { Text = kind.ToUpperInvariant(), FontSize = 10.5, CharacterSpacing = 40, Foreground = Brush(D.Grey1), HorizontalAlignment = HorizontalAlignment.Center, FontFamily = (FontFamily)Application.Current.Resources["DriftMono"] });
        // The button covers the drop (the click target) and keeps the label clear below it.
        var b = new Button
        {
            Style = Bare, Content = label, Width = 120, Height = 78, Padding = new Thickness(4, 0, 4, 4), VerticalContentAlignment = VerticalAlignment.Bottom,
            CornerRadius = new CornerRadius(12), Opacity = 0,
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, $"Send to {name}");
        Canvas.SetLeft(b, n.Tx - 60);
        Canvas.SetTop(b, n.Ty - 22);
        b.Click += (_, _) => SendTo(id, name);
        Nodes.Children.Add(b);
        n.Tag = b;
        RenderFooter(false);
    }

    private void SendTo(string id, string name)
    {
        _core.Scan(false);
        var files = _sendPaths.Select((p, i) => new CoreFile(
            i < _sendNames.Count ? _sendNames[i] : (System.IO.Path.GetFileName(p) ?? ""),
            File.Exists(p) ? new System.IO.FileInfo(p).Length : 0)).ToArray();
        var t = new Transfer { Incoming = false, Peer = name, Files = files, State = TState.Connecting, SendPaths = _sendPaths.ToList(), SendNames = _sendNames.ToList(), SendKinds = _sendKinds.ToList() };
        if (_sendText is { } st) { t.Texts = 1; t.TextKind = st.kind; t.TextBody = st.body; }
        _transfers.Insert(0, t);
        IReadOnlyList<(string kind, string body)>? textsToSend = _sendText is { } s2
            ? new List<(string kind, string body)> { s2 }
            : null;
        _core.Send(id, _sendPaths, textsToSend, _sendNames);
        Go(Route.Waiting, t);
    }

    private void OnDragOver(object sender, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems) && !e.DataView.Contains(StandardDataFormats.WebLink) && !e.DataView.Contains(StandardDataFormats.Text)) return;
        e.AcceptedOperation = DataPackageOperation.Copy;
        if (e.DragUIOverride != null) { e.DragUIOverride.Caption = "Send"; e.DragUIOverride.IsGlyphVisible = false; }
        DragRing.Visibility = Visibility.Visible;
    }

    private void OnDragLeave(object sender, DragEventArgs e) => DragRing.Visibility = Visibility.Collapsed;

    private async void OnDrop(object sender, DragEventArgs e)
    {
        DragRing.Visibility = Visibility.Collapsed;
        if (_route == Route.Devices && !e.DataView.Contains(StandardDataFormats.StorageItems)) _core.Scan(false);
        if (e.DataView.Contains(StandardDataFormats.WebLink)) { ChooseDeviceText("url", (await e.DataView.GetWebLinkAsync()).ToString()); return; }
        if (!e.DataView.Contains(StandardDataFormats.StorageItems))
        {
            if (e.DataView.Contains(StandardDataFormats.Text)) { var tx = await e.DataView.GetTextAsync(); ChooseDeviceText(IsWebLink(tx) ? "url" : "text", tx); }
            return;
        }
        var items = await e.DataView.GetStorageItemsAsync();
        var paths = items.OfType<Windows.Storage.StorageFile>().Select(f => f.Path).Where(p => !string.IsNullOrEmpty(p)).ToList();
        ChooseDevice(paths, add: true);
    }

    // =========================================================================== frame loop

    /// Dev: `--pin-at <ms>` holds the code reveal at that moment (for frame-by-frame comparison).
    private static readonly double PinAt = Environment.GetCommandLineArgs() is var a && Array.IndexOf(a, "--pin-at") is var i && i >= 0 && i + 1 < a.Length && double.TryParse(a[i + 1], System.Globalization.CultureInfo.InvariantCulture, out var v) ? v : -1;
    private bool _reducedCache;
    private double _reducedCheck;
    private bool _rendering;

    private void OnAppWindowChanged(AppWindow sender, AppWindowChangedEventArgs args)
    {
        if (args.DidPositionChange && !_presetChanging)
        {
            if (_isLarge) _largePos = AppWindow.Position; else _smallPos = AppWindow.Position;
        }
        SyncFrameLoop();
    }

    private void OnWindowActivated(object sender, WindowActivatedEventArgs args) => SyncFrameLoop();

    private void SyncFrameLoop() => SetFrameLoop(
        AppWindow.IsVisible && AppWindow.Presenter is not OverlappedPresenter { State: OverlappedPresenterState.Minimized });

    private void SetFrameLoop(bool enabled)
    {
        if (_rendering == enabled) return;
        _rendering = enabled;
        if (enabled)
        {
            _last = _clock.Elapsed.TotalSeconds;
            CompositionTarget.Rendering += OnFrame;
        }
        else
        {
            CompositionTarget.Rendering -= OnFrame;
        }
    }

    private void OnFrame(object? sender, object e)
    {
        var now = _clock.Elapsed.TotalSeconds;
        var dt = Math.Min(0.05, now - _last);
        _last = now;
        if (now - _reducedCheck > 1) { _reducedCheck = now; _reducedCache = D.ReducedMotion; }
        _m.Reduced = _reducedCache;
        var wNow = Root.ActualWidth > 0 ? Root.ActualWidth : (StageCanvas.ActualWidth > 0 ? StageCanvas.ActualWidth : 380);
        var hNow = Root.ActualHeight > 0 ? Root.ActualHeight : (StageCanvas.ActualHeight > 0 ? StageCanvas.ActualHeight : 520);
        _m.SetSize(wNow, hNow, StageLift);

        var f = _focus;
        if (_route == Route.Transfer && f != null)
        {
            _m.P.Go(f.P, "settle");
            _m.Rate = f.Bps / 1e6;
        }
        _m.Step(dt);
        if (PinAt >= 0 && _m.Pin != null) _m.PinStart = _m.T - PinAt / 1000; // dev: freeze the code reveal
        StageCanvas.Opacity = Sp.Clamp(_m.Dim.X); // the stage recedes behind Activity and Settings
        StageCanvas.Invalidate();

        // crisp overlays shared by every look
        var showPct = _s.Look != "field" && _m.Ring.X > 0.01;
        var p = Sp.Clamp(_m.P.X);
        Pct.Opacity = showPct ? Sp.Clamp(1 - (p - 0.3) * 3.2) * Sp.Clamp(_m.Ring.X) : 0;
        Pct.Text = $"{Math.Floor(p * 100)}%";
        Pct.Measure(new Windows.Foundation.Size(double.PositiveInfinity, double.PositiveInfinity));
        Canvas.SetLeft(Pct, _m.Cx - Pct.DesiredSize.Width / 2);
        Canvas.SetTop(Pct, _m.Cy - Pct.DesiredSize.Height / 2);
        Peer.Opacity = 0; // drawn with the stage (OnDraw), so it moves with its drop in the same frame
        foreach (var n in _m.Nodes)
            if (n.Tag is Button b)
            {
                Canvas.SetLeft(b, n.Tx - 60);
                Canvas.SetTop(b, n.Ty - 22);
                // the label arrives once the drop has pinched off and settled
                b.Opacity = Sp.Clamp((n.K.X - 0.8) / 0.2) * Sp.Clamp(n.A.X);
                b.IsHitTestVisible = n.A.To > 0;
            }

        // title-bar meta: visibility at home, the live link while a transfer is on screen
        // Blitz: the hit area rides the ring; the mark draws on, fills, swells once, then stays
        BlitzHit.Visibility = _route == Route.Transfer && f is { State: TState.Xfer } ? Visibility.Visible : Visibility.Collapsed;
        Canvas.SetLeft(BlitzHit, _m.Cx - 90);
        Canvas.SetTop(BlitzHit, _m.Cy - 90);
        var markOn = _route == Route.Transfer && f != null && _blitzUnlocked.Contains(f.Share);
        BlitzMark.Visibility = markOn ? Visibility.Visible : Visibility.Collapsed;
        if (markOn)
        {
            BlitzMark.Margin = new Thickness(8 + Mark.ActualWidth + 6, 0, 0, 1);
            var ms = (_clock.ElapsedMilliseconds - _blitzAt) * (_m.Reduced ? 100 : 1);
            var draw = Sp.Clamp(ms / 420.0);
            var fill = Sp.Clamp((ms - 420) / 140.0);
            var flash = ms < 560 ? 0 : ms < 670 ? (ms - 560) / 110.0 : Sp.Clamp(1 - (ms - 670) / 420.0);
            BlitzMark.StrokeDashArray = new DoubleCollection { 40, 40 };
            BlitzMark.StrokeDashOffset = 40 * (1 - draw);
            BlitzMark.Fill = fill > 0 ? new SolidColorBrush(Windows.UI.Color.FromArgb((byte)(255 * fill), D.Fg.R, D.Fg.G, D.Fg.B)) : null;
            BlitzScale.ScaleX = BlitzScale.ScaleY = 1 + 0.3 * flash;
        }
        Meta.Text = _route switch
        {
            Route.Transfer when f != null => $"{(_s.Details ? LinkDetail(f, live: true) : LinkName(f))} · {Rate(f.Bps)}".ToUpperInvariant(),
            Route.Done when f != null && _s.Details && f.Medium != "bluetooth" => LinkDetail(f).ToUpperInvariant(),
            Route.Home => _everyone ? (_s.AlwaysVisible ? "VISIBLE" : $"VISIBLE {Clock(_visLeft)}") : "HIDDEN",
            Route.Waiting or Route.Request when f?.Pin != null => $"CODE {f.Pin}",
            _ => "",
        };

        _tick += dt;
        if (_tick > 0.125)
        {
            _tick = 0;
            if (_route == Route.Transfer && f != null) Subline.Text = XferLine(f);
            if (_route == Route.Home) RenderFooter(false);
            if (_route == Route.Activity) { RenderSheet(); RenderFooter(false); }
            RenderDock();
        }
    }

    private void OnDraw(CanvasControl sender, CanvasDrawEventArgs args)
    {
        var now = _clock.Elapsed.TotalSeconds;
        var dt = Math.Clamp(now - _lastDraw, 0, 0.05); // particles only; springs step in OnFrame
        _lastDraw = now;
        _renderer.Draw(args.DrawingSession, sender, _m, _pal, dt);
        DrawPeerName(args.DrawingSession);
    }

    private Microsoft.Graphics.Canvas.Text.CanvasTextFormat? _peerFormat;
    /// The phone's name, right of its drop and centred on it. Drawn in the stage's own pass (sub-pixel,
    /// same frame as the drop), so it rides the Ink drop's bob instead of stepping beside it.
    private void DrawPeerName(Microsoft.Graphics.Canvas.CanvasDrawingSession ds)
    {
        var a = Sp.Clamp(_m.Peer.X) * (_m.Mode == StageMode.Done ? 0 : 1);
        if (a < 0.01 || string.IsNullOrEmpty(_m.PeerName)) return;
        _peerFormat ??= new Microsoft.Graphics.Canvas.Text.CanvasTextFormat
        {
            FontFamily = Stage.Fonts.Win2DGeist, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.Medium,
            VerticalAlignment = Microsoft.Graphics.Canvas.Text.CanvasVerticalAlignment.Center,
            WordWrapping = Microsoft.Graphics.Canvas.Text.CanvasWordWrapping.NoWrap,
        };
        var bob = _s.Look == "ink" && !_m.Reduced ? 2.2 * Math.Sin(_m.T * 1.3 + 0.4) : 0;
        var y = _m.PeerY.X + bob;
        var col = Windows.UI.Color.FromArgb((byte)(255 * a), D.Grey1.R, D.Grey1.G, D.Grey1.B);
        try { ds.DrawText(_m.PeerName, new Windows.Foundation.Rect(_m.Cx + 22, y - 10, 200, 20), col, _peerFormat); }
        catch (ArgumentException) { Stage.Fonts.Win2DFallback(); _peerFormat = null; }
    }

    // =========================================================================== chrome

    private void OnBack(object sender, RoutedEventArgs e) => Back();
    private void OnActivity(object sender, RoutedEventArgs e) => Go(Route.Activity);
    private void OnSettings(object sender, RoutedEventArgs e) => Go(Route.Settings);
    private void OnMinimize(object sender, RoutedEventArgs e) { if (AppWindow.Presenter is OverlappedPresenter p) p.Minimize(); }

    private void StartPresetAnimation()
    {
        if (_hwnd == 0) _hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        _scale = GetDpiForWindow(_hwnd) / 96.0;
        double tw = _isLarge ? _largeW : 460;
        double th = _isLarge ? _largeH : 600;
        int tpw = (int)Math.Round(tw * _scale), tph = (int)Math.Round(th * _scale);
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        var want = _isLarge ? _largePos : _smallPos;
        int tx, ty;
        if (want is PointInt32 wp) { tx = wp.X; ty = wp.Y; }
        else if (_largePos == null && _smallPos == null) { tx = area.X + (area.Width - tpw) / 2; ty = area.Y + (area.Height - tph) / 2; }
        else { var pos0 = AppWindow.Position; var sz0 = AppWindow.Size; tx = (int)Math.Round(pos0.X + sz0.Width / 2.0 - tpw / 2.0); ty = (int)Math.Round(pos0.Y + sz0.Height / 2.0 - tph / 2.0); }
        tx = Math.Max(area.X, Math.Min(tx, area.X + area.Width - tpw));
        ty = Math.Max(area.Y, Math.Min(ty, area.Y + area.Height - tph));

        var fromPos = AppWindow.Position;
        double fwD = Root.ActualWidth * _scale;
        double fhD = Root.ActualHeight * _scale;
        if (fwD < 100 || fhD < 100) { fwD = AppWindow.Size.Width; fhD = AppWindow.Size.Height; }

        _animFromX = fromPos.X; _animFromY = fromPos.Y;
        _animFromW = (int)Math.Round(fwD); _animFromH = (int)Math.Round(fhD);
        _animToX = tx; _animToY = ty; _animToW = tpw; _animToH = tph;
        _animT = 0;
        _presetChanging = true;

        _animTimer?.Stop();
        var t = _dq.CreateTimer();
        t.Interval = TimeSpan.FromMilliseconds(15);
        t.IsRepeating = true;
        t.Tick += (_, _) =>
        {
            _animT += 15.0 / 220.0;
            double e;
            if (_animT >= 1) { e = 1; } else { var inv = 1 - _animT; e = 1 - inv * inv * inv; }
            int cw = (int)Math.Round(_animFromW + (_animToW - _animFromW) * e);
            int ch = (int)Math.Round(_animFromH + (_animToH - _animFromH) * e);
            int x = (int)Math.Round(_animFromX + (_animToX - _animFromX) * e);
            int y = (int)Math.Round(_animFromY + (_animToY - _animFromY) * e);
            AppWindow.ResizeClient(new SizeInt32(cw, ch));
            AppWindow.Move(new PointInt32(x, y));
            if (_animT >= 1)
            {
                t.Stop();
                _animTimer = null;
                _presetChanging = false;
                if (_isLarge) _largePos = new PointInt32(_animToX, _animToY); else _smallPos = new PointInt32(_animToX, _animToY);
            }
        };
        _animTimer = t;
        t.Start();
    }

    private void OnMaximize(object sender, RoutedEventArgs e)
    {
        if (_animTimer != null) { _animTimer.Stop(); _animTimer = null; _presetChanging = false; }
        var curPos = AppWindow.Position;
        if (_isLarge) _largePos = curPos; else _smallPos = curPos;
        _isLarge = !_isLarge;
        var areaNow = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        double nextW = (_isLarge ? _largeW : 460) * _scale;
        int nextPw = (int)Math.Round(nextW);
        int clampedX = Math.Max(areaNow.X, Math.Min(curPos.X, areaNow.X + areaNow.Width - nextPw));
        var anchored = new PointInt32(clampedX, curPos.Y);
        if (_isLarge) _largePos = anchored; else _smallPos = anchored;
        if (MaxButton != null) MaxButton.Content = _isLarge ? "\u2750" : "\u25A1";
        StartPresetAnimation();
        RenderFooter(false);
        if (_route == Route.Settings) { _sheetSig = ""; RenderSheet(); }
    }

    private void OnClose(object sender, RoutedEventArgs e)
    {
        if (KeepInTray) AppWindow.Hide();
        else Quit();
    }

    // =========================================================================== demo (--demo): a scripted tour for screenshots

    private async Task Demo()
    {
        if (_core is not MockCore mock) return;
        async Task Wait(double s) => await Task.Delay(TimeSpan.FromSeconds(s));
        await Wait(2.5); mock.SimulateIncoming(1);                         // request
        await Wait(3.0); _core.Respond(_focus!.Share, true); _focus.State = TState.Xfer; Go(Route.Transfer, _focus); // ring
        await Wait(2.4); Back();                                            // hide -> dock
        await Wait(1.0); ChooseDevice([System.IO.Path.Combine(AppContext.BaseDirectory, "DriftX.dll"), System.IO.Path.Combine(AppContext.BaseDirectory, "DriftX.exe")]);
        await Wait(4.0); var first = _m.Nodes.FirstOrDefault(); if (first != null) SendTo(first.Id, first.Name);
        await Wait(1.5); mock.SimulateIncoming(1);                         // a second request while sending
        await Wait(0.4); mock.SimulateIncoming(2);                         // and a third: the dock has to fold
        await Wait(4.0); Go(Route.Activity);
        await Wait(2.0); Go(Route.Settings);
        await Wait(2.0); Go(Route.Home);
    }
}
