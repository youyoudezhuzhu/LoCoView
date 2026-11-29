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

> **v0.1.0-alpha.1 — Phase 1 in development**

Phase 1 targets: installable, discoverable, and able to watch the same content together.
The only media source in phase 1 is **screen capture with system internal audio**, but the
architecture reserves interfaces for local files, network video, NAS libraries and external streams.

For an honest per-requirement status table, see [`docs/ACCEPTANCE_REPORT.md`](docs/ACCEPTANCE_REPORT.md).

## Key characteristics

| Area | Detail |
|---|---|
| Zero setup | Normal runtime permissions only; no root / ADB / Shizuku / accessibility |
| Local only | No cloud, no STUN/TURN, no public signalling |
| Quality | 720p / 1080p / 1440p, H.264 / H.265 hardware encoding |
| Audio | AudioPlaybackCapture, 48 kHz, PCM-first |
| Latency targets | Real-time 100–200 ms; sync mode 200–350 ms |
| Sync targets | A/V skew ≤20 ms; viewer-to-viewer ≤30 ms |
| Room | Auto-discovery, password rooms, QR join, member management |
| Chat | Live overlay / danmaku / clean mode, per-viewer preference |

## Build

```bash
git clone https://github.com/youyoudezhuzhu/LoCoView.git
cd LoCoView
./gradlew :app:assembleDebug
```

Requires JDK 17+ and Android SDK with compileSdk 36.

## Documentation

All design docs are in [`docs/`](docs/), written in Chinese with English technical terms.
Start with [`docs/TECHNICAL_RESEARCH.md`](docs/TECHNICAL_RESEARCH.md) (source-level research of
9 reference projects, including commits, licenses, and 26 open questions).

## License

[Apache License 2.0](LICENSE). Third-party attributions in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

<div align="center">**by jzh**</div>
