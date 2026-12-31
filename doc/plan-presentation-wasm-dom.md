# プレゼンフロント Kotlin/Wasm（wasm-dom）化 計画（M26・裁定確定 2026-12-29）

立案: 2026-12-29・**裁定確定（§8 参照。DESIGN.md へ D-24〜D-26 採番済）**。**P0 実装未着手・ユーザー指示をもって着手する**。
前提調査: `doc/feasibility-kotlin-js-presentation.md`（F-KJS）。路線は **D′（自社 `~/github/wasm-dom` 土台・React 離脱）**。
注: 依頼文の「kotlinJS 化」だが wasm-dom は **Kotlin/Wasm（wasmJs ターゲット）** であり、本 plan は wasmJs で組む（js ターゲットは使わない）。

## 0. 採用する裁定（**確定・`doc/DESIGN.md` に D-24〜D-26 として記録済**）

| # | 内容 |
|---|---|
| D-24 | プレゼンフロントを Kotlin/Wasm（wasm-dom 土台）で再実装し React を退役。D-22 適合は「kotlinx-browser（公式）+ 自社土台・**npm 依存ゼロ**」で最もクリーンな経路 |
| D-25 | **ブラウザ下限 = WasmGC 対応**（Chrome 119+ / Firefox 120+ / Safari・**iOS 26+**）。非対応にはローダが静的フォールバックページを表示。**iOS 26 未満の切り捨てはユーザー受容済（2026-12-29）** |
| D-26 | 成果物コミット運用（`Resources/PresentationWeb`・SOURCE.txt 来歴）は不変。サプライチェーンは **wasm-dom 版本 exact 固定**（当面 mavenLocal・機械をまたぐ日は GitHub Packages 配給へ） |

## 1. 目的

- `Web/presentation/`（bun + vite + React 19.3.1・TS/TSX 1,893 行）を Kotlin/Wasm（wasm-dom 0.3.0）へ移し、**フロントのビルドから bun/node/npm を消す**（bun は `scripts/lt-check` の dev 計測器に残置）
- サーバ（K/N `--lt-serve`)・API・DOM 出力契約は**何も変えない**。回帰は検査台の機械ゲートとユーザー実機確認で示す
- 知見の系譜: F-KJS §4-1（D′ 評価）・§5（回帰防止方針）。wasm-dom 側の橋教訓は同リポジトリ `docs/kb-wasm-bridge.md`（B-n）

## 2. 現物（2026-12-29 実測）

- **wasm-dom v0.3.0**（ブランチ `feature/present-bridge-apis`・mavenLocal 配給済み）。追加橋の public 署名:
  - `fetchRequest(url, method, headersJson, body, keepalive): FetchedText` / `fetchBlob`（既存）
  - `localStorage: getItem/setItem/removeItem`・`isSecureContext()`・`copyFallback(text)`・`prefersLight()`・`onThemeChange(cb)`
  - SSE: `openEventSource(url)` → `SseHandle.onOpen/onNamed(name, cb(data,lastEventId))/onError/close`
  - Media: `getDisplayMedia/getUserMedia(constraintsJson)` → `attachStream/setContentHint/stopStream`
  - RTC: `createPeer(configJson)` → `addLocalStream/addRecvOnlyVideo/onIceCandidate/onConnectionStateChange/onTrack/createOffer(iceRestart)/createAnswer/setRemote/addIceCandidate/capMaxBitrate/close`（SDP・candidate は全部 String 越境）
  - Speech: `speechAvailable()` → `createSpeech(lang, continuous, interim)` → `onResult(text,isFinal)/onError/onEnd/start/stop/abort`
  - **橋は「コンパイル+型」までは済、ブラウザ実走は未実測**（wasm-dom では測れない口。→ P1 で 1 手ずつ実測）
- konpetools `Kmp/`: settings は mavenCentral のみ（**mavenLocal 追加要**）。モジュール core/bind/ui/shell。**サーバ側イベント名・DTO は core commonMain（`PresentationModels.kt`）に既存**
- 弾幕は CSS animation 駆動（rAF 不要・`animationend` 削除保険）と実測済み。`PresentationServe.contentType()` に `wasm` の mime 無し（1 行追加要）

