# CineHaptic

Physical effects for movies on your phone. A laptop plays a film in the browser, and an Android phone placed next to it **vibrates on hits and explosions and fires its camera flash on gunshots**, in sync with the picture.

CineHaptic is a prototype built for a university seminar on *real-time communication in mobile applications (WebSocket, SSE)*. The demo profile is hand-tuned for the Blender Studio short film [*Charge*](https://studio.blender.org/projects/charge/): every robot gunshot is a 60 ms flash placed on the exact muzzle-flash frame, and every hit is a short or long vibration.

## How it works

```mermaid
flowchart LR
    subgraph Laptop
        P["Web player<br/>(HTML5 video)"]
        S["Node.js server<br/>HTTP + WebSocket"]
    end
    A["Android app<br/>(Kotlin, Compose)"]

    P -- "state: play / pause / seek / tick (1 s)" --> S
    S -- "profile + state (seq, sessionId)" --> A
    A -- "ping (1 s) / metrics / report" --> S
    S -- "connected phones, fired-effect reports" --> P
```

The key design choice is that the server **never sends "vibrate now" commands**. It sends the *playback state* (position, playing or paused, rate), and the phone schedules the effects itself:

- **Local playback clock.** Between state messages, which arrive about once a second, the phone extrapolates the position as `anchor + (now − anchorTime) × rate`. It uses a monotonic clock (`SystemClock.elapsedRealtime`), so the laptop and phone clocks never have to agree.
- **Latency compensation.** The phone pings the server every second and takes the median of the last 15 RTT samples. Half of that median is added to each incoming position, which accounts for the time the message spent on the network.
- **Effect scheduler.** A coroutine sleeps until the next marker (at most 20 ms at a time) and fires every event whose time has been reached.
  - Each event fires at most once.
  - An event that is more than 250 ms late is skipped, not played late.
  - Disabled categories and the global STOP switch suppress events but still mark them as handled.
- **Robust state handling.**
  - Out-of-order messages are dropped by sequence number. A new server `sessionId` resets the sequence.
  - A seek, a reconnect, or a position jump of more than 1 s re-synchronises the scheduler.
  - When the connection drops, the clock freezes and running effects stop.
  - While the film is paused, the server sends a keepalive state every 5 s.
  - The app reconnects with exponential backoff from 0.5 s to 10 s, with jitter.
- **Measurements for evaluation.** The phone reports every effect as fired, disabled or skipped, together with its estimated position and lateness. The server writes these reports, RTT samples and all state messages to CSV files in `server/logs/`.

### Protocol (JSON over WebSocket at `/ws`)

| Direction | Message | Purpose |
|---|---|---|
| client → server | `hello {role: "player" \| "phone", name}` | register |
| server → client | `welcome {sessionId, clientId, serverTime}` | identify the server instance |
| server → phone | `profile {profile}` | effect markers; pushed again whenever `profile.json` changes |
| player → server → phone | `state {seq, reason, playing, positionMs, rate, sentAt}` | playback state (`play`, `pause`, `seek`, `rate`, `tick`, `sync`, `keepalive`, …) |
| phone ↔ server | `ping {t0}` / `pong {t0, serverTime}` | RTT measurement on the phone's own clock |
| phone → server | `metrics {rttMs}`, `report {eventId, estPosMs, lateMs, status, …}` | logging and live feedback in the player |

## Repository layout

```
cinehaptic/
├── server/                 Node.js + TypeScript server and web player (laptop)
│   ├── server.ts           HTTP (static files, video with Range/206), WebSocket hub, CSV logging
│   ├── public/index.html   video player, connected phones, profile authoring buttons
│   ├── profile.json        effect markers for "Charge"
│   ├── tools/fake-phone.ts console client that prints the messages a phone would receive
│   └── logs/               CSV measurements from test runs
├── android-app/            complete Android Studio / Gradle project
│   └── app/src/
│       ├── main/…/cinehaptic/   MainActivity, MainViewModel, SyncClient, PlaybackClock,
│       │                        EffectScheduler, EffectPlayer, Protocol
│       └── test/…/EffectSchedulerTest.kt   9 unit tests for scheduling and sync edge cases
├── android/                original Kotlin source drop (same sources as android-app/app/src)
└── UPUTE.md                original setup guide for the seminar (Croatian)
```

Code comments and UI text are in Croatian.

## Getting started

### Requirements

- **Node.js 22.18 or newer.** The server runs `server.ts` directly with Node's built-in TypeScript type stripping, so there is no build step.
- **Android Studio** (or JDK 17+ and the Android SDK) to build the app.
- **An Android phone, version 8.0 (API 26) or newer**, with a vibration motor and a camera flash.
- The laptop and the phone on the **same Wi-Fi network**.

### 1. Server and player (laptop)

```bash
cd server
npm install
npm start
```

The server prints the player URL (`http://localhost:8080/`) and the LAN address the phone should connect to, for example `192.168.1.23:8080`. On Windows, allow Node.js through the firewall for **private** networks.

**Demo video.** The film is not included in this repository. Download *Charge* from [Blender Studio](https://studio.blender.org/projects/charge/) and save it as `server/public/media/demo.mp4`, or pick any file with the *Odaberi video s diska* (choose video from disk) button in the player. The markers in `profile.json` are timed for *Charge*.

To try the server without a phone, run `npm run fake-phone` in a second terminal and play the video. It prints the `state` messages a phone would receive.

### 2. Android app

Open `android-app/` in Android Studio and run it on the phone. Or use the command line:

```bash
cd android-app
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. In the app, enter the address printed by the server and tap **Spoji** (Connect). Then start the film on the laptop.

## Authoring an effect profile

Each marker in `profile.json` looks like this:

```json
{"id": "gunshot-66292", "atMs": 66292, "category": "gunshot", "effect": "flash", "durationMs": 60}
{"id": "hit-63690", "atMs": 63690, "category": "hit", "effect": "vibrate", "durationMs": 400, "intensity": 255}
```

`effect` is `vibrate` or `flash`. `intensity` (1–255) applies only to vibration. Categories can be switched on and off individually in the app.

To add markers, pause the player on a moment and click one of the authoring buttons, such as *+ Pucanj* (gunshot), *+ Udarac* (hit) or *+ Eksplozija* (explosion). This builds a ready-to-paste JSON array. When you save `profile.json`, the server reloads it automatically and pushes it to every connected phone.

## Tech stack

| | |
|---|---|
| Server | Node.js 22.18+, TypeScript (type stripping), [`ws`](https://github.com/websockets/ws) |
| Player | Plain HTML5 `<video>` + WebSocket, no framework |
| Android | Kotlin 2.4, Jetpack Compose (BOM 2026.09) + Material 3, Coroutines, OkHttp 5 WebSocket, `VibrationEffect`, `CameraManager.setTorchMode` |
| Build | Gradle 9.9 (wrapper), Android Gradle Plugin 9.5, compileSdk 37, targetSdk 36, minSdk 26 |

## Credits

- **Charge** (2022), a Blender Studio short film directed by Hjalti Hjálmarsson. See [studio.blender.org](https://studio.blender.org/projects/charge/). Blender Studio publishes its content under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The film is not redistributed here. `server/profile.json` only contains timestamps that refer to it.

## License

The source code is released under the [MIT License](LICENSE).
