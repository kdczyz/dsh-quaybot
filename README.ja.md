<div align="center">

<img src="./docs/images/logo.png" alt="QuayBot Logo" width="160" />

<h1>QuayBot &amp; acdRemote</h1>

<p><strong>DeepSeek Harness（DSH）とマルチ BOT チームを、いつでもどこでも手元に。4 エージェント統合デスクトップリレー付き。</strong><br/>
AI エージェントのオーケストレーションと人機協調のためのオープンソース統合基盤：Android ネイティブクライアント <strong>QuayBot</strong> と macOS / Windows / Linux デスクトップホストクライアント <strong>acdRemote</strong>——<strong>E2EE v2/v3 ゼロトラスト暗号化リレー</strong>、<strong>DSH / Antigravity / Codex / Hermes 統合</strong>、<strong>スマホ内蔵 BOT 仮想ブラウザ（MCP）</strong>、<strong>PC 側インタラクティブ仮想スクリーン＆物理画面共有</strong>、<strong>マルチ BOT グループチャット</strong>、<strong>SSH トンネル</strong>、<strong>端末ローカル DSH</strong> を一つに統合。</p>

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
  <a href="./README.en.md">English</a> ·
  <strong>日本語</strong>
</p>

<p>
  <a href="#主なハイライト">ハイライト</a> •
  <a href="#acdremote-デスクトップコンソール">acdRemote デスクトップ</a> •
  <a href="#スマホ内蔵-bot-仮想ブラウザ">スマホ仮想ブラウザ</a> •
  <a href="#pc-側-bot-仮想スクリーン">PC 仮想スクリーン</a> •
  <a href="#マルチ-bot-通信とグループチャット">BOT グループチャット</a> •
  <a href="#remote-モジュールのエンドツーエンド暗号化戦略">Remote 暗号化戦略</a> •
  <a href="#接続方式の比較">接続方式</a> •
  <a href="#アーキテクチャ">アーキテクチャ</a> •
  <a href="#クイックスタート">クイックスタート</a>
</p>

</div>

---

> [!NOTE]
> 本プロジェクトは、ご自身が所有する、または明示的な運用許可を得た DeepSeek Harness（DSH）ホストへの接続、および端末ローカルでの自己ホスト DSH 実行のみを目的としています。

## 主なハイライト

デスクを離れた状態でモバイルブラウザから自律型 AI エージェントを管理しようとすると、バックグラウンドでの WebSocket 切断、GUI やブラウザ操作の確認・引き継ぎの難しさ、公衆網リレーに伴うプライバシーリスクが大きな壁になります。

**QuayBot** は 4 つの技術柱を軸に、セキュアで軽快なモバイル・エージェントワークステーションを実現します：

| 柱となるモジュール | 解決する課題 | 主な技術実装 |
|---|---|---|
| **スマホ内蔵 BOT 仮想ブラウザ** | PC なしのスマホ単体でも BOT に自律的な Web 調査・入力・人機リレーを行わせたい | オフスクリーン `VirtualDisplay + Chromium WebView` + 8 種の `mcp__browser__*` セマンティックツール + 同一インスタンスのゼロ遅延引き継ぎ + L1/L2 段階凍結 |
| **PC 側 BOT 仮想スクリーン** | モバイル回線からでも PC 上の BOT デスクトップを低遅延・低帯域で監視／操作したい | WebSocket 双方向多重化の `DSH1` バイナリ差分タイルストリーム + クロスプラットフォーム MicroVM（Linux / WSL2 / macOS VZ）+ 物理全画面タッチ＆`NEED_HUMAN` 引き継ぎ |
| **マルチ BOT 通信＆グループチャット** | 単一エージェントのコンテキスト過負荷を超え、専門ロールで議論・分担したい | `/botmode/api/*` チーム編成 + `auto` / `leadBotId` ルーム制御 + BOT 別モデル／承認ポリシー／複数チャットスロット + 高優先度通知・定期ルーチン・成果物送受信 |
| **Remote 暗号化戦略（E2EE v2）** | 中継サーバーを信頼せずにインターネット越しで安全かつ手軽にリモート接続したい | **E2EE v2**（ECDH P-256 + HKDF-SHA256 + AES-256-GCM + `tunnelId` 強ドメイン分離）+ ゼロ知識 PBKDF2 パスワード認証 + ブラインド中継 + PSK オンラインローテーション |
| **acdRemote デスクトップ** | 1 台の PC で複数エージェントを統合し、安全な常駐リレーを提供したい | 独立リポジトリ [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote)；**DSH / Antigravity / Codex / Hermes** 統合、仮想／物理画面共有、OS キーチェーン保管、LAN 無制限直結＆5 項目自己診断（QuayBot リリース時に自動同時ビルド＆公開） |