## 3. 対象構造

```
Kmp/
  contract/     新規・純 KMP commonMain（EVT・状態 DTO の文字列/型）。:web から参照。
                :core は**据置**（侵入しない）。EVT ゴールデン一致テストでドリフト検出（§5-P2）
  web/          新規・wasmJs アプリ（`binaries.executable()` を呼ぶ唯一の実行体）
    src/wasmJsMain/  main.kt（ルーティング正規表現 1:1）・ui/{Pad,Host,Display,Mic,Urls}.kt
                     api.kt sse.kt share.kt danmaku.kt theme.kt（danmaku は commonMain でも可）
    src/commonTest/  danmaku の kotlin.test（377 行 1:1 ポート）・EVT golden
settings.gradle.kts  dependencyResolutionManagement に mavenLocal() 追加 + include(":contract", ":web")
libs.versions.toml   wasm-dom = "0.3.0"（exact）。kotlin 2.4.21 のまま（wasm-dom と一致）
Resources/PresentationWeb/
  index.html + assets/index.css + assets/konpe-web.js（glue）+ assets/konpe-web.wasm
  ※ アセット名固定（webpack output 名固定で STABLE_ASSET_NAMES 相当）。SOURCE.txt 来歴を
    「Kotlin/Wasm 産・:web・wasm-dom 0.3.0・生成コマンド」へ更新
```

サーバ側変更は**2 点だけ**: ① `contentType()` に `wasm → application/wasm` ② dev 専用 `--lt-webroot <dir>`（既定=現状不変。`PresentationRuntime.kt:63` の静的提供者差し替え口が流用できるか P0 で確認）

## 4. 手順

### P0 計測器と足場（2〜4 日）— 「網を張ってから移る」

| # | 作業 | 完了条件 |
|---|---|---|
| P0-1 | DOM 契約凍結: `check-browser.ts` 実測セレクタ（`#root`/`.host-top`/`.host-tools .btn`/`dialog.urls:modal`/`.url-row`/`.url-label`/`.url-text`/`.qr-img`/`.urls-qr-acts .btn`/`.urls-head .btn`/`.no-page`）と、Display/Pad/Mic の現 React 版 DOM 実測を `doc/web-dom-contract.md` に一覧化。**契約=クラス名・要素種別（native `<dialog>`）・テキスト一致**（fiber・属性順は契約外） | 一覧が全 browser 検査を網羅。新規セレクタ（`.danmaku-stage`・`<video>`・字幕行・フォールバックページ）込み |
| P0-2 | `check-browser.ts` 拡張: Display/Pad/Mic/不正ページの検査追加（+~40 件・推定）と**固定 sleep→条件 poll 化**（`check-harness.ts` にヘルパ） | 4 ルートにゲートあり。拡張版で**現 React 版が全緑**（移行前に網が今の実物に通ること） |
| P0-3 | サーバ 2 点変更（mime `application/wasm`・`--lt-webroot`） | `check-api` 180 が既定経路で不変緑 |
| P0-4 | `:contract`/`:web` 足場: mavenLocal + wasm-dom 0.3.0 結線。最小アプリ（`index.html`→wasm→`#root` に「hello」）を `--lt-webroot` で配信表示 | 開発シェルで `:web` ビルド緑。ブラウザで hello 表示。serve-drift OK |
| P0-5 | ベースライン記録: 現 React 版で check-api 180 / check-start 52 / browser（拡張後）/ danmaku bun テスト / check-web-artifact 全緑 + 4 ルート DOM スナップショット保存 | スナップショット一式保存 |

### P1 橋の実走スパイク（1〜2 日・**abort ゲート**）— 偽物なし・実サーバ相手

実 `--lt-serve`（+ 必要なら 2 プロセス: 司会/上映）に対して 1 手ずつ。**funnel 不変: 実 tailscale は触らない（本番 serve drift 読取はラウンド末常例どおり）**

**実行口（2026-12-29 新設）**: `bun scripts/lt-check/check-wasm-spike.ts <b|rtc>`（スパイク本体は
`Kmp/web/.../Spike.kt`・結果は `[spike]` console 行を CDP で集める。詳細実測は `doc/kb-presentation.md` §15）

