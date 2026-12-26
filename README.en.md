<div align="center">

<img src="./docs/images/logo.png" alt="QuayBot Logo" width="160" />

<h1>QuayBot &amp; acdRemote</h1>

<p><strong>Carry your DeepSeek Harness (DSH) and multi-BOT team everywhere, with a unified desktop host relay across all four agents.</strong><br/>
An open-source cross-platform suite pairing the native Android client <strong>QuayBot</strong> with the macOS / Windows / Linux desktop host client <strong>acdRemote</strong>—combining <strong>E2EE v2/v3 zero-trust relays</strong>, <strong>DSH / Antigravity / Codex / Hermes aggregation</strong>, an <strong>on-device BOT virtual browser (MCP)</strong>, <strong>interactive PC BOT virtual screens &amp; host-screen sharing</strong>, <strong>multi-BOT group chat orchestration</strong>, <strong>zero-exposure SSH tunnels</strong>, and <strong>local self-hosted DSH</strong>.</p>

<p>
  <a href="https://github.com/kdczyz/dsh-quaybot/releases"><img src="https://img.shields.io/badge/QuayBot-1.1.8-2563EB?style=flat-square" alt="QuayBot Version" /></a>
  <a href="https://github.com/kdczyz/dsh-quaybot/releases"><img src="https://img.shields.io/badge/acdRemote-1.2.0-0D9488?style=flat-square" alt="acdRemote Version" /></a>
  <img src="https://img.shields.io/badge/platform-Android%20%7C%20macOS%20%7C%20Windows%20%7C%20Linux-3DDC84?style=flat-square" alt="Platform" />
  <img src="https://img.shields.io/badge/Kotlin-2.0.20-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/E2EE-v2%2Fv3%20AES--256--GCM-0EA5E9?style=flat-square" alt="E2EE v2/v3" />
  <a href="./LICENSE"><img src="https://img.shields.io/badge/license-MIT-10B981?style=flat-square" alt="License" /></a>
</p>

<p>
  <a href="./README.md">简体中文</a> ·
  <strong>English</strong> ·
  <a href="./README.ja.md">日本語</a>
</p>

<p>
  <a href="#core-highlights">Highlights</a> •
  <a href="#acdremote-desktop-console">acdRemote Desktop</a> •
  <a href="#on-device-mobile-bot-virtual-browser">Mobile Virtual Browser</a> •
  <a href="#pc-bot-virtual-screen">PC Virtual Screen</a> •
  <a href="#multi-bot-communication--group-chat">BOT Group Chat</a> •
  <a href="#remote-end-to-end-encryption-strategy">Remote E2EE</a> •
  <a href="#connection-modes">Connections</a> •
  <a href="#architecture">Architecture</a> •
  <a href="#getting-started">Getting Started</a>
</p>

</div>

---

> [!NOTE]
> QuayBot is designed exclusively for connecting to DeepSeek Harness (DSH) hosts that you own or are explicitly authorized to operate, or running a self-hosted local DSH instance on your Android device.

## Core Highlights

Managing autonomous AI agents from a mobile browser breaks down quickly once you leave your desk: WebSockets drop in the background, GUI/browser tasks are painful to observe or take over, and public relays raise serious privacy concerns.

**QuayBot** brings a native, security-first control plane to Android around four core engineering pillars:

| Pillar | Problem Solved | Key Implementation |
|---|---|---|
| **Mobile BOT Virtual Browser** | Let bots browse, research, and fill forms directly on your phone without a PC | Offscreen `VirtualDisplay + Chromium WebView` + 8 `mcp__browser__*` semantic tools + zero-latency same-instance foreground takeover + L1/L2 tiered freezing |
| **PC BOT Virtual Screen** | Watch and take over remote PC bot desktops smoothly over mobile networks | `DSH1` binary incremental tile stream over multiplexed WebSocket + cross-platform MicroVMs (Linux / WSL2 / macOS VZ) + edge-to-edge touch & `NEED_HUMAN` takeover |
| **Multi-BOT Group Chat** | Scale beyond a single overloaded agent with specialized team roles | `/botmode/api/*` orchestration + `auto` / `leadBotId` room scheduling + per-bot models/policies/chat slots + high-priority approvals, questions, routines & artifacts |
| **Remote E2EE Strategy** | Relay traffic across the internet without trusting the relay server | **E2EE v2** (ECDH P-256 + HKDF-SHA256 + AES-256-GCM + `tunnelId` domain separation) + zero-knowledge PBKDF2 password auth + blind relay + online PSK rotation |
| **acdRemote Desktop** | Host multiple local agents behind one secure cross-platform tray client | Independent repo [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote); aggregates **DSH / Antigravity / Codex / Hermes**, embedded BotScreen & host-screen sharing, Keychain vault, unlimited LAN direct, and 5-item diagnostics; automatically built & released with every QuayBot release |

