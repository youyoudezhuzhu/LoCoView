<div align="center">

# LoCoView

**Different screens, the same scene.**

LAN co-watching for Android · no server · no account · no internet required

</div>

---

## What it is

LoCoView (**Lo**cal + **Co**llaborative + **View**) is an Android app for watching together
on the same local network. One person creates a room and shares their screen plus system
internal audio; others join and watch along with real-time chat.

There is **no cloud server, no sign-up, no internet dependency** — the host's phone *is* the server.

## Status

> **v0.1.0-alpha.1 — runnable prototype**

The app builds and runs. Verified so far:

| Verified | Not verified |
|---|---|
| Full UI flow on a single emulator (Pixel 6 / API 34) | **Playback between two or more devices** |
| Room creation, single-device room entry, member list, chat, QR invite generation | Real-device latency, A/V skew, viewer-to-viewer skew |
| Screen-capture consent → foreground service → MediaProjection → MediaCodec encoding starts | Decoding, Surface rendering, audio output on a receiver |
| Diagnostics screen with real metrics; report export through the system share sheet | QR scanning (no camera in the headless emulator), hotspot / multi-NIC switching |
| 75 JVM unit tests | mDNS discovery, IPv6 discovery, browser viewer entry point |

**No two-device session has been run, and there are no real-device performance measurements.**
See [`docs/ACCEPTANCE_REPORT.md`](docs/ACCEPTANCE_REPORT.md) for the per-requirement status
and [`docs/KNOWN_ISSUES.md`](docs/KNOWN_ISSUES.md) for open problems.

## Key characteristics

| Area | Detail |
|---|---|
| Zero setup | Normal runtime permissions only; no root / ADB / Shizuku / accessibility |
| Local only | No cloud, no STUN/TURN, no public signalling |
| Quality | 720p / 1080p / 1440p, H.264 / H.265 hardware encoding with capability fallback |
| Audio | AudioPlaybackCapture, 48 kHz, PCM-first |
| Sync | Four-timestamp clock sync, audio master clock, video scheduled against audio timestamps |
| Room | UDP discovery, password rooms, QR / manual-address join, member management |
| Chat | Live overlay / danmaku / clean mode, per-viewer preference |
| Diagnostics | Measured / estimated / configured metrics, exportable report |

## Build

```bash
git clone https://github.com/youyoudezhuzhu/LoCoView.git
cd LoCoView
./gradlew :app:assembleDebug
./gradlew test
```

Requires JDK 17+ and Android SDK with compileSdk 36.

## Documentation

All design docs are in [`docs/`](docs/), written in Chinese with English technical terms.
Start with [`docs/TECHNICAL_RESEARCH.md`](docs/TECHNICAL_RESEARCH.md) (source-level research of
9 reference projects, including commits, licenses, and open questions).

## License

[Apache License 2.0](LICENSE). Third-party attributions in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
