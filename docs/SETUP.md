# Claude Auto: setup and pairing

Claude Auto has two parts:

| Part | Where it runs | What it does |
|---|---|---|
| **PC companion** (`pc-companion/`) | Your Windows PC | Runs Claude Code through the official Claude Agent SDK in your project folder. It serves an encrypted, authenticated connection to the phone, and captures screenshots and clips with FFmpeg. It also streams your desktop for remote control (phone only). |
| **Android app** (`dist/ClaudeAuto-1.0.0-release.apk`) | Your phone and your car's Android Auto screen | The animated car display (beside Google Maps), voice in and out, chat, and media. The phone side is for settings, monitoring and remote desktop. |

No Anthropic API key is used. The companion runs the Claude Code installed on your PC, with your existing Claude login (Pro/Max subscription or whatever `claude` is signed in with).

---

## 1. PC (one time)

Requirements (all were already present on this PC): Windows 10/11, Node.js 18+, Claude Code (`claude`), FFmpeg on PATH.

1. **Sign Claude Code in.** Open a terminal, run `claude`, type `/login` and finish the browser sign-in, then exit.
   *Right now this PC reports "Not logged in", and every prompt from the car returns that message until you do this.*
2. Double-click **`Start Claude Auto.bat`** in `E:\Claude\ClaudeAA`.
   - On first run it installs the Node packages, checks Claude Code, FFmpeg and the login, and asks you to pick your **game project folder**.
   - It asks Windows for permission to add the firewall rule "Claude Auto companion" for TCP port 8787. Accept it, or the phone cannot connect.
   - It opens the **pairing page** in your browser. That page is only reachable from the PC itself.
3. Leave the window open. If the companion crashes it restarts itself.

Launcher options (from PowerShell in `pc-companion`):

```powershell
.\launcher.ps1 -ChangeProject
```
```powershell
.\launcher.ps1 -Project "D:\Games\MyGame"
```
```powershell
.\launcher.ps1 -DisableRemoteDesktop
```

Data lives in `%APPDATA%\ClaudeAuto`: the config, TLS certificate, hashed device tokens and captured media.

## 2. Phone

1. Install `dist\ClaudeAuto-1.0.0-release.apk` **with KingInstaller**, so Android Auto treats it as a Play Store install. Android Auto hides car apps that were sideloaded any other way.
2. Open Claude Auto on the phone and allow the **microphone** and **notifications**.
3. **Pair:** tap **Scan pairing QR** and scan the QR on the PC pairing page.
   The QR carries the PC's address, its certificate fingerprint and a one-time secret, so it's fully verified.
   *Or* type the PC address, the port (8787) and the 6-digit code. Then compare the certificate fingerprint the app shows with the one on the pairing page before tapping **It matches**.
4. The home screen shows **Connected to <PC>** and a live mirror of the car screen.

The pairing code lasts 10 minutes and works once. Five wrong attempts replace it. You can remove paired devices from the PC pairing page or with **Settings → Unpair**.

## 3. Android Auto

1. In the **Android Auto** phone settings, tap the version number 10 times to unlock developer settings. Then, in the ⋮ menu → Developer settings, turn on **Unknown sources**. Do this as well as using KingInstaller.
2. Connect to the car (or the Desktop Head Unit). Claude Auto appears in the launcher.
3. **Beside Google Maps (default):** start navigation in Google Maps, then open Claude Auto. It runs as a *weather* app, and the head unit shows it in the side panel next to the map.
   **Full screen:** Phone app → Settings → Android Auto display → *Full screen*. Then disconnect and reconnect Android Auto.

Car controls (the action strip on the screen):

| Situation | Buttons |
|---|---|
| Normal | 🎤 talk · 💬 chat/scene · ⏹ stop (while Claude works) or 🖼 latest media |
| Listening | Done · Cancel |
| Reviewing what you said | Send · Add (dictate more) · Cancel. It sends by itself after the countdown (Settings → automatic send delay). |
| Claude asks permission | Approve · Deny |

Tap Claude to open the conversation. Tap the back arrow, or wait (automatic idle), to return to the scene. Tap a picture, clip or voice message to view it.

## 4. Mobile data (away from home)

Built in, with no app needed on the phone and nothing to change on your router:

1. On the PC, **install cloudflared** once. The launcher offers to do it with winget on first start, or run:
   ```powershell
   winget install --id Cloudflare.cloudflared -e
   ```
2. Start the companion. The pairing page shows **Mobile data: Ready (Cloudflare tunnel)**.
3. **Pair, or open the app once, while the phone is on your home Wi-Fi.** That's when the phone receives the rendezvous key, over the pinned local connection only.
4. Away from home, the app tries your local address first, then the tunnel automatically. The phone home screen says **Connected to <PC> over mobile data**.

