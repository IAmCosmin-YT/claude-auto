# Claude Auto

**Talk to Claude Code on your Windows PC from your car's Android Auto screen.**

A pixel-art Claude lives in a snowy winter night next to Google Maps. You speak, Claude Code works on your PC (editing files, running commands, using your skills and MCP servers), and Claude shows you on the car screen what he's doing: thinking, typing, searching, taking screenshots, celebrating when the job's done.

<p align="center">
  <img src="docs/renders/wide_coding.png" width="49%" alt="Claude coding">
  <img src="docs/renders/wide_chat.png" width="49%" alt="Conversation on the car screen">
</p>
<p align="center">
  <img src="docs/renders/drive_highway.png" width="32%" alt="Highway speed">
  <img src="docs/renders/drive_hard_brake.png" width="32%" alt="Hard braking">
  <img src="docs/renders/drive_parked.png" width="32%" alt="Parked">
</p>

> Unofficial fan project, not affiliated with or endorsed by Anthropic. "Claude" and the Claude mascot belong to Anthropic.

## What it does

**In the car (Android Auto, real head unit, not a phone mirror)**
- Runs beside Google Maps as a side-panel app (weather-app layout). There's an optional full-screen mode.
- Voice in: the car's mic where available (Android 13+), with a live transcript, automatic send after a pause, and Send/Cancel. English and Romanian.
- Voice out: Claude's answers through the car speakers. Code is never read aloud.
- An animated pixel-art Claude for every step:
  - **Claude Code activity:** idle, listening, thinking, coding (with keyboard and sunglasses), reading, searching, terminal, browsing, MCP, screenshots, recording, computer use, agents, planning, done, error.
  - **Random events:** Santa hat, snowflake catch, dance, slipping on ice.
  - **Driving:** jogs faster with your speed, lurches when you brake, celebrates when you park.
- A full-screen conversation, plus pictures, voice messages and videos from Claude. Video plays only while parked.

**On the phone (settings and monitoring)**
- Live mirror of the car screen, chat with all your chats across folders, media gallery.
- Choose the model and effort, the project folder, and the Claude Code account (personal or team).
- **Remote desktop** for the PC: touchpad and direct modes, a keyboard, fullscreen landscape, and a Game mode with relative mouse and hold-down WASD.
- Works on home Wi-Fi and on **mobile data**, through an outbound Cloudflare tunnel. Nothing to open on your router.

**On the PC: the companion** (`pc-companion/`, Node.js)
- Runs the real Claude Code through the [Claude Agent SDK](https://docs.claude.com/en/api/agent-sdk/overview), using your normal Claude Code login. No API key needed.
- Gives Claude tools to take screenshots and record short clips with FFmpeg, and sends them to the car.
- One-click launcher: `Start Claude Auto.bat`.

## Security

- **Pairing:** a 6-digit code or QR code shown on the PC. The phone pins the PC's own TLS certificate, and each phone gets its own token, which the PC stores only as a hash.
- **Mobile data:**
  - Before sending its token, the phone checks a signature from the PC's private key, so a stale or reassigned tunnel address never receives it.
  - The changing tunnel address is published only end-to-end encrypted.
  - Code pairing is refused through the tunnel.
- **Remote desktop:** only works from the paired phone app, never from the car screen.
- **Nothing secret is in this repository.** Keys, tokens and certificates are created on your own PC at first run. Don't port-forward the companion's port.

## Get started

1. **PC:** install Node.js 20+, FFmpeg and Claude Code. Run `claude` once and `/login`. Then double-click **`Start Claude Auto.bat`**.
2. **Phone:** install the APK from [Releases](../../releases), then scan the pairing QR code.
3. **Car:** sideloaded apps only appear in Android Auto when the installer is the Play Store (for example, use KingInstaller). Also turn on *Unknown sources* in Android Auto's developer settings.

Full guide: **[docs/SETUP.md](docs/SETUP.md)** · What the car allows: **[docs/ANDROID_AUTO_COMPATIBILITY.md](docs/ANDROID_AUTO_COMPATIBILITY.md)** · Tests: **[docs/TEST_RESULTS.md](docs/TEST_RESULTS.md)**

## Build it yourself

```powershell
cd android
.\gradlew assembleDebug                       # debug build, no signing setup needed
```

For a release build, create your own `android/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) and keystore. They're ignored by git.

```powershell
cd pc-companion
npm install
npm test                                      # integration tests against a real server instance
```

## Project layout

| Path | What |
|---|---|
| `android/` | Kotlin app: Car App Library 1.7 (car screen), Jetpack Compose (phone), pixel-art renderer |
| `pc-companion/` | Windows companion: Agent SDK bridge, capture tools, remote desktop, tunnel |
| `Start Claude Auto.bat` | One-click launcher |
| `docs/` | Setup, Android Auto compatibility report, test results, renders of every animation |
