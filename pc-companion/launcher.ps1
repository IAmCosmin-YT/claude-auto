# Claude Auto companion launcher: checks prerequisites, asks for the project folder on first run,
# opens the pairing page and keeps the server running (restarting it if it crashes).
param(
  [string]$Project = '',
  [switch]$ChangeProject,
  [switch]$NoBrowser,
  [switch]$DisableRemoteDesktop,
  [switch]$NoMobileData
)
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $here
$Host.UI.RawUI.WindowTitle = 'Claude Auto companion'

function Say($msg, $color = 'Gray') { Write-Host "  $msg" -ForegroundColor $color }
Write-Host ''
Write-Host '  Claude Auto - PC companion' -ForegroundColor DarkYellow
Write-Host '  -----------------------------' -ForegroundColor DarkGray

# --- prerequisites -----------------------------------------------------------------------------
if (-not (Get-Command node -ErrorAction SilentlyContinue)) { Say 'Node.js 18+ is required: https://nodejs.org (LTS), then run this again.' Red; exit 1 }
$nodeMajor = [int]((node -v).TrimStart('v').Split('.')[0])
if ($nodeMajor -lt 18) { Say "Node.js $((node -v)) is too old; install 18 or newer." Red; exit 1 }
if (-not (Get-Command claude -ErrorAction SilentlyContinue)) { Say 'Claude Code is not installed. Install it from https://claude.com/claude-code' Yellow }
if (-not (Get-Command ffmpeg -ErrorAction SilentlyContinue)) { Say 'FFmpeg not found: screenshots, clips and remote desktop need it (winget install Gyan.FFmpeg).' Yellow }

# Mobile data: a Cloudflare quick tunnel (outbound only, no router changes) needs cloudflared.
$cfPaths = @("${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe", "$env:ProgramFiles\cloudflared\cloudflared.exe")
$haveCf = (Get-Command cloudflared -ErrorAction SilentlyContinue) -or ($cfPaths | Where-Object { Test-Path $_ })
if (-not $NoMobileData -and -not $haveCf) {
  Say 'Mobile data access needs cloudflared (free, from Cloudflare). Without it the phone only works on your home network.' Yellow
  $answer = Read-Host '  Install cloudflared now with winget? [Y/n]'
  if ($answer -eq '' -or $answer -match '^[Yy]') {
    winget install --id Cloudflare.cloudflared -e --accept-source-agreements --accept-package-agreements
    if ($LASTEXITCODE -ne 0) { Say 'cloudflared install failed; continuing without mobile data.' Yellow }
  }
}

if (-not (Test-Path (Join-Path $here 'node_modules\@anthropic-ai\claude-agent-sdk'))) {
  Say 'Installing companion dependencies (first run)...'
  npm install --omit=dev --no-audit --no-fund | Out-Host
  if ($LASTEXITCODE -ne 0) { Say 'npm install failed.' Red; exit 1 }
}

# Claude Code sign-in (subscription login; no API key needed)
if (Get-Command claude -ErrorAction SilentlyContinue) {
  try {
    $auth = claude auth status 2>$null | ConvertFrom-Json
    if (-not $auth.loggedIn -and -not $env:ANTHROPIC_API_KEY) {
      Say 'Claude Code is not signed in. A Claude Code window will open: type /login, finish in the browser, then type /exit.' Yellow
      Start-Process -Wait -FilePath 'cmd.exe' -ArgumentList '/c', 'claude'
    } else { Say "Claude Code signed in ($($auth.authMethod))" Green }
  } catch { Say 'Could not check Claude Code sign-in; continuing.' DarkGray }
}

# --- project folder ----------------------------------------------------------------------------
$dataDir = if ($env:CLAUDE_AUTO_HOME) { $env:CLAUDE_AUTO_HOME } else { Join-Path $env:APPDATA 'ClaudeAuto' }
New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
$cfgFile = Join-Path $dataDir 'config.json'
$cfg = if (Test-Path $cfgFile) { Get-Content $cfgFile -Raw | ConvertFrom-Json } else { [pscustomobject]@{} }

if ($Project) { $projectDir = $Project }
elseif (-not $ChangeProject -and $cfg.projectDir -and (Test-Path $cfg.projectDir)) { $projectDir = $cfg.projectDir }
else {
  Add-Type -AssemblyName System.Windows.Forms
  $dlg = New-Object System.Windows.Forms.FolderBrowserDialog
  $dlg.Description = 'Choose the project folder Claude Code should work in'
  $dlg.ShowNewFolderButton = $true
  if ($dlg.ShowDialog() -ne 'OK') { Say 'No project folder chosen.' Red; exit 1 }
  $projectDir = $dlg.SelectedPath
}
$env:CLAUDE_AUTO_PROJECT = (Resolve-Path $projectDir).Path
if ($DisableRemoteDesktop) { $env:CLAUDE_AUTO_REMOTE_DESKTOP = '0' }
if ($NoMobileData) { $env:CLAUDE_AUTO_REMOTE_ACCESS = '0' }
Say "Project: $env:CLAUDE_AUTO_PROJECT" Cyan

$port = if ($cfg.port) { [int]$cfg.port } else { 8787 }

# --- firewall (one-time, needs admin; skipped silently otherwise) --------------------------------
$rule = Get-NetFirewallRule -DisplayName 'Claude Auto companion' -ErrorAction SilentlyContinue
if (-not $rule) {
  Say "Allowing port $port through Windows Firewall (you may see an admin prompt)..."
  try {
    Start-Process powershell.exe -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList '-NoProfile', '-Command',
      "New-NetFirewallRule -DisplayName 'Claude Auto companion' -Direction Inbound -Protocol TCP -LocalPort $port -Action Allow -Profile Private,Domain | Out-Null"
  } catch { Say 'Firewall rule not added; if the phone cannot connect, allow Node.js on private networks.' Yellow }
}

if (-not $NoBrowser) { Start-Job -ScriptBlock { param($p) Start-Sleep 2; Start-Process "http://127.0.0.1:$($p + 1)/" } -ArgumentList $port | Out-Null }

# --- run (auto-restart on crash) ---------------------------------------------------------------
while ($true) {
  node (Join-Path $here 'src\server.js')
  $code = $LASTEXITCODE
  if ($code -eq 0) { break }
  Say "Companion stopped (exit $code). Restarting in 3 seconds... (Ctrl+C to quit)" Yellow
  Start-Sleep 3
}