---

## acdRemote Desktop Console

[`acdRemote`](https://github.com/kdczyz/acdRemote) is maintained in its own repository as the desktop login and E2EE relay host client for **macOS (arm64 / x64)**, **Windows (x64)**, and **Linux (x64)**. Every `v*` release tag pushed to this repository automatically checks out `kdczyz/acdRemote`, builds all three desktop platforms, and publishes them alongside the QuayBot Android APK in the same GitHub Release. Sign in once to expose **DSH Web**, **Antigravity Desktop Hub**, **Codex**, **Hermes Gateway**, embedded **BotScreen virtual desktops**, and **physical host-screen sharing** through a single encrypted node.

> Screenshots below redact personal email, device ID, public tunnel suffix, fingerprint, LAN IP, and hostname.

### 1. Overview

<div align="center">
  <img src="./docs/images/screenshots/acdremote-overview.png" alt="acdRemote Overview UI" width="820" />
</div>

- **Node Status & Quick Copy**: Shows the local E2EE proxy port, single-node relay status, device fingerprint, and strict zero-knowledge E2EE badge, with one-click copy for **Device ID**, **Public URL**, and **LAN Direct** endpoint.
- **Four-Agent Auto Discovery**: Live cards for **DSH Web**, **Antigravity** (Desktop Hub / ConnectRPC), **Codex** (shared `app-server` daemon), and **Hermes** (Gateway with username/password auth) without killing or restarting existing processes.
- **Screens & Relay Lanes**: Manages embedded **BotScreen** virtual desktops and **Host Screen Sharing** (macOS ScreenCaptureKit / Windows DXGI / Linux X11, unlimited bitrate & fps over LAN, one-click toggle), plus failover and reconnect counters.

### 2. Account & Relay / Network & Security Policy

<div align="center">
  <img src="./docs/images/screenshots/acdremote-account-relay.png" alt="acdRemote Account and Relay Policy UI" width="820" />
</div>

- **Client & Keychain Vault**: Displays client version (`1.2.0`), OS secure-storage state (macOS Keychain encrypted vault via `safeStorage`), legacy migration status, and launch-at-login toggle with quick links to the data directory and system login items.
- **Unlimited LAN & Independent Relay Caps**: Configure local E2EE proxy port, LAN direct port, optional DSH/Hermes ports and data paths, and relay-only caps for desktop bitrate (kbps), fps, file transfer speed (MB/s), and single-file size (MB, `0` = unlimited). **LAN direct traffic is never throttled or size-capped.**

### 3. Logs & Full-Link Diagnostics

<div align="center">
  <img src="./docs/images/screenshots/acdremote-logs-diagnostics.png" alt="acdRemote Logs and Diagnostics UI" width="820" />
</div>

- **5-Item Self-Check**: Click **Run Self-Check** to verify DSH, Antigravity, Codex, Hermes, and relay connectivity in one pass.
- **Live Log Terminal**: Filter by severity, copy, or clear logs in real time; the bottom-left dock summarizes node health and the signed-in account for fast troubleshooting (e.g. macOS Screen Recording permissions).

---

## On-Device Mobile BOT Virtual Browser

When running **local self-hosted DSH** on Android, QuayBot embeds a zero-extra-process browser engine (`AndroidBotScreenServer`, bound strictly to `127.0.0.1:<ephemeral-port>` with a random `X-Admin-Token`) that is 100% compatible with the desktop `ScreenBridge` v4 contract:

- **Semantic Browser MCP (`mcp__browser__*`)**:
  - Exposed over Streamable HTTP JSON-RPC 2.0 at `/mcp` and auto-registered into local DSH, giving every bot **8 structured browser tools**:
    - `browser_navigate` (navigate or search and wait for page readiness)
    - `browser_snapshot` (extract interactive DOM tree with stable `e1, e2...` refs, coordinates, and text summary—**saving ~95% visual tokens** compared to raw screenshots)
    - `browser_click` (click by `ref`, CSS selector, or text with live foreground pulse feedback)
    - `browser_fill` (precise clear-and-type compatible with React/Vue controlled inputs)
    - `browser_extract` / `browser_scroll` / `browser_tabs` (multi-tab management, navigation, PC/mobile UA toggle) / `browser_wait`
- **Zero-Latency Same-Instance Takeover (`BotInAppBrowserDialog`)**:
  - Tap to attach the **exact same live Chromium WebView** from the background offscreen container into QuayBot's native Compose browser UI—preserving cookies, login sessions, and live DOM state with zero reload.
  - Spectator mode visualizes the agent's latest click via `BotBrowserAgentPulse`; exiting takeover seamlessly hands the WebView back to the background worker.
- **Fail-Closed Lease Lock**:
  - Mirrors desktop `BotScreenLeaseLock` (`epoch` versioning + persisted fail-closed state). During `HUMAN_TAKEOVER`, all agent mutations are strictly rejected with HTTP `423` so human and agent inputs never collide.
- **L1 / L2 Tiered Auto-Freeze**:
  - **L1 Light Freeze (45s idle)**: releases `VirtualDisplay` / `ImageReader` surfaces and pauses the WebView for instant wake-up;
  - **L2 Deep Freeze (180s idle)**: snapshots tabs, URLs, and scroll state before tearing down WebView & Presentation (`< 1 MB` RAM, `0%` CPU), restoring automatically on next use.

---

## PC BOT Virtual Screen

When connected to a remote workstation or server running `dsh-quay-bot` and `BotScreen`, QuayBot turns your phone into a low-latency remote desktop console for each bot:

- **Cross-Platform Managed Virtual Desktops**:
  - Supports Linux containers, **Windows WSL2 MicroVM** (`win-wsl2-microvm`), and **macOS Virtualization MicroVM** (`macos-vz-microvm`) with mirror latency probing, one-tap provisioning, and full lifecycle states (`STOPPED` / `STARTING` / `FROZEN` / `AGENT_ACTIVE` / `NEED_HUMAN` / `HUMAN_TAKEOVER`).
- **`DSH1` Incremental Tile Streaming (Bidirectional WebSocket)**:
  - Video frames downstream and pointer/keyboard inputs upstream share a single WebSocket (automatically wrapped inside `E2eWebSocket` when using Remote E2EE).
  - The custom **`DSH1`** binary protocol (`"DSH1" | headerLen | JSON header | WebP tiles`) merges adjacent dirty tiles by row span and reuses pixel buffers—producing **zero encoding and zero traffic on static screens**, with automatic fallback to fast polling under degraded networks.
- **Physical Fullscreen Touchpad & Cutout-Safe HUD**:
  - Rendered on a root-level edge-to-edge overlay across portrait and landscape with automatic camera-cutout and rounded-corner inset avoidance.
  - Pinch-to-zoom and pan while spectating; tap **Take Over** to turn the entire screen into a responsive touchpad with direct soft-keyboard text injection. Exiting fullscreen automatically returns control to the agent.
- **Human Assistance (`NEED_HUMAN`) & Zero-Plaintext Vault**:
  - Bots requesting CAPTCHA solving, login, or manual confirmation trigger high-priority push notifications that jump straight into the corresponding virtual screen.
  - Integrated site **Vault** management & audit logs keep password plaintext strictly inside the host Vault process—the phone only manages accounts/login methods while the host synthesizes keystrokes directly into the screen.

---

## Multi-BOT Communication & Group Chat

Via the same-origin `/botmode/api/...` channel (with one-tap installation of `dsh-quay-bot` if missing), QuayBot scales from single-agent chat to orchestrated multi-bot teams:

- **Per-BOT Identity & Configuration**:
  - Organize bots by sections with isolated working directories, custom role `instructions`, independent `provider / model / reasoningEffort` bindings, individual approval policies, multi-slot sessions (`primary` + `child` + archives), and 12-field synced native Compose `Canvas` avatars (3D rotation, clay/plush materials, 15 procedural expressions, live trajectory states).
- **Multi-BOT Group Rooms**:
  - Create multi-member collaboration rooms with shared `purpose`, `workDir`, and notes;
  - Supports **`auto`** collaborative handoff and **`leadBotId`** lead-coordinated orchestration, showing active speakers (`speakingBotIds`), per-bot avatars, live room status, and `needsYou` indicators, with instant pause, stop, or live steering.
- **Pending Action Hub, Routines & Artifact Exchange**:
  - Aggregates team-wide **tool approvals (`BOT_APPROVAL`)**, **bot questions (`BOT_QUESTION`)**, and **screen takeover requests (`BOT_TAKEOVER`)** on a dedicated high-priority notification channel, clearing resolved alerts automatically by `dedupKey`.
  - Includes per-bot Cron **Routines** and bidirectional **Artifact Exchange** (inline Markdown/code/image preview, streamed download with notification progress, multi-file ZIP export with `manifest.json`, and direct mobile file upload to bots).

---

## Remote End-to-End Encryption Strategy

For cross-network and internet relay deployments (both self-hosted gateways and **QuayRemote**), QuayBot's `net/` and `quayremote/` modules implement **E2EE v2** using standard JCA primitives with zero third-party crypto dependencies (byte-for-byte compatible with the gateway):

```mermaid
sequenceDiagram
    autonumber
    participant App as QuayBot Client
    participant Relay as Relay / Worker (Untrusted)
    participant Host as Remote DSH Host

    App->>Host: GET /__dsh/handshake (pass-through)
    Host-->>App: serverPubKey (P-256 SPKI), nonce, kid, tunnelId, proto=v2
    Note over App: Generate ephemeral ECDH P-256 keypair<br/>Compute shared secret + HMAC-SHA256 Bind Proof<br/>Derive c2s & s2c keys via HKDF-SHA256
    App->>Host: POST /__dsh/bind (cpk + Bind Proof; secrets never leave device in plaintext)
    Host-->>App: Verify & issue 16B session sid
    Note over App,Host: All HTTP (/__dsh/e2e) & WS (/__dsh/ws) frames sealed with AES-256-GCM
    App->>Relay: [Header(6B) | Ciphertext | GCM Tag(16B)] (AAD binds tunnelId + sid + dir)
    Relay-->>Host: Blind forwarding (cannot inspect, tamper, or replay across tunnels)
```

### Cryptographic Controls

| Layer | Security Mechanism |
|---|---|
| **Key Exchange & Forward Secrecy** | Ephemeral **ECDH P-256 (`secp256r1`)** per session + **RFC 5869 HKDF-SHA256** deriving separate 256-bit `c2sKey` and `s2cKey`. |
| **Authenticated Frames & Anti-Replay** | **AES-256-GCM** (128-bit tag + 12-byte monotonic sequence nonce) paired with a receiver-side `ReplayWindow(1024)` sliding window. |
| **v2 Tunnel Domain Separation** | Each host's unique `tunnelId` is bound into the handshake context (`dsh-remote/v2/bind*`), HKDF `info` (`dsh-remote/v2/keys`), and **every frame's AES-GCM AAD** (`tunnelId \|\| 0x00 \|\| c2s/s2c`), cryptographically isolating every tunnel. |
| **Full-Traffic Blind Relay** | `E2eHttpInterceptor` seals all HTTP RPCs into length-prefixed frames over `POST /__dsh/e2e` with streaming decryption; `E2eWebSocket` tunnels both `/api/remote.mux` and `/gw/ws/screens/...` over `wss://<gateway>/__dsh/ws`. |
| **Three Zero-Plaintext Auth Modes** | ① **PSK QR Pairing (`#k=`)**: HMAC-SHA256 bind proof with seamless online `renew` PSK rotation persisted encrypted;<br/>② **Zero-Knowledge Password**: local **PBKDF2-HMAC-SHA256 (100,000 iterations, salt `dsh-e2e-pw:<tunnelId>`)** derives a 32-byte key before computing the HMAC proof—**plaintext passwords never touch the network**;<br/>③ **QuayRemote Account Ticket**: email/GitHub OAuth login discovers bound devices and authenticates via short-lived one-time tickets (`bindKey = SHA-256(ticket)`) with automatic renewal on expiration or HTTP 401. |
| **Encryption at Rest** | Gateway registry, PSKs, tokens, SSH private keys, and local caches are encrypted via **Android Keystore (`AES256-GCM`)** `EncryptedFile`. SSH host keys use **TOFU** pinning; bundled Mermaid/KaTeX WebViews run 100% offline. |

---

## Additional Native Capabilities

- **Desktop-Parity Agent Chat**: Folders, pinning, archiving, `0ms` encrypted cache switching, adjustable Thinking Effort, code diffs, live **Interject / Queue** steering, slash commands (`/`), and Skill overlays.
- **Self-Hosted Local DSH**: Runs DSH on non-root Android via PRoot + layered Ubuntu/Node bundles (multi-mirror fallback + SHA-256 verification) with optional opt-in device-control MCP tools.
- **Notifications, Live Capsule & Auto-Updates**: Foreground keep-alive service (`DshKeepAliveService`), Android 16 / ColorOS live capsule support, and built-in **GitHub Releases update checker** (`update/`) with update notifications, mirrored APK download, ZIP/SHA-256 verification, and one-tap installer launch.

---

## Connection Modes

| Mode | Best For | Public Port? | Transport & Security |
|---|---|---|---|
| **Remote Gateway (E2EE v2)** | Internet access, QR pairing, QuayRemote multi-device relay | **No** | ECDH P-256 + HKDF-SHA256 + AES-256-GCM full-traffic framing + `tunnelId` isolation; PSK rotation / zero-knowledge password / account ticket |
| **SSH Managed Tunnel** | Home servers, NAT workstations, SSH-only hosts | **No** (SSH only) | JSch SSH + local `127.0.0.1` forwarding; auto-bootstraps `dsh web`; TOFU host-key pinning + 5-leg diagnostics |
| **Direct Gateway (TLS / LAN)** | Internal networks or Caddy / Nginx TLS reverse proxies | Optional | Direct HTTP + WebSocket (`/api/remote.mux`) + Host Fence; launch token exchanged in memory for cookie |
| **Local Self-Hosted DSH** | Standalone mobile usage with no PC required | **No** (loopback only) | On-device PRoot DSH + built-in `127.0.0.1` virtual browser MCP gateway |

---

## Architecture

```mermaid
flowchart LR
    subgraph Android["QuayBot (Android / Jetpack Compose)"]
        UI["Compose UI\nChat · BOT Rooms · PC Screen · In-App Browser · Settings"]
        VM["GatewayViewModel & LiveSession\nReducer · Notifications/Island · App Updater"]
        NET["Secure Transport\nE2eSession (E2EE v2) · E2eHttp/WS · DshMux · SSH"]
        LOCAL["On-Device Runtime\nLocalDsh (PRoot) · AndroidBotScreen (WebView+MCP) · DeviceMCP"]
        SEC["Secure Storage\nAndroid Keystore (AES256-GCM) · TOFU known_hosts"]
        UI <--> VM
        VM <--> NET
        VM <--> LOCAL
        VM <--> SEC
    end

    subgraph Transport["Encrypted Links"]
        E2EE["Remote E2EE v2 Tunnel\n/__dsh/e2e · /__dsh/ws (Blind Relay)"]
        SSH["SSH Managed Tunnel\nJSch -> 127.0.0.1 Loopback"]
    end

    subgraph Host["Remote PC / Server DSH Host"]
        DSH["dsh web\n/api/remote.mux · /api/*"]
        BOT["dsh-quay-bot Plugin\n/botmode/api/* · Rooms · Vault · Artifacts"]
        VSC["PC BotScreen Gateway\nLinux / WSL2 / macOS VM · DSH1 Tile Stream"]
        DSH <--> BOT <--> VSC
    end

    NET --> E2EE --> DSH
    NET --> SSH --> DSH
```

<details>
<summary><strong>Source Layout & Protocols</strong></summary>

```text
app/src/main/java/com/dsh/remote/
├── botscreen/   On-device virtual browser gateway (AndroidBotScreenServer, ChromiumBotBrowserSurface,
│                AndroidBrowserMcpHandler, BotScreenLeaseLock, Dsh1TileEncoder, L1/L2 freeze scheduler)
├── net/         E2eCrypto (ECDH P-256 + HKDF-SHA256 + AES-256-GCM), E2eSession, E2eHttpInterceptor,
│                E2eWebSocket, DshMux (/api/remote.mux), DshRpc, GatewayHttpClient
├── quayremote/  QuayRemote account login, device discovery, and ticket issuance/auto-refresh
├── ssh/         SshSession (JSch), SshTunnelConnector, LocalForwarder, RemoteDshBootstrap, KnownHostsStore
├── gateway/     LiveSession, ChatTranscript, BotModeClient/Models (bots, rooms, vault, artifacts), SessionCache
├── localdsh/    Local self-hosted DSH (PRoot engine, layered bundle mirrors + SHA-256, LocalDshService)
├── device/      Non-root Android device-control MCP bridge (Accessibility, NotificationListener, system tools)
├── download/    Artifact download queue, speed/ETA estimator, SAF storage, local open
├── notify/      DshKeepAliveService, DshNotificationManager (tiered channels)
├── island/      Android 16 / ColorOS Live Capsule publisher & arbiter
├── update/      GitHub Releases update checker, mirrored APK downloader, and installer launcher
├── store/       SecureGatewayStore (Android Keystore + EncryptedFile)
└── ui/          GatewayViewModel and Compose screens
```

</details>

---

## Getting Started

### Download Prebuilt Releases

Download installers from [GitHub Releases](https://github.com/kdczyz/dsh-quaybot/releases) (every `v*` release automatically builds and bundles both Android and desktop installers):

- **Android App**: `QuayBot-<ver>.apk` (unobfuscated unified build with built-in update checks) and `QuayBot-<ver>.apk.sha256`.
- **acdRemote Desktop (built from [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote))**:
  - **macOS (arm64 / x64)**: `acdRemote-<ver>-mac-<arch>.dmg` / `.zip` (for ad-hoc local builds, run `xattr -cr /Applications/acdRemote.app` before first launch if Gatekeeper warns);
  - **Windows (x64)**: `acdRemote-<ver>-win-x64-setup.exe` (installer) / `-portable.exe` (portable);
  - **Linux (x64)**: `acdRemote-<ver>-linux-x86_64.AppImage` / `amd64.deb`;
  - **Checksums**: `SHA256SUMS-acdRemote.txt`.
- **On-device Local DSH Prebuilt Bundle ([`kdczyz/dshphone`](https://github.com/kdczyz/dshphone))**: This repository only builds QuayBot and acdRemote. Layered local-DSH bundles are built and published on schedule in [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone) with the rolling manifest at [`https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json`](https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json).

### Run & Build acdRemote from Source

```bash
git clone https://github.com/kdczyz/acdRemote.git
cd acdRemote
npm install
npm test
npm run electron
npm run desktop:build:mac:local
npm run desktop:build:win
npm run desktop:build:linux
```

See the [`kdczyz/acdRemote` README](https://github.com/kdczyz/acdRemote#readme) for full details.

### Build Android from Source

- **Requirements**: JDK 17+ (JDK 21 in CI), Android SDK 34 (`minSdk 26` / Android 8.0+), bundled Gradle Wrapper.

```bash
git clone https://github.com/kdczyz/dsh-quaybot.git
cd dsh-quaybot
echo "sdk.dir=$HOME/android-sdk" > local.properties

# Run unit tests
./gradlew :app:testDebugUnitTest

# Build unified release APK -> dist/QuayBot-1.1.8.apk
./gradlew :app:assembleRelease
```

To sign with your own release keystore, create `keystore.properties` (gitignored) at the repo root:

```properties
storeFile=/absolute/path/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

> [!NOTE]
> Ready-to-use remote host setup scripts, `systemd` / `launchd` units, and `Caddyfile` templates live in [`server/`](./server/).

---

## Tech Stack

- **Language & UI**: Kotlin `2.0.20`, Jetpack Compose (BOM `2024.09.02`), Material 3
- **Networking, Crypto & SSH**: OkHttp `4.12.0` (HTTP + WebSocket), standard JCA (ECDH P-256 / HKDF-SHA256 / AES-256-GCM / PBKDF2), JSch `0.2.17`
- **Concurrency & Serialization**: Kotlinx Coroutines `1.8.1`, Kotlinx Serialization JSON `1.7.2`
- **Security & QR**: AndroidX Security Crypto (`EncryptedFile` / Android Keystore), ZXing Core + CameraX

---

## Documentation

- [Build & Deployment Guide](./docs/BUILD.md)
- [Chat Transcript Display Modes](./docs/CHAT-TRANSCRIPT-DISPLAY.md)
- [Dark & Light Theme Architecture](./docs/THEME-DARK-MODE.md)
- [Bot Avatar Module](./docs/BOT-AVATAR.md)
- [Delivery & Troubleshooting Notes](./docs/DELIVERY.md)
- [Session Menu API Mapping](./docs/SESSION-MENU-API-MAPPING.md) / [Settings API Mapping](./docs/SETTINGS-API-MAPPING.md)
- [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote) — Independent repo: cross-platform desktop relay host client (automatically built and published alongside every QuayBot release)
- [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone) — Independent repo: scheduled builds and releases for on-device local DSH prebuilt bundles (rolling tag `local-dsh-latest`)
- [`server/`](./server/) — Remote host bootstrap scripts, `launchd` / `systemd` units, and `Caddyfile`

---

## Contributing & License

Issues and Pull Requests are welcome! Please run `./gradlew :app:testDebugUnitTest` before opening a PR and include your DSH version and connection mode when reporting bugs.

Released under the **MIT License** — see [LICENSE](./LICENSE).