- [x] B1 `fetchRequest` POST+headers+body（`/api/p/<t>/comments` 実応答 201・未知トークン 404・
  422 系・keepalive）— **b 実行 14/0 緑**
- [x] B2 SSE: 名前付きイベント受診・`lastEventId` 数値文字列・**since リプレイ成立**・
  heartbeat 受信で watchdog 不发火（45s 欠測→close/open+since の結線は橋で書けることを実証）
- [x] B3 RTC: 同一 Mac **headless Chrome 2 プロセス**で offer→recvonly→**初フレーム受信
  （videoWidth>0）→connected 後 capMaxBitrate=true→offer 差し替え再造作→2 回目の初フレーム**まで
  **rtc 実行 13/0 緑**。⚠ 実測で headless では `getDisplayMedia` が**無期限 pending**
  （`--auto-select-desktop-capture-source` でも取れる display が無い）→ 検査は fake device
  （`--use-fake-device-for-media-stream`）。**実ピッカー（auto-select 含む）は P3 実機項目**。
  別プロセス間 ICE は `--force-mdns-hide-send-address=false`（mDNS 平文化）が必須（React 実測の橋版）
- [ ] B4 Speech: Chrome で発火（webkit 接頭辞）・Safari でフォールバック経路 — **headless 不能
  （SpeechRecognition は音声実体とブラウザ権限が必要）→ P3 実機 GUI 項目**
- [x] B5 localStorage（往復+削除）/matchMedia/clipboard 能力判定 — b 実行に含め緑。
  clipboard の**書き込み実走**（trusted クリック）は React 版で実測済みの同じ経路
- [ ] B6 WasmGC 下限: iPhone 実機（iOS 26 未満）で**フォールバックページが出る**こと・対応機で
  `/p` `/m` が動くこと — **P3 実機**（フォールバックページの契約は `doc/web-dom-contract.md` §5 に先行定義済）
- [x] B7 成果物: スパイク同梱の橋全部で **wasm 91KB + js 15KB ≪ 予算 1.5MB**（P2 全画面で増えるが
  anchor 十分）。**決定的ビルド OK**（`:web:clean` からの 2 回ビルドがバイト一致・diff -r 差分ゼロ）

**abort 判定（2026-12-29）: 不退行**。B3 成立・B2 結線可。D′ 路線のまま P2 へ

### P2 Kotlin クローン（推定 2〜3 週）

移植順（低リスク→高リスク。各段で `:web` ビルド + 該当画面の契約検査）:
1. `:contract`（EVT・DTO）+ **EVT ゴールデン一致テスト**（`:web` の golden 文字列 ⇔ core `PresentationModels` の全イベント名を**core テスト側**で付き合わせ、不一致赤。core 製品コードは侵入しない）
2. `danmaku.kt` + テスト 377 行 1:1（`jvmTest`/`commonTest` で緑）→ lane/queue/上限の定数は**core 集約方針に倣い散在リテラル化しない**
3. `api.kt`/`sse.kt`/`theme.kt`（sse は B2 で確かめた形に寄せる）
4. `Pad.kt` → `Urls.kt`（native `<dialog>` は `dom/` で createElement。`showModal()` 相当は橋追加が必要か確認—無ければ P2 冒頭で wasm-dom 小追加・`dialog.showModal` は DOM メソッドなので既存 `unsafeCast` 系で足りる見込み）
5. `Mic.kt`（B4 の形）→ `Display.kt`（弾幕 DOM・`<video>`・recvonly）→ `Host.kt` 784 行（**hooks⇔signal/effect 対応表を作ってから移植**。`useState`15→signal・`useEffect`8→`effectOf`・`useRef`7→クロージャ。wasm-dom 教訓 B-8/B-9/B-10/B-12「反応の核に DOM を入れない」「後始末の口を返す」を必ず踏む）

   **P2-7 対応表（2026-12-29 作成）**：
   - `useState`（state/up/error/stale/title/detail/note/editing/urlsOpen/tab/menu/starting/sending）→ クロージャ変数 + `render()` 同期。**制御された input は「値が変わったときだけ `.value` 書き換え」**（毎回填むとキャレットが飛ぶ）
   - `useRef`（sender/capture/reattach/holding/titleInput）→ クロージャ変数・titleInput は要素保持
   - `useEffect`：E1 loadState+subscribe=マウント部 / E2 paintTheme=差分 / E3 note 再シード=`idleNote` 差分 / E4 clap ping 1 秒ループ=`afterMillis` 再利用（読むのは `holding`=指。**サーバ echo を条件にしない**・P12-12）/ E5 pagehide+blur=window 結線（teardown で外す）/ E6 グローバル Esc=恒久 1 本が最新変数を読む（urlsOpen/menu 優先）/ E7 picker `scrollIntoView`=index 変化時のみ
   - `usePicker`×2 → `topicsCursor`/`questionsCursor` + **`<ul>` 保持**（再構築すると listbox のフォーカスが飛ぶ）。行 `<li>` は都度再構築（行内ボタンは thunk で stopPropagation）
   - 保持する要素（張替え禁止）：header 枠・clap/pause/subs/theme/全消去/export ボタン（恒久結線）・tabs・note 入力・フォーム 2 入力・3 つの `<ul>`。共有ボタン群だけスロット再構築（clap ボタン前 `insertBefore` で順維持）
   - 橋の穴：`onnegotiationneeded` 無し → 司会は `startOffer()` 明示（ShareSession）・`ready`/ICE 死で `renegotiate()`。track `onended` は plate で `addEventListener("ended")`。export の blob 落しは `Blob`/`URL.createObjectURL` を plate 経由（ファイル名は React のフォールバック `lt-system.json`・header は橋で読めない）