How it works and why it's safe:

- The companion runs a **Cloudflare quick tunnel**: an outbound connection that gets a public `https://<random>.trycloudflare.com` address. No port is opened on your router.
- That address changes when the PC or tunnel restarts. The PC publishes the new one to a private, random **ntfy.sh** topic, encrypted with AES-256-GCM using a key only your paired phones have. The relay only ever sees ciphertext.
- Before sending its token through the tunnel, the phone makes the PC **sign a random challenge with its TLS private key**, and checks it against the certificate pinned at pairing. A stale or reassigned tunnel address can never receive your token.
- The **6-digit pairing code is refused through the tunnel**, so nobody on the internet can try codes. Pair at home (or scan the QR at the PC).
- Your traffic is encrypted to Cloudflare's edge and inside the tunnel. Cloudflare terminates TLS, so in principle Cloudflare can see the traffic. If you want strict end-to-end encryption instead, use **Tailscale** on the PC and phone. The companion also advertises its Tailscale address, and that path keeps the pinned certificate end to end.

Turn it off with `.\launcher.ps1 -NoMobileData`, or on the phone under Settings → *Use mobile data when away*.

Remote desktop over mobile data uses a lot of data. Pick **Data saver** in the Desktop tab. As a rough guide, that's a few MB per minute, depending heavily on how much of the screen changes.

## 5. Remote desktop

- **Landscape:** tap *Landscape* (or rotate). The PC screen fills the whole phone. Floating buttons on the right: **Tools** (modes, quality, keys, typing), **Game**, **Lock/Unlock** rotation. Swipe from the edge to bring back Android's bars.
- **Game mode:** dragging sends relative mouse movement (camera/aim). Taps click in place, and hold-down **W A S D / Shift / E / Esc / Jump** keys appear. Keys are sent with hardware scan codes, so games receive them.
- **Fullscreen apps:** the screen is captured with Desktop Duplication, so fullscreen games and videos stream normally. When an app switches display mode, the stream restarts by itself.
- **Administrator apps** (Task Manager, some games and anti-cheat, installers): Windows blocks input from normal programs to them. The phone shows a red banner naming the app. To control them, right-click **Start Claude Auto.bat** → *Run as administrator*. UAC prompts on the secure desktop can never be controlled remotely; that's a Windows rule.

## 6. Model, effort, folder, accounts, chats

- **Chat tab:** the ☰ button lists your chats (this folder or all folders; picking one from another folder switches Claude Code there). The model chip (e.g. *Opus 5.5 · high*) opens the model and effort picker. Changes apply from your next message.
- **Settings → Claude Code setup:**
  - **Account:** switch accounts, *Sign in on PC*, or *Add account* (e.g. Team). Adding or signing in opens a Claude Code sign-in window on the PC; finish it there or from the Desktop tab.
  - Each extra account is its own Claude Code config folder, with your skills, plugins, CLAUDE.md and user MCP servers copied in. Chats are kept per account.
  - **Model and effort.**
  - **Project folder:** browse the PC's folders. Switching starts a new chat in that folder.

### Driving reactions

Claude reacts to the car's speed:
- **0 km/h at a light:** taps a foot and looks around.
- **Under 40 km/h:** a relaxed trot.
- **40–80 km/h:** jogging.
- **80–120 km/h:** running, focused, with wind streaks.
- **Over 120 km/h:** sprinting with sunglasses, cheeks flapping.

Snow streams past faster as you go faster.
- **Braking:** Claude lurches forward. A hard brake adds flailing arms, a "!" and skid dust.
- **Parking** (stopped 4 s or more): a hop, a "P" sign and a stretch.
- **Pulling away:** Claude is pushed back.
- **Parked for 90 s with nothing happening:** Claude dozes off.

Settings → Animation: *React to driving*, and *Preview driving animations* (a 50-second pretend drive on the phone's preview only).

## 7. Asking Claude for media

Claude has extra tools in every session:

- `take_screenshot`: the whole desktop or one window ("take a screenshot of the game window").
- `record_clip`: an FFmpeg capture of up to 30 s by default ("record 10 seconds of gameplay").
- `send_media`: sends an existing PNG/JPEG/WebP/MP4/audio file.
- `list_capture_sources`: lists windows and audio devices.

Media appears in the car (opened automatically if *Open new media automatically* is on) and in the phone's Media tab. From the phone viewer, **Show on car screen** pushes any item to the car.

## 8. Rebuilding the APK

```powershell
cd E:\Claude\ClaudeAA\android; $env:JAVA_HOME="C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot"; .\gradlew.bat assembleRelease
```

Release signing reads `android\keystore.properties` and `android\release.jks`. Both are excluded from version control. **Back them up.** Updates must be signed with the same key, or Android refuses to install over the existing app.
