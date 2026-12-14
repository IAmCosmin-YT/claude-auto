# Claude Auto input agent: injects mouse and keyboard input on this PC with the Win32 SendInput
# API. Reads one JSON command per line from stdin (sent only by the companion server, which only
# accepts them from the paired phone app). Coordinates are normalized 0..1 over the whole
# virtual desktop (all monitors).
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class CaInput {
  [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Explicit)] struct UNION { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
  [StructLayout(LayoutKind.Sequential)] struct INPUT { public uint type; public UNION u; }
  [DllImport("user32.dll", SetLastError=true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
  [DllImport("user32.dll")] static extern uint MapVirtualKey(uint code, uint mapType);
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
  [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
  [DllImport("kernel32.dll")] static extern IntPtr OpenProcess(uint access, bool inherit, uint pid);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  [DllImport("advapi32.dll")] static extern bool OpenProcessToken(IntPtr p, uint access, out IntPtr token);
  [DllImport("advapi32.dll")] static extern bool GetTokenInformation(IntPtr t, int cls, out int info, int len, out int ret);
  // Captured area in virtual-desktop pixels; phone coordinates (0..1) map onto it.
  public static int RX, RY, RW, RH;
  static bool Elevated(IntPtr process) {
    IntPtr tok; int e = 0, ret;
    if (!OpenProcessToken(process, 0x0008, out tok)) return false;
    try { GetTokenInformation(tok, 20, out e, 4, out ret); } finally { CloseHandle(tok); }
    return e != 0;
  }
  /** Returns the foreground process id when it runs as administrator and this agent does not (Windows then drops our input). */
  public static uint BlockedForeground() {
    if (Elevated(System.Diagnostics.Process.GetCurrentProcess().Handle)) return 0;
    uint pid; GetWindowThreadProcessId(GetForegroundWindow(), out pid);
    if (pid == 0) return 0;
    IntPtr h = OpenProcess(0x1000, false, pid);
    if (h == IntPtr.Zero) return 0;
    try { return Elevated(h) ? pid : 0; } finally { CloseHandle(h); }
  }
  const uint MOVE=0x0001, LDOWN=0x0002, LUP=0x0004, RDOWN=0x0008, RUP=0x0010, MDOWN=0x0020, MUP=0x0040, WHEEL=0x0800, HWHEEL=0x1000, ABS=0x8000, VDESK=0x4000;
  const uint KUP=0x0002, UNICODE=0x0004, EXT=0x0001;
  static void Send(INPUT[] a) { SendInput((uint)a.Length, a, Marshal.SizeOf(typeof(INPUT))); }
  static INPUT M(uint f, int dx, int dy, uint data) { var i = new INPUT(); i.type = 0; i.u.mi.dwFlags = f; i.u.mi.dx = dx; i.u.mi.dy = dy; i.u.mi.mouseData = data; return i; }
  static INPUT K(ushort vk, ushort scan, uint f) { var i = new INPUT(); i.type = 1; i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = f; return i; }
  public static void MoveNorm(double x, double y) {
    int vx = GetSystemMetrics(76), vy = GetSystemMetrics(77), vw = GetSystemMetrics(78), vh = GetSystemMetrics(79);
    int rw = RW > 0 ? RW : vw, rh = RH > 0 ? RH : vh, rx = RW > 0 ? RX : vx, ry = RH > 0 ? RY : vy;
    double px = rx + Math.Max(0, Math.Min(1, x)) * (rw - 1), py = ry + Math.Max(0, Math.Min(1, y)) * (rh - 1);
    int ax = (int)Math.Round((px - vx) * 65535.0 / Math.Max(1, vw - 1)), ay = (int)Math.Round((py - vy) * 65535.0 / Math.Max(1, vh - 1));
    Send(new[] { M(MOVE | ABS | VDESK, ax, ay, 0) });
  }
  /** Relative mouse movement: what games read for camera/aim (raw input ignores absolute moves). */
  public static void Rel(int dx, int dy) { Send(new[] { M(MOVE, dx, dy, 0) }); }
  public static void Button(string b, bool down) {
    uint f = b == "right" ? (down ? RDOWN : RUP) : b == "middle" ? (down ? MDOWN : MUP) : (down ? LDOWN : LUP);
    Send(new[] { M(f, 0, 0, 0) });
  }
  public static void Wheel(int dy, int dx) {
    if (dy != 0) Send(new[] { M(WHEEL, 0, 0, unchecked((uint)dy)) });
    if (dx != 0) Send(new[] { M(HWHEEL, 0, 0, unchecked((uint)dx)) });
  }
  public static void Key(ushort vk, bool down) {
    bool ext = vk == 0x21 || vk == 0x22 || vk == 0x23 || vk == 0x24 || (vk >= 0x25 && vk <= 0x28) || vk == 0x2D || vk == 0x2E || vk == 0x5B || vk == 0x5C || vk == 0xA3 || vk == 0xA5;
    // Include the hardware scan code: games (raw input / DirectInput) read it and ignore keys without one.
    ushort scan = (ushort)MapVirtualKey(vk, 0);
    Send(new[] { K(vk, scan, (down ? 0 : KUP) | (ext ? EXT : 0)) });
  }
  public static void Text(string s) {
    foreach (char c in s) { Send(new[] { K(0, c, UNICODE), K(0, c, UNICODE | KUP) }); }
  }
}
'@
[CaInput]::SetProcessDPIAware() | Out-Null
$script:lastBlockCheck = [DateTime]::MinValue
$script:blockedPid = 0
function Test-Blocked {
  if (([DateTime]::UtcNow - $script:lastBlockCheck).TotalMilliseconds -lt 1500) { return }
  $script:lastBlockCheck = [DateTime]::UtcNow
  $p = [CaInput]::BlockedForeground()
  if ($p -ne $script:blockedPid) {
    $script:blockedPid = $p
    $name = ''
    if ($p) { try { $name = (Get-Process -Id $p).ProcessName } catch { } }
    [Console]::Out.WriteLine((@{ blocked = $name } | ConvertTo-Json -Compress))
    [Console]::Out.Flush()
  }
}
[Console]::Out.WriteLine('{"ready":true}')
[Console]::Out.Flush()
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  if ($line.Trim().Length -eq 0) { continue }
  try {
    $c = $line | ConvertFrom-Json
    if ($c.op -ne 'screen' -and $c.op -ne 'region') { Test-Blocked }
    switch ($c.op) {
      'rel'   { [CaInput]::Rel([int]$c.dx, [int]$c.dy) }
      'region' { [CaInput]::RX = [int]$c.x; [CaInput]::RY = [int]$c.y; [CaInput]::RW = [int]$c.w; [CaInput]::RH = [int]$c.h }
      'move'  { [CaInput]::MoveNorm([double]$c.x, [double]$c.y) }
      'down'  { if ($null -ne $c.x) { [CaInput]::MoveNorm([double]$c.x, [double]$c.y) }; [CaInput]::Button([string]$c.button, $true) }
      'up'    { if ($null -ne $c.x) { [CaInput]::MoveNorm([double]$c.x, [double]$c.y) }; [CaInput]::Button([string]$c.button, $false) }
      'click' {
        if ($null -ne $c.x) { [CaInput]::MoveNorm([double]$c.x, [double]$c.y) }
        $n = 1; if ($c.count) { $n = [int]$c.count }
        for ($i = 0; $i -lt $n; $i++) { [CaInput]::Button([string]$c.button, $true); [CaInput]::Button([string]$c.button, $false) }
      }
      'wheel' { [CaInput]::Wheel([int]$c.dy, [int]$c.dx) }
      'key'   { [CaInput]::Key([uint16]$c.vk, [bool]$c.down) }
      'tap'   {
        foreach ($m in @($c.mods)) { if ($m) { [CaInput]::Key([uint16]$m, $true) } }
        [CaInput]::Key([uint16]$c.vk, $true); [CaInput]::Key([uint16]$c.vk, $false)
        $r = @($c.mods); [array]::Reverse($r)
        foreach ($m in $r) { if ($m) { [CaInput]::Key([uint16]$m, $false) } }
      }
      'text'  { [CaInput]::Text([string]$c.text) }
      'screen' {
        $v = [System.Windows.Forms.SystemInformation]::VirtualScreen
        $mons = @([System.Windows.Forms.Screen]::AllScreens | ForEach-Object { @{ x = $_.Bounds.X; y = $_.Bounds.Y; w = $_.Bounds.Width; h = $_.Bounds.Height; primary = $_.Primary } })
        [Console]::Out.WriteLine((@{ screen = @{ x = $v.X; y = $v.Y; w = $v.Width; h = $v.Height }; monitors = $mons } | ConvertTo-Json -Compress -Depth 4))
        [Console]::Out.Flush()
      }
    }
  } catch {
    [Console]::Out.WriteLine((@{ error = $_.Exception.Message } | ConvertTo-Json -Compress))
    [Console]::Out.Flush()
  }
}
