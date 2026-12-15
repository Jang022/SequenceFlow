using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

internal static class SequenceFlowLauncher
{
    private const string WidgetUrl = "http://127.0.0.1:8080/widget";
    private const string WidgetTitle = "SequenceFlow 위젯";
    private const string LauncherMutex = @"Local\SequenceFlow.DesktopLauncher";

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr FindWindow(string className, string windowName);
    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr window, out int pid);
    [DllImport("user32.dll")]
    private static extern bool IsIconic(IntPtr window);
    [DllImport("user32.dll")]
    private static extern bool ShowWindowAsync(IntPtr window, int command);
    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr window);

    [STAThread]
    private static int Main()
    {
        using (var mutex = new Mutex(false, LauncherMutex))
        {
            bool ownsMutex;
            try { ownsMutex = mutex.WaitOne(0); }
            catch (AbandonedMutexException) { ownsMutex = true; }
            if (!ownsMutex)
            {
                FocusWidget(FindWindow(null, WidgetTitle));
                return 0;
            }

            Process ownedServer = null;
            try
            {
                string root = AppDomain.CurrentDomain.BaseDirectory;
                string widget = Path.Combine(root, "frontend", "desktop", "Start-Widget.ps1");
                if (!File.Exists(widget))
                    throw new FileNotFoundException("SequenceFlow.exe를 프로젝트 폴더 안에서 실행하세요.");

                if (!WidgetServerReady())
                {
                    if (IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(endpoint => endpoint.Port == 8080))
                        throw new InvalidOperationException("다른 프로그램이 8080 포트를 사용 중입니다.");
                    string jar = Path.Combine(root, "app", "build", "libs", "app.jar");
                    if (!File.Exists(jar))
                        throw new FileNotFoundException("app.jar가 없습니다. 프로젝트에서 gradlew.bat :app:bootJar를 실행해 빌드하세요.");
                    ownedServer = StartServer(root, jar);
                    WaitForServer(ownedServer);
                }

                using (Process process = FindExistingWidget() ?? StartWidget(root, widget))
                {
                    process.WaitForExit();
                    if (process.ExitCode != 0)
                        throw new InvalidOperationException("Windows 위젯을 열 수 없습니다. WebView2가 설치되어 있는지 확인하세요.");
                }
                return 0;
            }
            catch (Exception error)
            {
                MessageBox.Show(error.Message, "SequenceFlow", MessageBoxButtons.OK, MessageBoxIcon.Error);
                return 1;
            }
            finally
            {
                if (ownedServer != null)
                {
                    try
                    {
                        if (!ownedServer.HasExited)
                        {
                            ownedServer.Kill();
                            ownedServer.WaitForExit(3000);
                        }
                    }
                    catch (InvalidOperationException) { }
                    finally { ownedServer.Dispose(); }
                }
                mutex.ReleaseMutex();
            }
        }
    }

    private static bool WidgetServerReady()
    {
        try
        {
            var request = (HttpWebRequest)WebRequest.Create(WidgetUrl);
            request.Proxy = null;
            request.Timeout = 800;
            request.ReadWriteTimeout = 800;
            using (var response = (HttpWebResponse)request.GetResponse())
                return response.Headers["X-SequenceFlow-UI"] == "1";
        }
        catch (WebException) { return false; }
    }

    private static void WaitForServer(Process process)
    {
        var elapsed = Stopwatch.StartNew();
        while (elapsed.Elapsed < TimeSpan.FromSeconds(25) && !process.HasExited)
        {
            if (WidgetServerReady()) return;
            Thread.Sleep(200);
        }
        throw new InvalidOperationException("Spring Boot 서버가 시작되지 않았습니다. app\\build\\logs\\launcher-server.log를 확인하세요.");
    }

    private static Process StartServer(string root, string jar)
    {
        string logs = Path.Combine(root, "app", "build", "logs");
        Directory.CreateDirectory(logs);
        var config = HiddenProcess(FindJava(), "-jar \"" + jar + "\"", root);
        config.RedirectStandardError = true;
        config.RedirectStandardOutput = true;
        string log = Path.Combine(logs, "launcher-server.log");
        File.WriteAllText(log, string.Empty);
        var logfile = new object();
        var process = new Process { StartInfo = config };
        DataReceivedEventHandler writeLine = (sender, args) =>
        {
            if (args.Data == null) return;
            lock (logfile)
            {
                try { File.AppendAllText(log, args.Data + Environment.NewLine); }
                catch (IOException) { }
            }
        };
        process.OutputDataReceived += writeLine;
        process.ErrorDataReceived += writeLine;
        process.Start();
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
        return process;
    }

    private static Process FindExistingWidget()
    {
        IntPtr window = FindWindow(null, WidgetTitle);
        if (window == IntPtr.Zero) return null;
        int id;
        GetWindowThreadProcessId(window, out id);
        if (id == 0) return null;
        try
        {
            Process process = Process.GetProcessById(id);
            string name = process.ProcessName;
            if (name.Equals("powershell", StringComparison.OrdinalIgnoreCase) || name.Equals("pwsh", StringComparison.OrdinalIgnoreCase))
            {
                FocusWidget(window);
                return process;
            }
            process.Dispose();
        }
        catch (ArgumentException) { }
        return null;
    }

    private static void FocusWidget(IntPtr window)
    {
        if (window == IntPtr.Zero) return;
        if (IsIconic(window)) ShowWindowAsync(window, 9);
        SetForegroundWindow(window);
    }

    private static Process StartWidget(string root, string widget)
    {
        string powershell = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
        return Process.Start(HiddenProcess(powershell, "-NoProfile -STA -File \"" + widget + "\"", root));
    }

    private static ProcessStartInfo HiddenProcess(string filename, string arguments, string folder)
    {
        return new ProcessStartInfo(filename, arguments)
        {
            WorkingDirectory = folder,
            UseShellExecute = false,
            CreateNoWindow = true
        };
    }

    private static string FindJava()
    {
        var candidates = new List<string>();
        string javaHome = Environment.GetEnvironmentVariable("JAVA_HOME");
        if (!string.IsNullOrEmpty(javaHome))
            candidates.Add(Path.Combine(javaHome.Trim('"'), "bin", "java.exe"));
        string installed = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Java");
        if (Directory.Exists(installed))
            foreach (string directory in Directory.GetDirectories(installed, "jdk*"))
                candidates.Add(Path.Combine(directory, "bin", "java.exe"));
        string javaPath = Environment.GetEnvironmentVariable("PATH") ?? "";
        foreach (string directory in javaPath.Split(Path.PathSeparator))
            if (!string.IsNullOrWhiteSpace(directory))
                candidates.Add(Path.Combine(directory.Trim().Trim('"'), "java.exe"));

        foreach (string candidate in candidates.Distinct(StringComparer.OrdinalIgnoreCase))
        {
            if (!File.Exists(candidate)) continue;
            var info = HiddenProcess(candidate, "-XshowSettings:properties -version", AppDomain.CurrentDomain.BaseDirectory);
            info.RedirectStandardError = true;
            using (Process process = Process.Start(info))
            {
                var output = process.StandardError.ReadToEndAsync();
                if (!process.WaitForExit(3000))
                {
                    process.Kill();
                    continue;
                }
                if (!output.Wait(1500)) continue;
                string settings = output.Result;
                var version = Regex.Match(settings, "version \"(\\d+)");
                int major;
                if (!version.Success || !int.TryParse(version.Groups[1].Value, out major) || major < 21)
                    continue;
                // The Oracle PATH stub can leave a separate JVM running after the stub exits.
                var home = Regex.Match(settings, @"(?m)^\s*java\.home\s*=\s*(.+)$");
                if (home.Success)
                {
                    string runtime = Path.Combine(home.Groups[1].Value.Trim(), "bin", "java.exe");
                    if (File.Exists(runtime)) return runtime;
                }
            }
        }
        return InstallJava();
    }

    private static string InstallJava()
    {
        string root = AppDomain.CurrentDomain.BaseDirectory;
        string cache = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SequenceFlow", "java21");
        string runtime = Path.Combine(cache, "bin", "java.exe");
        if (File.Exists(runtime)) return runtime;
        string script = Path.Combine(root, "frontend", "desktop", "Install-Java.ps1");
        string powershell = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
        using (Process installer = Process.Start(HiddenProcess(powershell, "-NoProfile -NonInteractive -File \"" + script + "\" -Destination \"" + cache + "\"", root)))
        {
            if (!installer.WaitForExit(240000))
            {
                installer.Kill();
                throw new InvalidOperationException("Java 다운로드 시간이 초과됐습니다. 인터넷 연결을 확인하고 다시 실행하세요.");
            }
            if (installer.ExitCode != 0 || !File.Exists(runtime))
                throw new InvalidOperationException("Java를 준비하지 못했습니다. 인터넷 연결과 Windows의 파일 차단 여부를 확인하세요.");
        }
        return runtime;
    }
}
