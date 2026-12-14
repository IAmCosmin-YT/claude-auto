# Android Auto compatibility report: Claude Auto 1.0.0

**Target:** real Android Auto head units (projected from the phone). This is not a phone mock-up and not an Android Automotive OS build.
**Library:** AndroidX Car App Library **1.7.0** (latest stable at build time; 1.8 was still a release candidate). `minCarApiLevel` 2.

## How the app appears in the car

| Item | Implementation |
|---|---|
| App type | Car App Library templated app (`automotive_app_desc` → `template`) |
| Default component | `ClaudeWeatherCarAppService`, category **`androidx.car.app.category.WEATHER`** |
| Alternative | `ClaudeCarAppService`, category **NAVIGATION** (disabled by default; switch in phone Settings → Android Auto display → Full screen) |
| Screen | `NavigationTemplate` with a drawing **surface** (`SurfaceCallback`, hardware canvas, Choreographer frame loop) and a context-sensitive **action strip** |
| Permissions | `androidx.car.app.NAVIGATION_TEMPLATES`, `androidx.car.app.ACCESS_SURFACE`, `com.google.android.gms.permission.CAR_SPEED`, `RECORD_AUDIO` |

The weather category is the one that lets a templated app draw on a surface **while Google Maps keeps the navigation slot**. The head unit then shows Claude Auto in the panel beside the map, the same approach as the reference project aa-lyrics. The packaged manifest of the signed APK was checked with `aapt2`: weather service enabled, navigation twin disabled, all metadata present.

## Requested items vs. what the platform allows

| Request | Status | Notes |
|---|---|---|
| Runs on the real head unit, not a phone mock-up | ✅ | Everything the car shows is drawn by `SceneRenderer` on the car's surface. The phone only mirrors the same renderer for monitoring. |
| Not full screen, Google Maps visible | ✅ | Weather category → side panel next to Maps. |
| **50/50 split with Maps** | ❌ **Not possible** | The Car App Library has no API to choose the split. The head unit decides panel sizes (it varies by screen width and Android Auto version). The renderer adapts to whatever area the host gives it (`visibleArea`). |
| Animated character, chat, media on the car screen | ✅ (custom drawing) | Allowed on the navigation and weather surfaces. |
| Videos visible "even in drive" | ⚠️ **Parked only, by design** | **Pictures and voice messages work while driving. Video playback is paused/blocked while the car is moving**, with the message "Video plays when parked", which resumes when parked. Speed comes from `CarHardwareManager` (`CAR_SPEED`). Playing video to the driver while moving is unsafe and against Android Auto's driver-distraction rules. I won't remove this. |
| Animations while driving | ✅ configurable | Google's quality guidelines say weather apps shouldn't animate while driving. Sideloaded apps aren't reviewed, but the setting *Animate while driving* (off = calm mode at a third of the frame rate, no random events) is provided. Chat is shortened to the last 4 messages and code is hidden while moving. |
| Voice input in the car | ✅ | On Car API level 5+ with Android 13+ phones, the **car's microphone** is used via `CarAudioRecord`, piped into Android speech recognition with local silence detection. Otherwise the phone mic is used, and the UI says which. |
| Voice output through car speakers | ✅ | TTS uses `USAGE_ASSISTANT` with transient ducking focus, so Android Auto routes it to the car audio and lowers navigation/music. |
| Claude reacts to speed, braking and parking | ✅ from the car's speed | Uses `CarInfo` speed (`CAR_SPEED`). Android Auto offers **no brake-pedal or gear data** to apps, so braking is worked out from how quickly the speed drops (soft below −2.8 m/s², hard below −5.5 m/s²). "Parked" means standing still for 4 s or more. If the car doesn't report speed, the reactions stay off. With *Animate while driving* off, Claude only leans and changes expression, without moving animation or particles. |
| Remote desktop | 📱 phone only | As requested: the companion refuses `rc_*` messages from the car connection (tested). |
| Keyboard typing in the car | ❌ | Android Auto doesn't allow free text entry for this category. Use voice; corrections can be typed on the phone. |

## Things that cannot run on a production head unit, or need extra steps

1. **Sideloaded car apps are hidden** unless the installer is the Play Store. You plan to use **KingInstaller**, which sets that. Also enable *Unknown sources* in Android Auto's developer settings.
2. **Release builds check the host.** `HostValidator` allows all hosts in debug builds. Release builds accept the hosts in `hosts_allowlist_sample` (Android Auto, Desktop Head Unit). Use the release APK in the car.
3. **50/50 split**: not available (see above).
4. **Video while moving**: blocked by design (see above).
5. **Android Automotive OS** (cars with Google built-in, no phone) is a different platform. This build targets **Android Auto** only.

## Verified here vs. needs your car

| Verified on this PC | Needs a real head unit or the Desktop Head Unit |
|---|---|
| APK builds, is signed (v2) and passes lint | Appearance in the AA launcher after a KingInstaller install |
| Car scene renders all 19 states at 1280×720 and 800×480 (Robolectric, real Skia; PNGs in `docs/renders`) | Actual side-panel size next to Maps on your unit |
| ExoPlayer → surface video pipeline (on the emulator's car-preview mirror) | `CarAudioRecord` car mic and speed-based video blocking |
| Phone app, pairing, chat, media, remote desktop against the real PC companion | Touch, scroll and action-strip behaviour of your head unit |

The Desktop Head Unit and an emulator with the Play Store / Android Auto app were not available on this PC, so the car-side behaviour hasn't been run in a head-unit host yet.