6. DOM スナップショット照会: P0-5 ベースラインとの**差分は「契約一致が必須・完全一致は努力目標」**（reconciler 不在で完全一致は不可能なため。F-KJS §4-2 の 4-1 記述からの修正点）。差分は理由分類して契約文書へ反映

完了条件: check-api 180 / check-start 52 / browser（拡張版・Kotlin バンドルに向けて）全緑 + danmaku kotlin.test 全緑 + `--lt-webroot` での並列稼働が 10 分回し無エラー

**実施記録（2026-12-29・P2-1〜P2-4 完了・自動検査緑・実機未確認）**:

- 1 [x] `:contract`（Evt/Domain/Limits/Danmaku 純ロジック）+ core テスト側の `ContractGoldenTest`
  （EVT 同順・語彙・上限・offShare 一致）。`core test 専用依存` で付き合わせ、製品コードは不侵入
- 2 [x] `Danmaku.kt` + `DanmakuTest.kt`（`danmaku.test.ts` 377 行の 1:1 ポート・20 ケース緑）。
  定数は contract に集約（散在リテラルなし）
- 3 [x] `Api.kt`/`Sse.kt`/`Theme.kt`/`Wire.kt` + 自己検査 `#mode=core`
  （`check-wasm-spike.ts core` **13/0**: POST 201/422/404 文面・GET h/state・SSE snapshot/item・
  theme light/dark 往復 paintTheme・watchSystemTheme・isTyping・keepalive 着弾）
- 4 [x] `Pad.kt`（`check-wasm-spike.ts pad` **13/0**・契約 §2 の ★項目込み）→ `Urls.kt`
  （`#mode=urls` 足場・`check-wasm-spike.ts urls` **11/0**・契約 §4.1 の ★項目込み。
  `dialog.showModal` は橋追加不要で plate 経由で足りた。Host 結線は P2-6 で本網へ引き継ぐ）
- 5 [~] `Mic.kt` 完了（`check-wasm-spike.ts mic` **10/0**・契約 §3。on-device 拡張は plate 経由の
  ローカル再現・字幕クリア POST は window.fetch ラップ着弾で検証）。`Display.kt` 完了
  （`check-wasm-spike.ts display` **24/0**・契約 §1。弾幕 DOM エンジンは contract 純ロジック駆動・
  共有レイヤーは toc 非表示/connecting 字-caption/stop 消滅まで実 API で実証・共有は answer 側
  `ShareSession`（offer 差し替え再造作/_candidate ドレイン））