---

## acdRemote デスクトップコンソール

[`acdRemote`](https://github.com/kdczyz/acdRemote) は独立リポジトリとして管理される **macOS（arm64 / x64）**・**Windows（x64）**・**Linux（x64）** 向けのデスクトップログイン＆ E2EE 統合リレークライアントです。本リポジトリで新しい `v*` タグを公開するたびに、CI が `kdczyz/acdRemote` を自動取得して 3 プラットフォーム版をビルドし、QuayBot Android APK と同時に同一 Release へ公開します。1 つのアカウントでログインするだけで、**DSH Web**・**Antigravity Desktop Hub**・**Codex**・**Hermes Gateway** の 4 エージェント、内蔵 **BotScreen 仮想スクリーン**、**物理主画面共有** を単一の暗号化ノードに集約できます。

> スクリーンショット内のメールアドレス・デバイス ID・公開 URL 末尾・フィンガープリント・LAN IP・ホスト名はマスク処理済みです。

### 1. 実行概要

<div align="center">
  <img src="./docs/images/screenshots/acdremote-overview.png" alt="acdRemote 実行概要画面" width="820" />
</div>

- **単一ノード状態とワンクリックコピー**：ローカル E2EE プロキシポート、リレー接続状態、デバイスフィンガープリント、「E2EE 厳格ゼロ知識」バッジを表示し、**デバイス ID**・**公開エントリ URL**・**LAN 直結 URL** を即座にコピー可能。
- **4 エージェントの自動検出＆接続**：稼働中の **DSH Web**、**Antigravity**（Desktop Hub / ConnectRPC）、**Codex**（共有 `app-server`）、**Hermes**（Gateway / ID・パスワード認証）を既存プロセスを止めずに自動接続。
- **画面共有とリレーレーン**：**BotScreen 仮想スクリーン** と **主画面共有**（macOS ScreenCaptureKit / Windows DXGI / Linux X11、LAN 直結時はビットレート・フレームレート無制限）を同画面で管理し、フェイルオーバー・再接続回数も確認可能。

### 2. アカウントとリレー／ネットワーク＆セキュリティポリシー

<div align="center">
  <img src="./docs/images/screenshots/acdremote-account-relay.png" alt="acdRemote アカウント・リレー設定画面" width="820" />
</div>

- **OS キーチェーン暗号化保管**：クライアントバージョン（`1.2.0`）、macOS キーチェーン（`safeStorage`）暗号化状態、旧データ移行状況、ログイン項目設定を確認・管理でき、バックグラウンド自動起動やデータディレクトリ表示をワンクリックで操作可能。
- **LAN 無制限＆リレー個別上限**：ローカル E2EE ポート、LAN 直結ポート、DSH / Hermes の固定ポート・データディレクトリに加え、リレー経由のみに適用されるデスクトップ最大ビットレート（kbps）・フレームレート（fps）・ファイル転送速度上限（MB/s）・単一ファイルサイズ上限（MB、`0` で無制限）を細かく設定可能。

### 3. ログと全経路診断

<div align="center">
  <img src="./docs/images/screenshots/acdremote-logs-diagnostics.png" alt="acdRemote ログ・診断画面" width="820" />
</div>

- **5 項目セルフチェック**：右上の **「运行五项自检」** ボタンから DSH / Antigravity / Codex / Hermes / リレー疎通を一括検証。
- **リアルタイムログ端末**：ログレベル絞り込み・コピー・消去に対応。左下のアカウントカードにノード状態とログイン情報を常時表示し、macOS 画面収録権限などのトラブル切り分けが容易です。

---

## スマホ内蔵 BOT 仮想ブラウザ

**Android 端末ローカルの自己ホスト DSH** を利用する際、QuayBot は追加プロセス不要でデスクトップ版 `ScreenBridge` v4 契約と 100% 互換な仮想ブラウザ基盤（`AndroidBotScreenServer`：`127.0.0.1:<ランダムポート>` + ランダム `X-Admin-Token` のみ待受）をアプリ内に統合しています：

- **構造化セマンティックブラウザ MCP（`mcp__browser__*`）**：
  - `/mcp`（Streamable HTTP / JSON-RPC 2.0）経由でローカル DSH に自動登録され、各 BOT に **8 種類のネイティブブラウザツール** を提供します：
    - `browser_navigate`（URL 遷移・検索と読み込み完了待機）
    - `browser_snapshot`（インタラクティブ要素ツリーに安定した `e1, e2...` 参照 ID と座標・本文要約を付与し、生スクリーンショット比で**約 95% の視覚トークンを削減**）
    - `browser_click`（`ref` / CSS セレクタ / テキストによる精密クリック＋フォアグラウンドパルス可視化）
    - `browser_fill`（React / Vue の制御コンポーネントに対応した正確なクリア＆入力）
    - `browser_extract` / `browser_scroll` / `browser_tabs`（複数タブ操作・PC/モバイル UA 切替） / `browser_wait`
- **同一 WebView インスタンスのシームレス引き継ぎ（`BotInAppBrowserDialog`）**：
  - ワンタップでバックグラウンド稼働中の**同一 Chromium WebView** をアプリ内 Compose ブラウザへゼロ遅延マウントし、Cookie・ログイン状態・DOM をそのまま保持して操作可能。
  - 観戦モードではエージェントの直近クリック位置を `BotBrowserAgentPulse` で可視化し、引き継ぎ終了と同時にバックグラウンドへ即座に返却します。
- **Fail-Closed 人機リースロック**：
  - デスクトップ版準拠の `BotScreenLeaseLock`（`epoch` 世代管理＋永続化 fail-closed）により、人間による操作中（`HUMAN_TAKEOVER`）はエージェントの書き込み要求を HTTP `423` で厳格に遮断します。
- **L1 / L2 段階的自動凍結（省電力・省メモリ）**：
  - **45 秒アイドル → L1 軽凍結**：`VirtualDisplay` と `ImageReader` のメモリを解放しつつ WebView を一時停止（ミリ秒復帰）；
  - **180 秒アイドル → L2 深凍結**：タブ URL とスクロール位置を保存して WebView と Presentation を完全破棄（常駐メモリ `< 1 MB`・CPU `0%`）、次回タスク実行時に自動復元。

---

## PC 側 BOT 仮想スクリーン

リモート PC / サーバー側の `dsh-quay-bot` および `BotScreen` ゲートウェイと接続すると、スマホから各 BOT 専用の仮想デスクトップをリアルタイム監視・全画面操作できます：

- **クロスプラットフォーム仮想デスクトップ管理**：
  - Linux コンテナに加え、**Windows WSL2 MicroVM**（`win-wsl2-microvm`）および **macOS Virtualization MicroVM**（`macos-vz-microvm`）に対応。スマホからミラー遅延計測・ワンタップ環境構築・状態管理（`STOPPED` / `STARTING` / `FROZEN` / `AGENT_ACTIVE` / `NEED_HUMAN` / `HUMAN_TAKEOVER`）を行えます。
- **`DSH1` 差分タイルプロトコル＆双方向 WebSocket ストリーム**：
  - 画面下りとマウス／キーボード入力上りを単一 WebSocket で多重化（Remote 暗号化時は自動的に `E2eWebSocket` トンネル内を暗号化伝送）。
  - 独自バイナリプロトコル **`DSH1`**（`"DSH1" | headerLen | JSON header | WebP tiles`）により、隣接ダーティタイルの行結合とピクセルバッファ再利用を実施。**静止画時はエンコードゼロ・通信量ゼロ**で、低品質回線では高速ポーリングへ自動フォールバックします。
- **物理全画面タッチパッド＆カメラパンチホール回避**：
  - Activity ルート層の edge-to-edge オーバーレイにより縦横 100% 物理全画面表示を実現し、常駐 HUD ツールバーは前面カメラのノッチ／パンチホールと角丸安全領域を自動回避します。
  - 観戦時はピンチズーム・パン操作に対応し、「引き継ぎ」をタップすると画面全体が高精度タッチパッド化＋スマホのソフトキーボードから直接文字入力可能。全画面終了時は制御権を安全に自動返還します。
- **人間サポート要請（`NEED_HUMAN`）＆ゼロ平文パスワード金庫（Vault）**：
  - CAPTCHA やログイン確認などで PC 側 BOT が `NEED_HUMAN` を発行すると即座に高優先度通知を送信し、タップ一つで該当画面の操作へ移行。
  - サイト認証情報を管理する **Vault** 連携では、パスワード平文はホスト側 Vault プロセス外へ一切出ず、ホストが仮想スクリーンへ直接キー入力を合成します。

---

## マルチ BOT 通信とグループチャット

同一オリジン `/botmode/api/...` 経由で `dsh-quay-bot` プラグインと連携し（未導入時は BOT 画面から最新版をワンタップ導入可能）、単一エージェント対話を多人数チーム編成へ拡張します：

- **BOT ごとの独立した役割・モデル・会話スロット**：
  - セクション別に複数 BOT を管理し、作業ディレクトリ・カスタム指示（`instructions`）・個別モデルと推論強度（`provider / model / reasoningEffort`）・個別承認ポリシー・複数セッションスロット（`primary` / `child` / アーカイブ）を設定可能。
  - 12 フィールド同期の Compose `Canvas` ネイティブ動的アバター（3D 回転、クレイ／ぬいぐるみ質感、15 種類の表情、稼働トレース連動）を標準搭載。
- **マルチ BOT グループルーム（Room）**：
  - 目的（`purpose`）・共有作業ディレクトリ・メモを備えた複数メンバーのグループチャットを作成可能。
  - **自動協調（`auto`）** と **リーダー主導（`leadBotId`）** の 2 モードに対応し、発言中 BOT（`speakingBotIds`）や各メンバーのアバター付きログ、`needsYou` 介入フラグをリアルタイム表示。議論途中での割り込み・一時停止・停止も自在です。
- **高優先度タスク集約・定期ルーチン・成果物双方向交換**：
  - チーム全体の **ツール承認（`BOT_APPROVAL`）**、**質問（`BOT_QUESTION`）**、**画面引き継ぎ要請（`BOT_TAKEOVER`）** を専用の高優先度チャンネルへ集約通知し、対応完了後は `dedupKey` 単位で通知を自動消去。
  - BOT 単位の Cron **定期ルーチン（Routine）** およびゲートウェイ成果物パネル（インラインプレビュー、進捗通知付きダウンロード、`manifest.json` 入り ZIP 一括出力、スマホからのファイルアップロード）を備えています。

---

## Remote モジュールのエンドツーエンド暗号化戦略

インターネット越しのリモート接続（自前ゲートウェイおよび **QuayRemote** リレー）向けに、`net/` と `quayremote/` モジュールは標準 JCA のみ（外部暗号ライブラリ依存ゼロ）で **E2EE v2** を実装しています：

```mermaid
sequenceDiagram
    autonumber
    participant App as QuayBot クライアント
    participant Relay as 中継ゲートウェイ / Worker（非信頼）
    participant Host as リモート DSH ホスト

    App->>Host: GET /__dsh/handshake（中継を透過）
    Host-->>App: serverPubKey (P-256 SPKI), nonce, kid, tunnelId, proto=v2
    Note over App: 一時 ECDH P-256 鍵ペア生成<br/>共有秘密 + HMAC-SHA256 Bind Proof 計算<br/>HKDF-SHA256 で c2s / s2c 鍵を導出
    App->>Host: POST /__dsh/bind（cpk + Bind Proof：平文の鍵・パスワードは非送信）
    Host-->>App: 検証完了・16B セッション sid 発行
    Note over App,Host: 以後の全 HTTP (/__dsh/e2e) と WS (/__dsh/ws) を AES-256-GCM で暗号化
    App->>Relay: [Header(6B) | Ciphertext | GCM Tag(16B)] (AAD に tunnelId+sid+dir を拘束)
    Relay-->>Host: ブラインド転送（復号・改ざん・別トンネルへのリプレイ不可）
```

### 暗号化・認証の主要ガードレール

| レイヤー | セキュリティ機構 |
|---|---|
| **鍵交換＆前方秘匿性** | セッションごとに一時 **ECDH P-256 (`secp256r1`)** 鍵ペアを生成し、**RFC 5869 HKDF-SHA256** で上下独立した 256-bit セッション鍵（`c2sKey` / `s2cKey`）を導出。 |
| **認証付きフレーム＆リプレイ防御** | 全フレームを **AES-256-GCM**（128-bit タグ＋12B 単調連番 Nonce）で保護し、受信側に `ReplayWindow(1024)` スライディングウィンドウを実装。 |
| **v2 トンネル強ドメイン分離** | 各ホスト固有の `tunnelId` をハンドシェイク文脈（`dsh-remote/v2/bind*`）、HKDF `info`（`dsh-remote/v2/keys`）、**全フレームの AES-GCM AAD**（`tunnelId \|\| 0x00 \|\| c2s/s2c`）へ強制拘束し、トンネル間の暗号文流用を防止。 |
| **全トラフィックのブラインド中継** | `E2eHttpInterceptor` が全 HTTP RPC を `POST /__dsh/e2e` 上のストリーミング暗号化フレームへ自動変換し、`E2eWebSocket` が `/api/remote.mux` と `/gw/ws/screens/...` 仮想スクリーン通信を `wss://<gateway>/__dsh/ws` 内で完全暗号化。 |
| **3 種類のゼロ平文認証方式** | ① **PSK QR ペアリング（`#k=`）**：HMAC-SHA256 証明＋サーバーからの暗号化 `renew` フレームによる PSK オンライン自動ローテーション；<br/>② **ゼロ知識パスワード認証**：端末内で **PBKDF2-HMAC-SHA256（100,000 回反復、ソルト `dsh-e2e-pw:<tunnelId>`）** により 32B 鍵を導出して HMAC 証明のみ送信（**平文パスワードはネットワークへ一切送信しない**）；<br/>③ **QuayRemote アカウントチケット**：メール／GitHub OAuth ログインで紐付けデバイスを取得し、短命ワンタイム `ticket`（`bindKey = SHA-256(ticket)`）で自動バインド・期限切れ時の透過的再取得に対応。 |
| **端末保存データの暗号化** | ゲートウェイ登録情報、PSK、トークン、SSH 秘密鍵、キャッシュは **Android Keystore (`AES256-GCM`)** の `EncryptedFile` で暗号化保存。SSH ホスト鍵は **TOFU** ピンニング、Mermaid/KaTeX 用 WebView は 100% オフライン動作。 |

---

## その他のネイティブ機能

- **デスクトップ同等のエージェントチャット**：フォルダ分類、ピン留め、アーカイブ、暗号化キャッシュによる `0ms` 切替、推論強度（Thinking Effort）調整、コード Diff 表示、実行中の **割り込み（Interject）／キュー追加（Queue）**、`/` スラッシュコマンド。
- **端末ローカル自己ホスト DSH**：非 Root Android 上で PRoot + 分割 Ubuntu/Node バンドル（複数ミラーフォールバック＋SHA-256 検証）を実行し、任意許可で端末操作 MCP ツールも利用可能。
- **通知・ライブカプセル・自動アップデート**：フォアグラウンド接続維持（`DshKeepAliveService`）、Android 16 / ColorOS ライブカプセル対応、さらに **GitHub Releases 更新チェックモジュール**（`update/`）を内蔵し、新バージョン公開時の通知・ミラー加速ダウンロード・APK 検証・ワンタップ更新に対応。

---

## 接続方式の比較

| 接続モード | 適した環境 | 公開ポート | 通信・セキュリティ機構 |
|---|---|---|---|
| **Remote Gateway（E2EE v2）** | 外出先からのアクセス、QR 接続、QuayRemote マルチデバイス中継 | **不要** | ECDH P-256 + HKDF-SHA256 + AES-256-GCM 全暗号化＋`tunnelId` 分離；PSK 更新／ゼロ知識パスワード／アカウントチケット対応 |
| **SSH マネージドトンネル** | 自宅サーバー、NAT 配下の PC、SSH のみ開放のホスト | **不要**（SSH のみ） | JSch SSH + ローカル `127.0.0.1` 転送；`dsh web` 自動起動；TOFU ピンニング＋5 段階診断 |
| **直接ゲートウェイ（TLS / LAN）** | 社内 LAN または Caddy / Nginx リバースプロキシ | 任意 | HTTP + WebSocket（`/api/remote.mux`）＋Host Fence；起動トークンはメモリ上で Cookie 交換のみ |
| **端末ローカル DSH** | PC なしでスマホ単体完結させたい場合 | **不要**（ローカル専用） | 端末内 PRoot DSH + 内蔵 `127.0.0.1` 仮想ブラウザ MCP ゲートウェイ |

---

## アーキテクチャ

```mermaid
flowchart LR
    subgraph Android["QuayBot (Android / Jetpack Compose)"]
        UI["Compose UI\nチャット · BOT ルーム · PC 仮想画面 · 内蔵ブラウザ · 設定"]
        VM["GatewayViewModel & LiveSession\nReducer · 通知/ライブ島 · 自動更新"]
        NET["セキュア通信層\nE2eSession (E2EE v2) · E2eHttp/WS · DshMux · SSH"]
        LOCAL["端末ローカル実行層\nLocalDsh (PRoot) · AndroidBotScreen (WebView+MCP) · DeviceMCP"]
        SEC["暗号化ストレージ\nAndroid Keystore (AES256-GCM) · TOFU known_hosts"]
        UI <--> VM
        VM <--> NET
        VM <--> LOCAL
        VM <--> SEC
    end

    subgraph Transport["暗号化リンク"]
        E2EE["Remote E2EE v2 トンネル\n/__dsh/e2e · /__dsh/ws（ブラインド中継）"]
        SSH["SSH マネージドトンネル\nJSch -> 127.0.0.1 ループバック"]
    end

    subgraph Host["リモート PC / サーバー DSH ホスト"]
        DSH["dsh web\n/api/remote.mux · /api/*"]
        BOT["dsh-quay-bot プラグイン\n/botmode/api/* · ルーム · Vault · 成果物"]
        VSC["PC BotScreen ゲートウェイ\nLinux / WSL2 / macOS VM · DSH1 差分ストリーム"]
        DSH <--> BOT <--> VSC
    end

    NET --> E2EE --> DSH
    NET --> SSH --> DSH
```

<details>
<summary><strong>ソース構成とプロトコル</strong></summary>

```text
app/src/main/java/com/dsh/remote/
├── botscreen/   端末内蔵仮想ブラウザ基盤（AndroidBotScreenServer, ChromiumBotBrowserSurface,
│                AndroidBrowserMcpHandler, BotScreenLeaseLock, Dsh1TileEncoder, L1/L2 凍結制御）
├── net/         E2eCrypto（ECDH P-256 + HKDF-SHA256 + AES-256-GCM）, E2eSession, E2eHttpInterceptor,
│                E2eWebSocket, DshMux（/api/remote.mux）, DshRpc, GatewayHttpClient
├── quayremote/  QuayRemote アカウント認証、デバイス検出、チケット発行・自動更新
├── ssh/         SshSession（JSch）, SshTunnelConnector, LocalForwarder, RemoteDshBootstrap, KnownHostsStore
├── gateway/     LiveSession, ChatTranscript, BotModeClient/Models（BOT・ルーム・Vault・成果物）, SessionCache
├── localdsh/    端末ローカル DSH（PRoot エンジン、分割バンドルミラー＋SHA-256、LocalDshService）
├── device/      非 Root 端末操作 MCP ブリッジ（ユーザー補助・通知読取・システムツール）
├── download/    成果物ダウンロードキュー、速度/ETA 算出、SAF 保存先設定
├── notify/      DshKeepAliveService、DshNotificationManager（段階別通知チャンネル）
├── island/      Android 16 / ColorOS ライブカプセル管理
├── update/      GitHub Releases 更新チェッカー、ミラー APK ダウンロード＆インストーラー起動
├── store/       SecureGatewayStore（Android Keystore + EncryptedFile）
└── ui/          GatewayViewModel、Compose 各画面
```

</details>

---

## クイックスタート

### リリース版の直接インストール

[GitHub Releases](https://github.com/kdczyz/dsh-quaybot/releases) から各プラットフォーム向けパッケージをダウンロードできます（`v*` リリース時に Android とデスクトップ版を同時生成）：

- **Android クライアント**：`QuayBot-<ver>.apk`（難読化なし・単一パッケージ、アプリ内自動更新対応）および `QuayBot-<ver>.apk.sha256`。
- **acdRemote デスクトップ（独立リポジトリ [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote) より自動ビルド）**：
  - **macOS（arm64 / x64）**：`acdRemote-<ver>-mac-<arch>.dmg` / `.zip`（ad-hoc 署名版で起動警告が出る場合は `xattr -cr /Applications/acdRemote.app` を実行）；
  - **Windows（x64）**：`acdRemote-<ver>-win-x64-setup.exe`（インストーラー） / `-portable.exe`（ポータブル版）；
  - **Linux（x64）**：`acdRemote-<ver>-linux-x86_64.AppImage` / `amd64.deb`；
  - **チェックサム**：`SHA256SUMS-acdRemote.txt`。
- **スマホ端末ローカル DSH 事前ビルドパッケージ（独立リポジトリ [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone)）**：本リポジトリは QuayBot と acdRemote のみをビルドします。端末ローカル DSH の階層パッケージは [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone) で定期ビルド・配信され、ローリングマニフェストは [`https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json`](https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json) です。

### acdRemote のソース実行・ビルド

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

詳細は [`kdczyz/acdRemote` README](https://github.com/kdczyz/acdRemote#readme) を参照してください。

### Android のソースからのビルド

- **環境要件**：JDK 17+（CI は JDK 21）、Android SDK 34（`minSdk 26` / Android 8.0+）、内蔵 Gradle Wrapper。

```bash
git clone https://github.com/kdczyz/dsh-quaybot.git
cd dsh-quaybot
echo "sdk.dir=$HOME/android-sdk" > local.properties

# ユニットテスト実行
./gradlew :app:testDebugUnitTest

# 統一リリース APK をビルド -> dist/QuayBot-1.1.8.apk
./gradlew :app:assembleRelease
```

独自キーストアで署名する場合は、リポジトリ直下に `keystore.properties`（`.gitignore` 済）を作成してください：

```properties
storeFile=/absolute/path/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

> [!NOTE]
> リモートホスト用のセットアップスクリプト、`systemd` / `launchd` ユニット、`Caddyfile` テンプレートは [`server/`](./server/) に収録しています。

---

## 技術スタック

- **言語・UI**：Kotlin `2.0.20`、Jetpack Compose（BOM `2024.09.02`）、Material 3
- **通信・暗号・SSH**：OkHttp `4.12.0`（HTTP + WebSocket）、標準 JCA（ECDH P-256 / HKDF-SHA256 / AES-256-GCM / PBKDF2）、JSch `0.2.17`
- **非同期・シリアライズ**：Kotlinx Coroutines `1.8.1`、Kotlinx Serialization JSON `1.7.2`
- **ストレージ・QR**：AndroidX Security Crypto（`EncryptedFile` / Android Keystore）、ZXing Core + CameraX

---

## ドキュメント

- [ビルド＆デプロイガイド](./docs/BUILD.md)
- [作業ステップ表示レベル](./docs/CHAT-TRANSCRIPT-DISPLAY.md)
- [ダーク／ライトテーマ設計](./docs/THEME-DARK-MODE.md)
- [Bot アバターモジュール](./docs/BOT-AVATAR.md)
- [実機トラブルシューティング記録](./docs/DELIVERY.md)
- [セッションメニュー API マッピング](./docs/SESSION-MENU-API-MAPPING.md) / [設定 API マッピング](./docs/SETTINGS-API-MAPPING.md)
- [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote) — 独立リポジトリ：3 プラットフォーム対応デスクトップ統合リレークライアント（リリース時に本リポジトリの CI で自動同時ビルド＆公開）
- [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone) — 独立リポジトリ：端末ローカル DSH 事前ビルド階層パッケージの定期ビルド・配信（ローリングタグ `local-dsh-latest`）
- [`server/`](./server/) — リモートホスト構築スクリプト、`launchd` / `systemd` ユニット、`Caddyfile`

---

## コントリビューション＆ライセンス

Issue や Pull Request を歓迎します。PR 作成前に `./gradlew :app:testDebugUnitTest` の全パスをご確認のうえ、不具合報告時は DSH バージョンと接続方式を添えてください。

本プロジェクトは **MIT License** の下で公開されています（詳細は [LICENSE](./LICENSE)）。
