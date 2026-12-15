
package sequenceflow.TargetLauncher;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.Advapi32;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Shell32;
import com.sun.jna.platform.win32.ShellAPI.SHELLEXECUTEINFO;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.json.JsonMapper;
import sequenceflow.dto.RunStepRequest.LaunchType;

public class TargetLauncher {
    private static final int SEE_MASK_NOCLOSEPROCESS = 0x00000040;
    private static final int SEE_MASK_NOASYNC = 0x00000100;

    public ProcessHandle openUrl(String url) throws IOException {
        return shellOpen(url, null);
    }

    public ProcessHandle openFile(File file) throws IOException {
        if (!file.exists()) {
            throw new IOException("파일이 존재하지 않습니다: " + file);
        }

        return shellOpen(file.getAbsolutePath(), file.getAbsoluteFile().getParent());
    }

    private ProcessHandle shellOpen(String target, String directory) throws IOException {
        SHELLEXECUTEINFO info = new SHELLEXECUTEINFO();
        info.fMask = SEE_MASK_NOASYNC | SEE_MASK_NOCLOSEPROCESS;
        info.lpVerb = "open";
        info.lpFile = target;
        info.lpDirectory = directory;
        info.nShow = 1;
        if (!Shell32.INSTANCE.ShellExecuteEx(info)) {
            int error = Native.getLastError();
            if (error == 1223) {
                throw new IOException("Windows 실행 또는 관리자 권한 요청이 취소됐습니다.");
            }
            throw new IOException("Windows 실행 실패: " + target + " (Windows 오류: " + error + ")");
        }
        if (info.hProcess == null) {
            return null;
        }
        Kernel32 kernel = Kernel32.INSTANCE;
        try {
            return ProcessHandle.of(Integer.toUnsignedLong(kernel.GetProcessId(info.hProcess))).orElse(null);
        } finally {
            kernel.CloseHandle(info.hProcess);
        }
    }