- 5b [~] `Host.kt` 完了（`check-wasm-spike.ts host` **41/0**・契約 §4。対応表どおり: useState→
  クロージャ+render・`<ul>` 保持で行だけ張替え・clap は holding（指）1 秒 ping・グローバル Esc は
  モーダル→メニュー→上映の順で取る。共有 offerer 側は `ShareSession(local=…)` +
  `startOffer()`/`renegotiate()` 明示（橋に onnegotiationneeded 無し）・cap は connected 後。
  **dialog の close が headless で飛ぶ経路/飛ばない経路が割れた**ため self-closing +
  close ハンドル返却に再設計（kb §16）。回帰: b14/core13/pad13/urls11/mic10/display24/rtc13 +
  contract/core/ui テスト + check-api 180 全緑。4 画面の移植が揃い **#root 直結の /h /d /p /m が
  全部 wasm 版で動く**状態）
- 6 [x] DOM スナップショット照会 完了（`scripts/lt-check/check-dom-diff.ts` がベースラインと wasm を
  同一正規化で構造シグネチャ照合。/d /h /m は**完全一致**、/p は `p.stale` のマウント方式差のみで
  受理（契約 §7 に分類表）。`data-sel` の実差 1 件は修正済。ベースラインは
  `scripts/lt-check/baseline-dom/` へ永続化）
- 実測の落とし穴（loader publicPath / plate 代入化け / form 内 button / assets レイアウト）は
  `doc/kb-presentation.md` §16。**wasm 成果物の静的配付は `index.html` + `assets/**` レイアウト固定**

### P3 切替裁定と実機確認

- ユーザー裁定で切替（✅=実機確認必須）。実機リスト: F-KJS §5-5-B の 10 項目（SSE 再接続/弾幕大量/WebRTC 2 画面/Mic 字幕 Chrome+Safari/clipboard/ダーク初帧/**モバイル Safari・iOS 26 未満フォールバック**/モーダル Esc/localStorage/4 画面横断 10 分）
- [x] **2026-12-29 ユーザー実機確認 OK（全項目）— P3 通過**。次は P4 本番切替

### P4 本番切替（1 日）

1. ロールバックタグ `web-wasm-cutover-<date>`
2. Kotlin 版成果物を `Resources/PresentationWeb/` へ（SOURCE.txt 来歴更新）
3. `check-web-artifact.sh` を Kotlin 版へ置換（bun 行消滅・Gradle のみ。wasm-dom 0.3.0 所在を前提条件としてヘッダに明記）
4. **`kn-release.sh` 変更ゼロ**。GUI ターミナルでリリースし `.app` 内差分が `Contents/Resources/PresentationWeb/*` のみである証明を release notes に添付。**リリース分離規則（新規）: フロント切替と同じリリースにサーバ API 変更を混ぜない**

**実施記録（2026-12-29）**:

- 1 [x] ロールバックタグ `web-wasm-cutover-2026-12-29` 作成
- 2 [x] 成果物差替: `index.html` + `assets/{web.js,styles.css,aedaf30b5f4cd3c09c99.wasm}`（React 産
  index.js/index.css を削除・.map 不同梱）。SOURCE.txt を Kotlin/Wasm 来歴（wasm-dom 0.3.0 mavenLocal
  前提・sync 手順）へ全面書換
- 3 [x] `check-web-artifact.sh` を Gradle 版へ置換（dist フラット→`assets/**` へ正規化して差分。
  再実行で「一致」実測）。bun は lt-check のみへ縮小（P5 で AGENTS/README の記述更新）
- ゲート（バンドル同梱の `PresentationWeb` 配付＝本番経路で）: check-api **180/0** / check-start **52/0** /
  audit-shell-syscalls OK / serve-drift `(funnel)` 0 件
- 4 [x] **GUI ターミナルでのリリース**（`bash scripts/kn-release.sh` → `.app` 内差分が
  `PresentationWeb/*` のみ証明 → zip を Release に upload）— **ユーザー実機作業**。
  **実施済み 2026-12-30 確認**: v0.10.1 published の添付 zip がローカル K/N 産（wasm 産
  `web.js`+`*.wasm` 同梱）と sha256 一致（`9fca9b0d…`）

### P5 棚卸し・退役（1 日）

