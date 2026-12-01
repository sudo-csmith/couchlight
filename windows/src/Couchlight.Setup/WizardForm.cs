using System.Diagnostics;
using System.IO.Compression;
using System.Net;
using Couchlight.Setup.Core;

namespace Couchlight.Setup;

/// <summary>The setup wizard. Each page is built in code; the work itself is done by Couchlight.Setup.Core.</summary>
sealed class WizardForm : Form
{
    static readonly string DataDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "CouchlightSetup");
    static readonly string PayloadDir = Path.Combine(AppContext.BaseDirectory, "payload");
    const int AdbPort = 5555;

    readonly HttpClient http = new() { Timeout = TimeSpan.FromMinutes(30) };
    readonly Label title = new() { Dock = DockStyle.Top, Height = 56, Font = new Font("Segoe UI Semibold", 16f), Padding = new Padding(20, 14, 0, 0) };
    readonly Panel body = new() { Dock = DockStyle.Fill, Padding = new Padding(24, 8, 24, 8), AutoScroll = true };
    readonly Button back = new() { Text = "Back", AutoSize = true, MinimumSize = new Size(96, 34) };
    readonly Button next = new() { Text = "Next", AutoSize = true, MinimumSize = new Size(110, 34) };

    string? adbPath;
    bool ownAdb;
    string? host;
    AdbProcess? adb;
    Backup? existing;
    DeviceState? current;
    HashSet<string> chosen = Catalog.PresetIds(Preset.Light).ToHashSet();     // the lightest preset: nothing more is suggested
    Func<Task>? onNext;
    Action? onBack;

    public WizardForm()
    {
        Text = "Couchlight Setup";
        ClientSize = new Size(820, 600);
        MinimumSize = new Size(700, 520);
        StartPosition = FormStartPosition.CenterScreen;
        var bar = new FlowLayoutPanel { Dock = DockStyle.Bottom, Height = 56, FlowDirection = FlowDirection.RightToLeft, Padding = new Padding(12, 10, 12, 10) };
        bar.Controls.Add(next);
        bar.Controls.Add(back);
        Controls.Add(body);
        Controls.Add(bar);
        Controls.Add(title);
        next.Click += async (_, _) => { if (onNext != null) await Busy(onNext); };
        back.Click += (_, _) => onBack?.Invoke();
        FormClosed += async (_, _) => { if (ownAdb && adbPath != null) await AdbProcess.KillServerAsync(adbPath); };
        ShowWelcome();
    }

    // --- Pages ---------------------------------------------------------------------------

    void ShowWelcome()
    {
        Page("Couchlight Setup", null);
        Say("Sets up an NVIDIA SHIELD TV with the Couchlight home screen, Kodi with the Couchlight player, " +
             "Aurora Store and fewer background services. You choose what changes, and everything can be undone.");
        Say("Unofficial: not made by, affiliated with or endorsed by NVIDIA or Google. Use at your own risk. " +
             "Some changes can stop features working, and a system update can undo some of them. No warranty.", dim: true);
        var agree = Check("I understand");
        next.Enabled = false;
        agree.CheckedChanged += (_, _) => next.Enabled = agree.Checked;
        onNext = () => { ShowTools(); return Task.CompletedTask; };
    }

    void ShowTools()
    {
        var ours = Path.Combine(DataDir, "platform-tools-" + Pins.PlatformTools.Version, "platform-tools", "adb.exe");
        Page("Google's adb tools", ShowWelcome);
        Say("Couchlight Setup talks to the TV with adb, Google's tool for Android devices. It isn't included; " +
             $"it is downloaded from Google ({Pins.PlatformTools.Size / 1_000_000} MB) and checked before use.");
        var download = Radio("Download it from Google", true);
        var terms = Link("Google's terms for these tools", Pins.PlatformTools.LicenseUrl);
        var accept = Check("I accept Google's terms for the adb tools");
        var mine = Radio("Use an adb.exe I already have (it must be signed by Google)", false);
        if (File.Exists(ours)) Say("Already downloaded and checked earlier; it will be used again.", dim: true);
        void Update() => next.Enabled = mine.Checked || accept.Checked || File.Exists(ours);
        download.CheckedChanged += (_, _) => Update();
        accept.CheckedChanged += (_, _) => Update();
        Update();
        onNext = async () =>
        {
            if (mine.Checked)
            {
                using var pick = new OpenFileDialog { Filter = "adb.exe|adb.exe", Title = "Choose adb.exe" };
                if (pick.ShowDialog(this) != DialogResult.OK) return;
                if (!Authenticode.IsSignedBy(pick.FileName, "Google LLC"))
                {
                    Message("That adb.exe isn't signed by Google, so it won't be used.");
                    return;
                }
                adbPath = pick.FileName;
                ownAdb = false;
            }
            else
            {
                if (!File.Exists(ours))
                {
                    var zip = await new Downloader(http, Path.Combine(DataDir, "downloads")).GetAsync(Pins.PlatformTools, null, CancellationToken.None);
                    ZipFile.ExtractToDirectory(zip, Path.GetDirectoryName(Path.GetDirectoryName(ours))!, overwriteFiles: true);
                }
                adbPath = ours;
                ownAdb = true;
            }
            ShowTvSteps();
        };
    }

    void ShowTvSteps()
    {
        Page("On the TV", ShowTools);
        Say("Switch on network debugging on the SHIELD, once:");
        Say("1.  Settings → Device Preferences → About.\n" +
             "2.  Go down to Build and press OK on it 7 times, until it says you are a developer.\n" +
             "3.  Back to Device Preferences → Developer options → switch on Network debugging.\n" +
             "4.  Keep the TV on. In a moment it asks \"Allow network debugging?\" for this computer: press OK.\n" +
             "     Leave \"Always allow\" unticked: the setup needs it only while it runs.");
        Say("Network debugging lets a computer you allow on the TV change anything on it. Only press OK on requests you started. " +
             "When the setup is done, switch Network debugging off again, unless you choose hands-free app updates, which need it. " +
             "To re-apply or undo later, switch it on again and allow this computer once more.", dim: true);
        onNext = () => { ShowConnect(); return Task.CompletedTask; };
    }

    void ShowConnect()
    {
        Page("Find the SHIELD", ShowTvSteps);
        var status = Say("Looking for the SHIELD on your home network...");
        var list = new ListBox { Width = 420, Height = 120 };
        Flow.Add(list);
        var row = Row();
        row.Controls.Add(new Label { Text = "Or its address:", AutoSize = true, Padding = new Padding(0, 6, 0, 0) });
        var address = new TextBox { Width = 160 };
        row.Controls.Add(address);
        var again = new Button { Text = "Look again", AutoSize = true };
        row.Controls.Add(again);
        Say("To find it, the app tries the adb port (5555) once on each address of your home network. " +
            "The TV's address is also shown on the TV under Developer options → Network debugging.", dim: true);

        async Task Look()
        {
            again.Enabled = false;
            status.Text = "Looking for the SHIELD on your home network...";
            var hosts = Discovery.HomeNetworks().SelectMany(n => Discovery.Neighbours(n.Address, n.Mask)).ToList();
            var open = await Discovery.PortOpenAsync(hosts, AdbPort, TimeSpan.FromMilliseconds(600), CancellationToken.None);
            list.Items.Clear();
            foreach (var ip in open) list.Items.Add(ip.ToString());
            if (list.Items.Count > 0) list.SelectedIndex = 0;
            status.Text = open.Count switch
            {
                0 => "Not found. Is network debugging on? You can also type the TV's address.",
                1 => "Found it. Press Next to connect.",
                _ => "These devices have network debugging on. Choose the SHIELD:",
            };
            again.Enabled = true;
        }
        again.Click += async (_, _) => await Look();
        _ = Look();

        onNext = async () =>
        {
            var target = address.Text.Trim().Length > 0 ? address.Text.Trim() : list.SelectedItem as string;
            if (target == null || !IPAddress.TryParse(target, out _))
            {
                Message("Choose a device or type the TV's address (four numbers, e.g. 192.168.1.20).");
                return;
            }
            status.Text = $"Connecting to {target}...";
            var answer = await AdbProcess.ConnectAsync(adbPath!, target, AdbPort, CancellationToken.None);
            if (!answer.Contains("connected", StringComparison.Ordinal))
            {
                status.Text = $"Couldn't connect to {target}: {answer}. Is network debugging on?";
                return;
            }
            var serial = $"{target}:{AdbPort}";
            status.Text = "Look at the TV: press OK to allow this computer (\"Always allow\" isn't needed)...";
            var end = DateTime.UtcNow.AddMinutes(2);
            while (await AdbProcess.StateAsync(adbPath!, serial, CancellationToken.None) != "device")
            {
                if (DateTime.UtcNow > end)
                {
                    status.Text = "The TV didn't allow this computer. Press Next to try again.";
                    return;
                }
                await Task.Delay(1500);
            }
            host = target;
            adb = new AdbProcess(adbPath!, serial);
            current = await StateReader.ReadAsync(adb, Catalog.TrackedPackages, Catalog.AllSettings, CancellationToken.None);
            if (current.Model?.Contains("SHIELD", StringComparison.OrdinalIgnoreCase) != true
                && MessageBox.Show(this, $"This is a \"{current.Model}\", not a SHIELD TV. Continue anyway?", Text,
                    MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes)
                return;
            existing = await BackupStore.LoadAsync(adb, CancellationToken.None);
            if (existing != null) ShowExisting(); else ShowPlan();
        };
    }

    void ShowExisting()
    {
        Page("This TV was set up before", ShowConnect);
        Say($"Couchlight Setup first changed this TV on {existing!.CreatedUtc.ToLocalTime():d}. What now?");
        var reapply = Radio("Check it and re-apply the setup (after a system update, for example)", true);
        var change = Radio("Change what is set up", false);
        var undo = Radio("Undo everything: put the TV back as it was", false);
        onNext = async () =>
        {
            if (change.Checked)
            {
                chosen = existing.Plan.ToHashSet();
                ShowPlan();
            }
            else if (undo.Checked) ShowUndo();
            else
            {
                var drift = await Engine().CheckAsync(CancellationToken.None);
                if (drift.Count == 0)
                {
                    Message("Everything is still as it was set up. Nothing to do.");
                    return;
                }
                if (MessageBox.Show(this, "These changed since the setup:\n\n" + string.Join("\n", drift) + "\n\nApply the setup again?",
                        Text, MessageBoxButtons.YesNo) == DialogResult.Yes)
                    await Run("Re-applying the setup", (log, ct) => Engine(log).ReapplyAsync(ct));
            }
        };
    }

    void ShowPlan()
    {
        Page("Choose what to set up", existing != null ? ShowExisting : ShowConnect);
        var presets = Row();
        var tree = new TreeView { CheckBoxes = true, Width = 740, Height = 300, ShowLines = false, FullRowSelect = true };
        var about = new Label { AutoSize = false, Width = 740, Height = 70 };
        foreach (var (preset, label) in new[] { (Preset.Light, "Light"), (Preset.Max, "Max"), (Preset.Everything, "Everything") })
        {
            var button = new RadioButton { Text = label, AutoSize = true, Checked = chosen.SetEquals(Catalog.PresetIds(preset)) };
            button.CheckedChanged += (_, _) =>
            {
                if (!button.Checked) return;
                chosen = Catalog.PresetIds(preset).ToHashSet();
                Fill();
            };
            presets.Controls.Add(button);
        }
        Flow.Add(tree);
        Flow.Add(about);
        var filling = false;
        void Fill()
        {
            filling = true;
            tree.Nodes.Clear();
            foreach (var group in Catalog.Items.GroupBy(i => i.Group))
            {
                var g = tree.Nodes.Add(group.Key);
                foreach (var item in group)
                {
                    var done = current != null && item.Kind == ItemKind.Changes
                               && item.Packages.All(p => current.StatusOf(p) != PackageStatus.Enabled)
                               && item.Settings.All(s => current.SettingOf(s) == s.Value);
                    var node = g.Nodes.Add(item.Title + (done ? "  (already so)" : ""));
                    node.Tag = item;
                    node.Checked = chosen.Contains(item.Id);
                }
                g.Checked = g.Nodes.Cast<TreeNode>().All(n => n.Checked);
                g.Expand();
            }
            filling = false;
            // Start at the top, with the first item explained.
            if (tree.Nodes.Count > 0 && tree.Nodes[0].Nodes.Count > 0)
            {
                tree.SelectedNode = tree.Nodes[0].Nodes[0];
                tree.Nodes[0].EnsureVisible();
            }
        }
        tree.AfterCheck += (_, e) =>
        {
            if (filling || e.Node == null) return;
            filling = true;
            if (e.Node.Tag is PlanItem item)
            {
                if (e.Node.Checked) chosen.Add(item.Id); else chosen.Remove(item.Id);
            }
            else
                foreach (TreeNode child in e.Node.Nodes)
                {
                    child.Checked = e.Node.Checked;
                    if (child.Tag is PlanItem c) { if (child.Checked) chosen.Add(c.Id); else chosen.Remove(c.Id); }
                }
            filling = false;
        };
        tree.AfterSelect += (_, e) =>
        {
            if (e.Node?.Tag is PlanItem item) about.Text = $"{item.Does}\nMay break: {item.MayBreak}";
        };
        Fill();
        onNext = () => { ShowReview(); return Task.CompletedTask; };
    }

    void ShowReview()
    {
        var plan = Catalog.WithNeeds(chosen);
        Page("Ready to set up", ShowPlan);
        Say("The TV's current state is saved on the TV first, so Undo can put it back. Then:");
        Say(string.Join("\n", Catalog.Items.Where(i => plan.Contains(i.Id)).Select(i => "•  " + i.Title)));
        var downloads = new List<string>();
        if (plan.Contains("kodi") && current?.IsInstalled(Catalog.KodiPackage) != true) downloads.Add($"Kodi {Pins.Kodi.Version} from kodi.tv ({Pins.Kodi.Size / 1_000_000} MB)");
        if (plan.Contains("aurora") && current?.IsInstalled(Catalog.AuroraPackage) != true) downloads.Add($"Aurora Store {Pins.Aurora.Version} from auroraoss.com");
        if (plan.Contains("handsfree") && current?.IsInstalled(Catalog.ShizukuPackage) != true) downloads.Add($"Shizuku {Pins.Shizuku.Version} from GitHub");
        if (downloads.Count > 0) Say("Downloaded and checked first: " + string.Join("; ", downloads) + ".", dim: true);
        if (plan.Contains("kodi")) Say("Kodi will be closed and restarted a few times.", dim: true);
        next.Text = "Set up";
        onNext = () => Run("Setting up", (log, ct) => Engine(log).ApplyAsync(plan, ct));
    }

    void ShowUndo()
    {
        Page("Undo everything", ShowExisting);
        Say("Puts the TV back as it was before Couchlight Setup first changed it: switched-off apps are switched on again, " +
             "settings go back to their old values, Google's home screen returns and Kodi gets its own settings back.");
        var remove = Check("Also remove the apps Couchlight Setup installed (Couchlight, and Kodi, Aurora or Shizuku if it installed them)");
        remove.Checked = true;
        next.Text = "Undo";
        onNext = () => Run("Undoing", (log, ct) => Engine(log).UndoAsync(remove.Checked, ct));
    }

    async Task Run(string heading, Func<IProgress<string>, CancellationToken, Task<RunReport>> work)
    {
        Page(heading + "...", null);
        var log = new TextBox { Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical, Width = 760, Height = 400 };
        Flow.Add(log);
        next.Enabled = false;
        var progress = new Progress<string>(line => log.AppendText(line + Environment.NewLine));
        RunReport report;
        try
        {
            report = await work(progress, CancellationToken.None);
        }
        catch (Exception e) when (e is SetupException or AdbException or HttpRequestException or InvalidDataException)
        {
            report = new RunReport();
            report.Problems.Add(e.Message);
        }
        ShowDone(report);
    }

    void ShowDone(RunReport report)
    {
        Page(report.Problems.Count == 0 ? "Done" : "Done, with problems", null);
        Say($"{report.Done.Count} done, {report.Skipped.Count} already so or not on this TV.");
        if (report.ForThePerson.Count > 0) Say("On the TV:\n" + string.Join("\n", report.ForThePerson.Select(s => "•  " + s)));
        if (report.Problems.Count > 0) Say("Problems:\n" + string.Join("\n", report.Problems.Select(s => "•  " + s)));
        Say("Run Couchlight Setup again any time to re-apply, change or undo the setup.", dim: true);
        next.Text = "Close";
        next.Enabled = true;
        onNext = () => { Close(); return Task.CompletedTask; };
    }

    Engine Engine(IProgress<string>? log = null)
    {
        adb!.Log = log;
        return Engine(adb, log);
    }

    Engine Engine(AdbProcess tv, IProgress<string>? log) => new(new SetupContext
    {
        Adb = tv,
        Log = log ?? new Progress<string>(line => Debug.WriteLine(line)),
        Fetch = (pin, ct) => new Downloader(http, Path.Combine(DataDir, "downloads")).GetAsync(pin, null, ct),
        PayloadDir = PayloadDir,
        KodiRpc = login => new KodiRpc(http, host!, login),
    });

    // --- Small helpers -------------------------------------------------------------------

    void Page(string heading, Action? backTo)
    {
        title.Text = heading;
        body.Controls.Clear();
        onBack = backTo;
        back.Visible = backTo != null;
        next.Text = "Next";
        next.Enabled = true;
        body.Controls.Add(new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true });
    }

    Control.ControlCollection Flow => ((FlowLayoutPanel)body.Controls[0]).Controls;

    Label Say(string text, bool dim = false)
    {
        var label = new Label
        {
            Text = text,
            AutoSize = true,
            MaximumSize = new Size(760, 0),
            Margin = new Padding(0, 6, 0, 6),
            ForeColor = dim ? SystemColors.GrayText : SystemColors.ControlText,
        };
        Flow.Add(label);
        return label;
    }

    CheckBox Check(string text)
    {
        var box = new CheckBox { Text = text, AutoSize = true, MaximumSize = new Size(760, 0), Margin = new Padding(0, 8, 0, 4) };
        Flow.Add(box);
        return box;
    }

    RadioButton Radio(string text, bool on)
    {
        var button = new RadioButton { Text = text, AutoSize = true, Checked = on, Margin = new Padding(0, 6, 0, 2) };
        Flow.Add(button);
        return button;
    }

    LinkLabel Link(string text, string url)
    {
        var link = new LinkLabel { Text = text, AutoSize = true, Margin = new Padding(20, 0, 0, 4) };
        link.LinkClicked += (_, _) => Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
        Flow.Add(link);
        return link;
    }

    FlowLayoutPanel Row()
    {
        var row = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.LeftToRight, Margin = new Padding(0, 6, 0, 6) };
        Flow.Add(row);
        return row;
    }

    void Message(string text) => MessageBox.Show(this, text, Text, MessageBoxButtons.OK, MessageBoxIcon.Information);

    async Task Busy(Func<Task> work)
    {
        next.Enabled = back.Enabled = false;
        UseWaitCursor = true;
        try
        {
            await work();
        }
        catch (Exception e)
        {
            Message(e.Message);
        }
        finally
        {
            UseWaitCursor = false;
            back.Enabled = true;
            if (next.Text != "Close") next.Enabled = true;
        }
    }
}