    // EXE 프로그램 실행
    public Process openProgram(File executable) throws IOException {
        File program = executable.getAbsoluteFile();

        if (!program.isFile()) {
            throw new IOException("실행 파일이 존재하지 않습니다: " + program);
        }

        return new ProcessBuilder(program.getPath())
            .directory(program.getParentFile())
            .inheritIO()
            .start();
    }
    
    
    public record GameLauncherHint(String executable, boolean directGame) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LAUNCHER_HINT_SCRIPT = """
        $ErrorActionPreference = 'Stop'
        $target = $env:SEQUENCEFLOW_REGISTERED_TARGET
        $url = $null
        $executable = $null
        $arguments = ''
        if ($env:SEQUENCEFLOW_LAUNCH_TYPE -eq 'URL') {
            $url = $target
        } else {
            $shortcut = (New-Object -ComObject WScript.Shell).CreateShortcut($target)
            if ([IO.Path]::GetExtension($target) -eq '.url') {
                $url = $shortcut.TargetPath
            } else {
                $path = [Environment]::ExpandEnvironmentVariables($shortcut.TargetPath)
                $arguments = $shortcut.Arguments
                if ($path -match '^[a-z][a-z0-9+.-]*://') { $url = $path }
                elseif ($path -match '[.]exe$') { $executable = $path }
                if ($arguments -match 'steam://(?:run|rungameid)/[0-9]+') { $url = $matches[0] }
            }
        }

        $directGame = $url -match '^steam://(?:run|rungameid)/[0-9]+(?:[/?#]|$)' -or
            ([IO.Path]::GetFileName($executable) -eq 'steam.exe' -and
             $arguments -match '(?:^|\\s)-applaunch\\s+[0-9]+(?:\\s|$)')
        if (!$directGame -and $url -match '^([a-z][a-z0-9+.-]*)://') {
            $scheme = $matches[1]
            if ($scheme -notin @('http', 'https', 'file', 'javascript', 'data', 'vbscript')) {
                $key = Get-Item -LiteralPath ('Registry::HKEY_CLASSES_ROOT\\' + $scheme + '\\shell\\open\\command') -ErrorAction SilentlyContinue
                if ($key) {
                    $command = [Environment]::ExpandEnvironmentVariables([string]$key.GetValue(''))
                    if ($command -match '^\\s*"([^"]+[.]exe)"' -or
                        $command -match '^\\s*([^"]+?[.]exe)(?=\\s|$)') {
                        $executable = $matches[1]
                    }
                }
            }
        }

        $result = @{ executable = $executable; directGame = [bool]$directGame }
        [IO.File]::WriteAllText(
            $env:SEQUENCEFLOW_HINT_RESULT, (ConvertTo-Json -Compress -InputObject $result),
            [Text.UTF8Encoding]::new($false)
        )
        """;
    private static final String BUTTON_SCRIPT = """
        $ErrorActionPreference = 'Stop'
        Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
        Add-Type -TypeDefinition @'
        using System;
        using System.Runtime.InteropServices;
        using System.Text;

        public static class SequenceFlowNativeButton {
            [DllImport("user32.dll", CharSet = CharSet.Unicode)]
            private static extern int GetClassName(IntPtr hwnd, StringBuilder name, int length);
            [DllImport("user32.dll")]
            private static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint processId);
            [DllImport("user32.dll")]
            private static extern bool IsChild(IntPtr parent, IntPtr child);
            [DllImport("user32.dll")]
            private static extern bool IsWindowEnabled(IntPtr hwnd);
            [DllImport("user32.dll")]
            private static extern IntPtr SendMessageTimeout(IntPtr hwnd, uint message, IntPtr wParam, IntPtr lParam,
                uint flags, uint timeout, out UIntPtr result);

            public static bool IsButton(int window, int control, uint owner) {
                if (window == 0 || control == 0) return false;
                IntPtr child = new IntPtr(unchecked((uint)control));
                uint pid;
                if (GetWindowThreadProcessId(child, out pid) == 0 || pid != owner
                    || !IsChild(new IntPtr(unchecked((uint)window)), child) || !IsWindowEnabled(child)) return false;
                var name = new StringBuilder(128);
                if (GetClassName(child, name, name.Capacity) == 0) return false;
                string value = name.ToString();
                return value.Equals("Button", StringComparison.OrdinalIgnoreCase)
                    || value.StartsWith("WindowsForms10.BUTTON.", StringComparison.OrdinalIgnoreCase);
            }

            public static bool Click(int window, int control, uint owner) {
                if (!IsButton(window, control, owner)) return false;
                UIntPtr result;
                return SendMessageTimeout(new IntPtr(unchecked((uint)control)), 0x00F5, IntPtr.Zero, IntPtr.Zero,
                    2, 2000, out result) != IntPtr.Zero;
            }
        }
        '@

        $launcherId = [int]$env:SEQUENCEFLOW_LAUNCHER_PID
        $byPid = [System.Windows.Automation.PropertyCondition]::new(
            [System.Windows.Automation.AutomationElement]::ProcessIdProperty,
            $launcherId
        )
        $byButton = [System.Windows.Automation.PropertyCondition]::new(
            [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
            [System.Windows.Automation.ControlType]::Button
        )
        $byLink = [System.Windows.Automation.PropertyCondition]::new(
            [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
            [System.Windows.Automation.ControlType]::Hyperlink
        )
        $byPane = [System.Windows.Automation.PropertyCondition]::new(
            [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
            [System.Windows.Automation.ControlType]::Pane
        )
        $byAction = [System.Windows.Automation.OrCondition]::new(
            [System.Windows.Automation.Condition[]]@($byButton, $byLink, $byPane)
        )
        $desktop = [System.Windows.Automation.AutomationElement]::RootElement

        function Get-LauncherButtons {
            foreach ($window in $desktop.FindAll('Children', $byPid)) {
                try {
                    if ($window.Current.IsOffscreen) { continue }
                    $rootHandle = $window.Current.NativeWindowHandle
                    foreach ($element in $window.FindAll('Descendants', $byAction)) {
                        try {
                            $data = $element.Current
                            if ($data.IsOffscreen -or -not $data.IsEnabled -or $data.ProcessId -ne $launcherId) { continue }
                            $invoke = $data.ControlType -ne [System.Windows.Automation.ControlType]::Pane -and
                                $element.GetCurrentPropertyValue(
                                    [System.Windows.Automation.AutomationElement]::IsInvokePatternAvailableProperty
                                ) -eq $true
                            if (!$invoke -and ![SequenceFlowNativeButton]::IsButton(
                                $rootHandle, $data.NativeWindowHandle, $launcherId)) { continue }
                            [pscustomobject]@{
                                Element = $element
                                Id = $data.AutomationId
                                Label = $data.Name
                                Invoke = $invoke
                                Window = $rootHandle
                                Control = $data.NativeWindowHandle
                            }
                        } catch [System.Windows.Automation.ElementNotAvailableException] { }
                    }
                } catch [System.Windows.Automation.ElementNotAvailableException] { }
            }
        }

        $deadline = [Diagnostics.Stopwatch]::StartNew()
        if ($env:SEQUENCEFLOW_AUTOMATION_ACTIVE) {
            while (![IO.File]::Exists($env:SEQUENCEFLOW_AUTOMATION_ACTIVE)) {
                if ($deadline.Elapsed.TotalSeconds -gt 4) { exit 5 }
                Start-Sleep -Milliseconds 100
            }
        }
        while ($deadline.Elapsed.TotalSeconds -lt 25) {
            if ($env:SEQUENCEFLOW_AUTOMATION_ACTIVE -and ![IO.File]::Exists($env:SEQUENCEFLOW_AUTOMATION_ACTIVE)) { exit 5 }
            if (!(Get-Process -Id $launcherId -ErrorAction SilentlyContinue)) { exit 6 }
            $buttons = @(Get-LauncherButtons)

            $matches = @($buttons | Where-Object {
                if ($env:SEQUENCEFLOW_AUTO_START) {
                    $label = (([string]$_.Label).Normalize([Text.NormalizationForm]::FormKC).Trim() -replace '\\s+', ' ').TrimEnd([char[]]'….')
                    $label -in @('Play', 'Play Now', 'Start', 'Start Game', 'Launch Game',
                        '플레이', '지금 플레이', '시작', '게임 시작', '게임시작', '실행', '게임 실행',
                        '开始游戏', '啟動遊戲', '開始遊戲', 'ゲーム開始', 'ゲームを起動')
                } elseif ($env:SEQUENCEFLOW_BUTTON_ID) {
                    $_.Id -eq $env:SEQUENCEFLOW_BUTTON_ID
                } else {
                    $_.Label -eq $env:SEQUENCEFLOW_BUTTON_NAME
                }
            })
            if ($matches.Count -gt 1) { exit 3 }
            if ($matches.Count -eq 1) {
                if ($env:SEQUENCEFLOW_AUTOMATION_ACTIVE -and ![IO.File]::Exists($env:SEQUENCEFLOW_AUTOMATION_ACTIVE)) { exit 5 }
                try {
                    $button = $matches[0]
                    if ($button.Invoke) {
                        $pattern = $button.Element.GetCurrentPattern(
                            [System.Windows.Automation.InvokePattern]::Pattern
                        )
                        $pattern.Invoke()
                        exit 0
                    }
                    if ([SequenceFlowNativeButton]::Click($button.Window, $button.Control, $launcherId)) { exit 0 }
                } catch [System.Windows.Automation.ElementNotAvailableException] { }
            }
            Start-Sleep -Milliseconds 200
        }
        exit 4
        """;