- `Web/presentation/` を git rm（履歴・タグに残す）。AGENTS.md/README の bun 記述を「フロント再ビルドは Gradle。bun は lt-check のみ」へ更新
- DESIGN.md へ D-24〜D-26 採番反映。フロント結線の教訓は `doc/kb-presentation.md`（橋の穴は wasm-dom 側 B-n へ）
- 本 plan はクローズ後 plan-docs-cleanup で知見を移管して削除可

**P5 実施記録（2026-12-31・PR `chore/m26-p5-retire-web-presentation`）**:
`git rm -r Web/presentation`（React ソース 19 ファイル・来歴はタグ `web-wasm-cutover-2026-12-29` 以前に残す）・
.gitignore の `Web/presentation/*` 節削除・AGENTS.md 配置表に「再ビルドは Gradle `:web` のみ・React era 退役」注記・
`scripts/lt-check/baseline-dom/README.md` と `doc/web-dom-contract.md` の「現 React 版」を過去形＋来歴参照へ実態化。
D-24〜D-26 は DESIGN.md 採番済みであることを確認。bun は `scripts/lt-check` のみ残置（裁定どおり）。
残作業は本 PR マージ + ユーザー実機確認（本番バンドルで 4 画面動作）のみ。

## 5. 並列期運用（ダブルサポート）

- P0〜P3 の間 **`Web/presentation` は fix-only 凍結**。機能変更は Kotlin 側へ（逆方向は書かない）。緊急バグのみ両側同一 PR・修正後に browser 検査再走
- ロールバック: タグ/`git revert` で `Resources/PresentationWeb` を復元 → 次回リリースで旧版再同梱。前後端契約が同一なので**新旧クライアント混在可**

## 6. リスク台帳（要旨）

| # | リスク | 緩和 |
|---|---|---|
| W1 | **WasmGC 下限で客席スマホ（iOS 26 未満）が白画面** | D-25 裁定 + 検出フォールバックページ + P1-B6 実機。受容できなければ P1 で abort（F-KJS 差し戻し） |
| W2 | RTC 橋が実走で詰まる（candidate 順・Safari・cap） | P1-B3 を移植前に gate。教訓は wasm-dom `kb-wasm-bridge` へ B-n 追記 |
| W3 | mavenLocal 単機依存（別機械・CI でビルド不可） | 版本 exact + SOURCE.txt 来歴。機械をまたぐ日は wasm-dom GitHub Packages 配給（future-task 候補） |
| W4 | signal/effect 再構成漏れ（Host 784 行の副作用・後始末） | hooks 対応表先行 + 画面ごと契約検査 green 刻み + B-8〜B-12 準拠 |
| W5 | 決定的ビルドが崩れて check-web-artifact が使えない | P1-B7 で先に確認。崩れ要因（パス・ハッシュ）を潰してから P2 進入 |
| W6 | 成果物サイズ増（現 258KB→推定 0.8〜1.5MB・gzip 前・Konpetomoide 実測 816KB anchor） | P1 実測で予算確定。LAN 配信なので超過は体感実測で裁く |
| W7 | check-browser の sleep 偽陽性 | P0-2 で poll 化を先行（移行の前提条件） |
| W8 | funnel 不変違反 | 新規検査でも実 tailscale 起動禁止・ラウンド末 drift 読取継続（現行規則そのまま） |

## 7. 完了条件（全体）

1. P0〜P5 全完了 + ゲート全緑（check-api 180 / check-start 52 / browser 拡張 / kotlin.test / check-web-artifact-kt / serve-drift / audit-shell-syscalls）
2. ユーザー実機確認 OK（P3 リスト）をもって ✅。**自動テスト緑だけでは完了にしない**
3. 1 週間観測（次リリース実運用で SSE/WebRTC/字幕に異常なし）で M26 クローズ

## 8. ユーザー裁定（**確定 2026-12-29**）

1. **D-25（iOS 26 未満の切り捨て）→ 受容「切り捨てていい」**（フォールバックページは用意する）
2. D-24/D-26 の採番 → OK・**DESIGN.md に D-24〜D-26 記録済**
3. 並列期の機能凍結（推定 4〜6 週）→ OK
4. 着手ブランチ → `feature/presentation-wasm`（現 `docs/feasibility-kotlin-js-presentation` からリネームして続行）
