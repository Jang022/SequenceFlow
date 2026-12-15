param(
    [Parameter()][ValidateRange(1024, 65535)][int]$Port = 8080,
    [Parameter()][string]$ProfileDirectory = (Join-Path $env:LOCALAPPDATA 'SequenceFlow'),
    [Parameter()][string]$ProbeFile
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$version = '1.0.4370.26'
$cache = Join-Path $root '.desktop-sdk'
$sdk = Join-Path $cache $version
$core = Join-Path $sdk 'Microsoft.Web.WebView2.Core.dll'
$wpf = Join-Path $sdk 'Microsoft.Web.WebView2.Wpf.dll'
$loader = Join-Path $sdk 'WebView2Loader.dll'

if (![IO.File]::Exists($core) -or ![IO.File]::Exists($wpf) -or ![IO.File]::Exists($loader)) {
    $null = New-Item -ItemType Directory -Path $sdk -Force
    $packageName = "microsoft.web.webview2.$version.nupkg"
    $package = Join-Path $cache $packageName
    if (![IO.File]::Exists($package)) {
        $url = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$version/$packageName"
        $download = Join-Path $cache 'webview2.download'
        Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $download
        Move-Item -LiteralPath $download -Destination $package -Force
    }

    $architecture = switch ($env:PROCESSOR_ARCHITECTURE) {
        'ARM64' { 'arm64' }
        'x86' { 'x86' }
        default { 'x64' }
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($package)
    try {
        $entries = @{
            'lib/net462/Microsoft.Web.WebView2.Core.dll' = $core
            'lib/net462/Microsoft.Web.WebView2.Wpf.dll' = $wpf
            "runtimes/win-$architecture/native/WebView2Loader.dll" = $loader
        }
        foreach ($entry in $entries.GetEnumerator()) {
            [IO.Compression.ZipFileExtensions]::ExtractToFile(
                $zip.GetEntry($entry.Key), $entry.Value, $true
            )
        }
    } finally {
        $zip.Dispose()
    }
}

Add-Type -AssemblyName PresentationFramework, PresentationCore, WindowsBase
$env:PATH = "$sdk;$env:PATH"
Add-Type -Path $core
Add-Type -Path $wpf

$profile = [IO.Path]::GetFullPath($ProfileDirectory)
$null = New-Item -ItemType Directory -Path $profile -Force
$layoutFile = Join-Path $profile 'window.json'
$saved = $null
if (Test-Path -LiteralPath $layoutFile) {
    try { $saved = Get-Content -LiteralPath $layoutFile -Raw | ConvertFrom-Json } catch { }
}

$widgetUri = [Uri]"http://127.0.0.1:$Port/widget"
$legacyUri = [Uri]'http://127.0.0.1:5174/widget'
$migrationMarker = Join-Path $profile 'storage-8080-migrated'
$script:migrating = $Port -eq 8080 -and !(Test-Path -LiteralPath $migrationMarker)
$script:migrationTask = $null
$script:migrationRegistered = $false

function Write-WidgetProbe([string]$message) {
    if ($ProbeFile) {
        try {
            Add-Content -LiteralPath $ProbeFile -Value $message -Encoding UTF8
        } catch {
            Write-Verbose "위젯 진단 로그를 쓸 수 없습니다. $($_.Exception.Message)"
        }
    }
}

function Test-WidgetServer {
    try {
        $response = Invoke-WebRequest -Uri $widgetUri -UseBasicParsing -TimeoutSec 1
        return $response.Headers['X-SequenceFlow-UI'] -eq '1'
    } catch {
        return $false
    }
}

$view = $null
try {
    if (!(Test-WidgetServer)) {
        throw "Spring Boot에서 위젯을 열 수 없습니다. $widgetUri 주소로 SequenceFlow 서버를 시작하세요."
    }

    [xml]$xaml = @'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
        xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
        xmlns:shell="clr-namespace:System.Windows.Shell;assembly=PresentationFramework"
        Title="SequenceFlow 위젯" Background="#EEF0F8" WindowStyle="None"
        ResizeMode="CanResize" WindowStartupLocation="Manual"
        MinWidth="306" MinHeight="330">
  <shell:WindowChrome.WindowChrome>
    <shell:WindowChrome CaptionHeight="38" ResizeBorderThickness="7"
                        GlassFrameThickness="0" CornerRadius="9"/>
  </shell:WindowChrome.WindowChrome>
  <Border Margin="1" BorderBrush="#DADDED" BorderThickness="1" Background="#F6F7FB">
    <Grid>
      <Grid.RowDefinitions><RowDefinition Height="40"/><RowDefinition Height="*"/></Grid.RowDefinitions>
      <Grid Background="White">
        <StackPanel Orientation="Horizontal" VerticalAlignment="Center" Margin="10,0,0,0">
          <Border Width="22" Height="22" Background="#634CDE" CornerRadius="6">
            <Path Data="M 0 4 L 0 8 M 3 1 L 3 11 M 6 3 L 6 9 M 9 0 L 9 12 M 12 4 L 12 8"
                  Stroke="White" StrokeThickness="1.2" StrokeStartLineCap="Round" StrokeEndLineCap="Round"
                  HorizontalAlignment="Center" VerticalAlignment="Center"/>
          </Border>
          <TextBlock Text="SequenceFlow" Foreground="#252641" FontWeight="SemiBold" FontSize="13"
                     Margin="7,0,0,0" VerticalAlignment="Center"/>
        </StackPanel>
        <StackPanel Orientation="Horizontal" HorizontalAlignment="Right" VerticalAlignment="Center" Margin="0,0,7,0">
          <ToggleButton x:Name="Pin" ToolTip="항상 위에 표시" AutomationProperties.Name="항상 위에 표시"
                  Content="◆" Width="28" Height="26" Margin="1" Foreground="#6248D9"
                  shell:WindowChrome.IsHitTestVisibleInChrome="True"/>
          <Button x:Name="Minimize" ToolTip="최소화" AutomationProperties.Name="최소화"
                  Content="–" Width="28" Height="26" Margin="1"
                  shell:WindowChrome.IsHitTestVisibleInChrome="True"/>
          <Button x:Name="Exit" ToolTip="닫기" AutomationProperties.Name="닫기"
                  Content="×" Width="28" Height="26" Margin="1"
                  shell:WindowChrome.IsHitTestVisibleInChrome="True"/>
        </StackPanel>
      </Grid>
      <Grid Grid.Row="1" x:Name="ContentArea">
        <TextBlock x:Name="Loading" Text="위젯을 여는 중…" TextWrapping="Wrap" TextAlignment="Center"
                   Foreground="#626982" Margin="18" HorizontalAlignment="Center" VerticalAlignment="Center"/>
      </Grid>
    </Grid>
  </Border>
</Window>
'@
    $reader = New-Object System.Xml.XmlNodeReader $xaml
    $window = [Windows.Markup.XamlReader]::Load($reader)
    $pin = $window.FindName('Pin')
    $area = $window.FindName('ContentArea')
    $loading = $window.FindName('Loading')
    $workArea = [System.Windows.SystemParameters]::WorkArea
    $width = if ($saved -and $saved.width -ge 306) { $saved.width } else { 360 }
    $height = if ($saved -and $saved.height -ge 330) { $saved.height } else { 625 }
    $window.Width = [Math]::Min($width, $workArea.Width - 24)
    $window.Height = [Math]::Min($height, $workArea.Height - 28)
    $window.Left = $workArea.Right - $window.Width - 14
    $window.Top = $workArea.Top + 14
    $window.Topmost = !$saved -or $saved.pinned -ne $false
    $pin.IsChecked = $window.Topmost

    $pin.add_Checked({ $window.Topmost = $true })
    $pin.add_Unchecked({ $window.Topmost = $false })
    $window.FindName('Minimize').add_Click({ $window.WindowState = 'Minimized' })
    $window.FindName('Exit').add_Click({ $window.Close() })
    $window.add_Closing({
        try {
            $bounds = $window.RestoreBounds
            if ($bounds.Width -gt 0 -and $bounds.Height -gt 0) {
                @{
                    width = $bounds.Width
                    height = $bounds.Height
                    pinned = $window.Topmost
                } | ConvertTo-Json -Compress | Set-Content -LiteralPath $layoutFile -Encoding UTF8
            }
        } catch {
            Write-Warning "위젯 크기 저장 실패: $_"
        }
    })

    $view = New-Object Microsoft.Web.WebView2.Wpf.WebView2
    $migrationTimer = New-Object System.Windows.Threading.DispatcherTimer
    $migrationTimer.Interval = [TimeSpan]::FromMilliseconds(100)
    $script:migrationChecks = 0
    $migrationTimer.add_Tick({
        if ($script:migrationTask -and $script:migrationTask.IsCompleted) {
            $script:migrationRegistered = $script:migrationTask.Status -eq 'RanToCompletion'
        } elseif (++$script:migrationChecks -lt 40) {
            return
        }
        $migrationTimer.Stop()
        Write-WidgetProbe "Legacy storage prepared: $script:migrationRegistered"
        $script:migrating = $false
        $view.Source = $widgetUri
    })
    if ($ProbeFile) {
        $script:probeTask = $null
        $script:probeChecks = 0
        $probeTimer = New-Object System.Windows.Threading.DispatcherTimer
        $probeTimer.Interval = [TimeSpan]::FromMilliseconds(400)
        $probeTimer.add_Tick({
            if (++$script:probeChecks -gt 40) { $probeTimer.Stop(); return }
            if (!$script:probeTask) {
                $script:probeTask = $view.ExecuteScriptAsync(@'
(() => ({
  revision: document.querySelector('meta[name="sequenceflow-revision"]')?.content,
  viewport: innerWidth,
  buttons: [...document.querySelectorAll('.widget-actions button')].map(button => {
    const box = button.getBoundingClientRect();
    return {
      text: button.textContent.trim(),
      visible: box.width > 0 && box.height > 0 && box.left >= 0 && box.right <= innerWidth &&
        box.top >= 0 && box.bottom <= innerHeight && getComputedStyle(button).visibility === 'visible'
    };
  })
}))()
'@)
                return
            }
            if (!$script:probeTask.IsCompleted) { return }
            if ($script:probeTask.IsFaulted) {
                Write-WidgetProbe "DOM probe failed: $($script:probeTask.Exception)"
                $probeTimer.Stop()
                return
            }
            $result = $script:probeTask.Result | ConvertFrom-Json
            $script:probeTask = $null
            $visible = @($result.buttons | Where-Object visible | ForEach-Object text)
            if ('새 시퀀스' -in $visible) {
                Write-WidgetProbe "DOM verified: $($result.revision), width $($result.viewport), $($visible -join ', ')"
                $probeTimer.Stop()
            } elseif ($script:probeChecks -gt 34) {
                Write-WidgetProbe ("DOM missing actions: " + ($result | ConvertTo-Json -Compress))
                $probeTimer.Stop()
            }
        })
    }
    $properties = New-Object Microsoft.Web.WebView2.Wpf.CoreWebView2CreationProperties
    $properties.UserDataFolder = Join-Path $profile 'WebView'
    $view.CreationProperties = $properties
    $view.add_CoreWebView2InitializationCompleted({
        param($sender, $initialization)
        Write-WidgetProbe "WebView initialized: $($initialization.IsSuccess)"
        if (!$initialization.IsSuccess) {
            $loading.Text = "위젯 화면을 열지 못했습니다. $($initialization.InitializationException.Message)"
            Write-WidgetProbe $loading.Text
            $sender.Visibility = 'Collapsed'
            return
        }
        $sender.CoreWebView2.Settings.AreDefaultContextMenusEnabled = $false
        $sender.CoreWebView2.Settings.AreBrowserAcceleratorKeysEnabled = $false
        $sender.CoreWebView2.add_NewWindowRequested({ param($source, $event) $event.Handled = $true })
        if ($script:migrating) {
            # Read the old WebView origin through a local response without starting the old server.
            $sender.CoreWebView2.add_WebResourceRequested({
                param($source, $event)
                if ($event.Request.Uri -ne $legacyUri.AbsoluteUri) { return }
                $page = @'
<!doctype html><meta charset="utf-8"><body><script>
const keys = ['sequenceflow.profiles.v1', 'sequenceflow.last-run.v1'];
window.chrome.webview.postMessage({
  type: 'widget-storage',
  values: Object.fromEntries(keys.map(key => [key, localStorage.getItem(key)])),
});
</script>
'@
                $stream = [IO.MemoryStream]::new([Text.Encoding]::UTF8.GetBytes($page))
                $event.Response = $source.Environment.CreateWebResourceResponse(
                    $stream, 200, 'OK', "Content-Type: text/html; charset=utf-8")
            })
            $sender.CoreWebView2.AddWebResourceRequestedFilter(
                $legacyUri.AbsoluteUri, [Microsoft.Web.WebView2.Core.CoreWebView2WebResourceContext]::Document,
                [Microsoft.Web.WebView2.Core.CoreWebView2WebResourceRequestSourceKinds]::Document)
            $migrationTimer.Start()
        }
        $sender.CoreWebView2.add_WebMessageReceived({
            param($source, $event)
            try {
                $message = $event.WebMessageAsJson | ConvertFrom-Json
                if ($script:migrating -and !$script:migrationTask -and $event.Source -eq $legacyUri.AbsoluteUri -and
                    $message.type -eq 'widget-storage') {
                    $values = @{}
                    foreach ($key in @('sequenceflow.profiles.v1', 'sequenceflow.last-run.v1')) {
                        if ($message.values.$key -is [string]) { $values[$key] = $message.values.$key }
                    }
                    $payload = ConvertTo-Json -InputObject $values -Compress
                    $payload = $payload.Replace([string][char]0x2028, '\u2028').Replace([string][char]0x2029, '\u2029')
                    $script:migrationTask = $source.AddScriptToExecuteOnDocumentCreatedAsync(@"
if (location.href === '$($widgetUri.AbsoluteUri)') {
  for (const [key, value] of Object.entries($payload)) {
    if (localStorage.getItem(key) === null) localStorage.setItem(key, value);
  }
}
"@)
                    Write-WidgetProbe "Legacy storage keys found: $($values.Count)"
                    return
                }
                if ($event.Source -ne $widgetUri.AbsoluteUri) { return }
                if ($message.type -eq 'widget-ready' -and $message.revision -match '^[a-f0-9]{12}$' -and
                    '새 시퀀스' -in $message.actions) {
                    if ($script:migrationRegistered) {
                        $source.RemoveScriptToExecuteOnDocumentCreated($script:migrationTask.Result)
                        $script:migrationRegistered = $false
                        New-Item -ItemType File -Path $migrationMarker -Force | Out-Null
                    }
                    Write-Host "Widget ready: $($message.revision) (create sequence)"
                }
            } catch { Write-WidgetProbe "WebView message failed: $($_.Exception.Message)" }
        })
    })
    $view.add_NavigationStarting({
        param($sender, $navigation)
        Write-WidgetProbe "Navigation starting: $($navigation.Uri)"
        if ($script:migrating -and $navigation.Uri -eq $legacyUri.AbsoluteUri) { return }
        if ($navigation.Uri -ne $widgetUri.AbsoluteUri) { $navigation.Cancel = $true }
    })
    $view.add_NavigationCompleted({
        param($sender, $navigation)
        Write-WidgetProbe "Navigation completed: $($navigation.IsSuccess), $($navigation.WebErrorStatus)"
        if ($script:migrating) { return }
        if ($navigation.IsSuccess) {
            $loading.Visibility = 'Collapsed'
            if ($ProbeFile) { $probeTimer.Start() }
        }
        else {
            $loading.Text = "로컬 위젯 화면을 열 수 없습니다. ($($navigation.WebErrorStatus))"
            $sender.Visibility = 'Collapsed'
        }
    })
    $null = $area.Children.Add($view)
    $view.Source = if ($script:migrating) { $legacyUri } else { $widgetUri }
    $null = $window.ShowDialog()
} finally {
    if ($null -ne $view) { $view.Dispose() }
}