    public GameLauncherHint inspectGameLauncher(LaunchType type, String target)
            throws IOException, InterruptedException {
        if (type == LaunchType.PROGRAM) {
            return new GameLauncherHint(new File(target).getAbsolutePath(), false);
        }
        if (type == LaunchType.FILE && !target.toLowerCase(java.util.Locale.ROOT).matches(".*[.](lnk|url)$")) {
            return new GameLauncherHint(null, false);
        }
        Path result = Files.createTempFile("sequenceflow-launcher-hint-", ".json");
        try {
            ProcessBuilder builder = powershell(LAUNCHER_HINT_SCRIPT);
            builder.environment().put("SEQUENCEFLOW_REGISTERED_TARGET", target);
            builder.environment().put("SEQUENCEFLOW_LAUNCH_TYPE", type.name());
            builder.environment().put("SEQUENCEFLOW_HINT_RESULT", result.toString());
            runButtonProcess(builder, 5, "등록된 런처 정보를 확인하는 데 시간이 초과됐습니다.");
            return JSON.readValue(Files.readAllBytes(result), GameLauncherHint.class);
        } finally {
            Files.deleteIfExists(result);
        }
    }

    public boolean requiresElevatedAutomation(ProcessHandle launcher) {
        return isElevated(launcher.pid()) && !isElevated(ProcessHandle.current().pid());
    }

    private static boolean isElevated(long pid) {
        Kernel32 kernel = Kernel32.INSTANCE;
        var process = kernel.OpenProcess(WinNT.PROCESS_QUERY_LIMITED_INFORMATION, false, (int) pid);
        if (process == null) {
            return false;
        }
        var token = new WinNT.HANDLEByReference();
        try {
            if (!Advapi32.INSTANCE.OpenProcessToken(process, WinNT.TOKEN_QUERY, token)) {
                return false;
            }
            var elevation = new WinNT.TOKEN_ELEVATION();
            try {
                return Advapi32.INSTANCE.GetTokenInformation(token.getValue(), WinNT.TOKEN_INFORMATION_CLASS.TokenElevation,
                    elevation, elevation.size(), new IntByReference()) && elevation.TokenIsElevated != 0;
            } finally {
                kernel.CloseHandle(token.getValue());
            }
        } finally {
            kernel.CloseHandle(process);
        }
    }

    public void invokeGameStart(ProcessHandle launcher, boolean elevated) throws IOException, InterruptedException {
        String missing = "런처에서 사용할 수 있는 게임 시작 버튼을 찾지 못했습니다. 로그인과 업데이트 상태를 확인하세요.";
        if (elevated) {
            invokeElevatedGameStart(launcher.pid(), missing);
        } else {
            ProcessBuilder builder = buttonProcess(launcher);
            builder.environment().put("SEQUENCEFLOW_AUTO_START", "1");
            runButtonProcess(builder, 30, missing);
        }
    }

    private static void invokeElevatedGameStart(long launcherPid, String missing)
            throws IOException, InterruptedException {
        Path cancellation = Files.createTempDirectory("sequenceflow-launch-");
        Path active = cancellation.resolve("active");
        Kernel32 kernel = Kernel32.INSTANCE;
        SHELLEXECUTEINFO info = new SHELLEXECUTEINFO();
        try {
            String activePath = Base64.getEncoder().encodeToString(active.toString().getBytes(StandardCharsets.UTF_8));
            String script = "$env:SEQUENCEFLOW_LAUNCHER_PID='" + launcherPid + "'\n"
                + "$env:SEQUENCEFLOW_AUTO_START='1'\n"
                + "$env:SEQUENCEFLOW_AUTOMATION_ACTIVE=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('"
                + activePath + "'))\n" + BUTTON_SCRIPT;
            var helper = powershell(script);
            info.fMask = SEE_MASK_NOASYNC | SEE_MASK_NOCLOSEPROCESS;
            info.lpVerb = "runas";
            info.lpFile = helper.command().getFirst();
            info.lpParameters = String.join(" ", helper.command().subList(1, helper.command().size()));
            if (!Shell32.INSTANCE.ShellExecuteEx(info)) {
                int error = Native.getLastError();
                throw new IOException(error == 1223 ? "게임 시작 버튼을 누르기 위한 관리자 권한 요청이 취소됐습니다."
                    : "게임 시작 자동화에 필요한 관리자 권한을 열지 못했습니다. Windows 오류: " + error);
            }
            if (info.hProcess == null) {
                throw new IOException("관리자 권한으로 실행한 게임 시작 작업을 확인하지 못했습니다.");
            }
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            Files.createFile(active);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (System.nanoTime() < deadline) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                int status = kernel.WaitForSingleObject(info.hProcess, 100);
                if (status == WinBase.WAIT_OBJECT_0) {
                    var result = new IntByReference();
                    if (!kernel.GetExitCodeProcess(info.hProcess, result)) {
                        throw new IOException("관리자 권한으로 실행한 게임 시작 작업의 결과를 읽지 못했습니다.");
                    }
                    checkButtonExit(result.getValue(), missing);
                    return;
                }
                if (status != WinError.WAIT_TIMEOUT) {
                    throw new IOException("관리자 권한으로 실행한 게임 시작 작업을 기다리는 중 오류가 발생했습니다.");
                }
            }
            throw new IOException(missing);
        } finally {
            if (info.hProcess != null) {
                kernel.CloseHandle(info.hProcess);
            }
            Files.deleteIfExists(active);
            Files.deleteIfExists(cancellation);
        }
    }

    public void invokeStartButton(ProcessHandle launcher, String buttonId)
            throws IOException, InterruptedException {
        invokeStartButton(launcher, buttonId, null);
    }

    public void invokeStartButton(ProcessHandle launcher, String buttonId, String buttonName)
            throws IOException, InterruptedException {
        ProcessBuilder builder = buttonProcess(launcher);
        if (buttonId != null && !buttonId.isBlank()) {
            builder.environment().put("SEQUENCEFLOW_BUTTON_ID", buttonId);
        } else {
            builder.environment().put("SEQUENCEFLOW_BUTTON_NAME", buttonName);
        }
        runButtonProcess(builder, 20, "20초 안에 런처 시작 버튼을 실행하지 못했습니다.");
    }

    private static ProcessBuilder buttonProcess(ProcessHandle launcher) throws IOException {
        if (!launcher.isAlive()) {
            throw new IOException("버튼을 찾기 전에 런처가 종료됐습니다.");
        }
        ProcessBuilder builder = powershell(BUTTON_SCRIPT);
        builder.environment().remove("SEQUENCEFLOW_AUTO_START");
        builder.environment().remove("SEQUENCEFLOW_BUTTON_ID");
        builder.environment().remove("SEQUENCEFLOW_BUTTON_NAME");
        builder.environment().remove("SEQUENCEFLOW_AUTOMATION_ACTIVE");
        builder.environment().put("SEQUENCEFLOW_LAUNCHER_PID", Long.toString(launcher.pid()));
        return builder;
    }

    private static ProcessBuilder powershell(String script) {
        String encoded = Base64.getEncoder()
            .encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        File powershell = new File(
            System.getenv("SystemRoot"), "System32\\WindowsPowerShell\\v1.0\\powershell.exe"
        );
        return new ProcessBuilder(
            powershell.getPath(), "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded
        ).inheritIO();
    }

    private static void runButtonProcess(ProcessBuilder builder, int timeoutSeconds, String timeout)
            throws IOException, InterruptedException {
        Process helper = builder.start();
        try {
            if (!helper.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                throw new IOException(timeout);
            }
            checkButtonExit(helper.exitValue(), timeout);
        } finally {
            if (helper.isAlive()) {
                helper.destroyForcibly();
            }
        }
    }

    private static void checkButtonExit(int code, String missing) throws IOException {
        switch (code) {
            case 0 -> { }
            case 3 -> throw new IOException("런처에 게임 시작 후보가 여러 개입니다. 실행할 게임의 전용 바로가기를 등록하세요.");
            case 4 -> throw new IOException(missing);
            case 5 -> throw new IOException("게임 시작 작업이 취소됐습니다.");
            case 6 -> throw new IOException("게임 시작 버튼을 확인하기 전에 런처가 종료됐습니다.");
            default -> throw new IOException("Windows에서 등록한 런처를 확인하거나 시작하는 중 오류가 발생했습니다.");
        }
    }
}
