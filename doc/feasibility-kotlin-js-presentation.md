# プレゼンフロント bun+React → Kotlin/JS 置換 実現可能性調査（F-KJS・2026-12-29）

調査のみ。実装未着手。司会=ライブラリ可用性と wasm-dom 案の試算、別エージェント=回帰リスクを発生させない移行方針の設計（§5 はその設計案ドラフト）。
判断が確定したら `doc/DESIGN.md` に `D-*` で採番し、実装着手前に `doc/plan-*.md` を起こす。

## 1. 目的

アプリ本体は Swift→Kotlin/Native 化済み（M22）。残る bun/TypeScript はプレゼンフロント `Web/presentation/` と dev 検査台。
「bun→Kotlin/JS で技術スタックを Kotlin に統一できるか」「React が Kotlin/JS で持たない場合の最悪案の試算」を調べる。

## 2. 現状インベントリ（bun 使用箇所の実測）

| 対象 | 実体 | 実測 |
|---|---|---|
| `Web/presentation/src` | React 19.3.1 + react-dom + Vite 8.4.5 + @vitejs/plugin-react 6.3.1 | TS/TSX 1,893 行 + `styles.css` 1,243 行。ライブラリ依存は実質 **React 1 個だけ**（router・状態管理・UIKit・CSS-in-JS なし。ルーティングは `main.tsx:18` の正規表現手書き） |
| 画面 | `Host.tsx` 784（司会・useState 15/useRef 7/useEffect 8）/ `Display.tsx` 325（上映・弾幕 DOM+WebRTC recvonly）/ `Mic.tsx` 246（getUserMedia+webkitSpeechRecognition）/ `Pad.tsx` 170 / `UrlsModal.tsx` 230 / `main.tsx` 49 | React の使い方は素朴（useState/useEffect/useRef/useCallback + className のみ） |
| ブラウザ API | `api.ts` fetch+keepalive / `sse.ts` EventSource（heartbeat 45s 監視・since リプレイ）/ `share.ts` RTCPeerConnection（iceServers なし・recvonly・bitrate cap）/ SpeechRecognition / navigator.clipboard / localStorage / pagehide / isSecureContext | 特殊ライブラリ無し・全て標準 Web API |
| テスト | `danmaku.test.ts` 377 行（bun:test・純ロジックのみ） | `kotlin.test` へ 1:1 ポート可能 |
| 成果物運用 | vite build → `Resources/PresentationWeb/`（`index.html` + `assets/index.js` 258KB + `index.css`）をコミット。`scripts/check-web-artifact.sh` が bun 再ビルド差分ゼロ検証。`STABLE_ASSET_NAMES=1` でアセット名固定 | K/N `--lt-serve` の `PresentationServe.kt:288` が `NSBundle.resourcePath/PresentationWeb` を配るだけ（JS の中身は不問）。`PresentationRuntime.kt:63` は静的提供者の差し替え口あり |
| dev 検査台 | `scripts/lt-check/`: `check-api.sh` 180 検査（bun 不要）・`check-start.ts` 335 行（Bun.spawn+偽 tailscale/pmset）・`check-browser.ts` 219 行（Chrome CDP raw）・`check-harness.ts` 48 行 | bun 依存は dev 計測器のみ。**成果物に bun は一切入らない** |

## 3. ライブラリ可用性調査結果 — 結論: 置換可能。React は案外死んでいない

| 現物で使用中 | Kotlin/JS での帰趨 | 根拠（2026-12-29 実測） |
|---|---|---|
| react / react-dom 19.3.1 | **kotlin-wrappers `kotlin-react`/`kotlin-react-dom`**（JetBrains 公式）が React 19 を追跡継続。`2026.10.1-19.3.1` 以降が React **19.3.1 準拠（当リポジトリと一字一致）** | Maven Central listing: `2026.10.1-19.3.1`〜`2026.12.5-19.3.1` まで週次リリース継続中 |
| EventSource | `kotlin-web` の `web.sse.EventSource` あり | kotlin-wrappers API reference 実在確認 |
| RTCPeerConnection | `kotlin-browser`（kotlin-wrappers・MDN/@types/web 由来）の `web.rtc` にあり。**`kotlinx-browser` は未対応**（issue #30 open）→ 第一選択は kotlin-wrappers 側 | API reference + issue 確認 |
| SpeechRecognition / getUserMedia | `kotlin-browser` の `web.speech` / mediacapture にあり。webkit 接頭辞や穴はコード内 `external` 宣言の小 shim で埋める（自己コードなので D-22 に触れない） | API reference 実在確認 |
| fetch / clipboard / localStorage / pagehide | kotlin-browser / kotlinx-browser で網羅済み | 同上 |
| bun:test | `kotlin.test`（`nodeTest` で GUI 不要）へ 1:1 ポート | 純ロジックテストのため移行容易 |
| vite + plugin-react | Kotlin/JS Gradle（webpack）に置換。**Gradle が内部で node/yarn をダウンロードするため「JS ランタイム完全排除」にはならない**（dev toolchain の話で成果物には入らない） | §5 Phase 1 S4 で実測確定 |

### 3-1. バージョン足並み（決定的な追い風と制約）

- `kotlin-react:2026.10.6-19.3.1` の POM は **kotlin-stdlib 2.4.21（runtime）— 当リポジトリの固定版（`Kmp/gradle/libs.versions.toml`）と一字一致**。K/N ツールチェーンを上げずに React 19.3.1 ラインが組める
- 世代が上がると要求も上がる: `2026.12.5-19.3.1` は **kotlin-stdlib 2.5.0 要求 + `seskar-core`（io.github.turansky・第三方）が実行依存に入る**。→ **2026.10.x 世代で exact 固定**するのが正解（候補バージョンは Gradle module metadata で依存実体を確認してから確定）
- **D-22 裁定 needed**: kotlin-wrappers 自体は JetBrains 公式だが、実行依存に第三方（seskar 等）が混ざり得る。JS コードとしてバンドルへインラインされる点を含め、「1 ライブラリごと評価」の正式裁定を DESIGN.md に残す

## 4. 最悪案「wasm-dom への置き換え」— 第三方プロジェクトは死んでいるが、**自前 `~/github/wasm-dom` 土台は経路として成立する**（§4-2）

- 「wasm から直接 DOM」系の**第三方**プロジェクト（`AndreasMadsen/wasm-dom` WIP 放置・`kjpou1/wasm-dom` 開始段階・`@thi.ng/wasm-api-dom` は JS ホスト経由）は退役気味。かつ **TC39/W3C が direct WASM DOM access に NO を裁定済み（2025）**。wasm はどの道 JS シム経由で DOM を触る
- 実在する「wasm 経路」は **Kotlin/WasmJS + interop**（`kotlin-react-dom-wasm-js` 等の wasm-js アーティファクトは実在）。ただし JS 版に対して二重の interop 層を持つだけで、本件の目的（言語統一・契約共有）に追加分の利点が無い
- ただし本リポジトリ主の **自社土台 `~/github/wasm-dom`**（Konpetomoide から切り出した Kotlin/Wasm 基盤・v0.2.1）への置き換えは、上記の第三方案とは別物で**試算に値する**。→ §4-1

### 4-1. 自社 wasm-dom 土台ルート（D′ 案）の評価（2026-12-29 追測）

`~/github/wasm-dom` 実測: Kotlin **2.4.21**（当リポジトリと一致）・kotlinx-browser 0.5.0・源码 3,786 行・依存は stdlib + kotlinx-browser のみ（**npm 依存ゼロ・coroutines/serialization すら無し**）・`reactive`（signal/effect・jvmTest 緑）/ `dom`（実 DOM 操作）/ `js`（橋: fetch/clipboard/paste/IndexedDB/download/share/canvas/visualViewport）/ kb-wasm-bridge **B-1〜B-14+ の教訓が済んだ土台**。先行実績: Konpetomoide が本番 wasm 実測 **816KB**（Release・`webapp/app/dist`）

**既存フロント必要 API ⇔ wasm-dom カバレッジ**（src grep 実測）:

| 必要 | wasm-dom 現状 | 追加橋の工数 |
|---|---|---|
| DOM 生成/class/style/イベント購読（once・passive 含む） | **有**（`dom/` + `addEventListener`） | 0 |
| 状態駆動（useState/useEffect の代替） | **有**（`reactive` の signal/derived/effectOf。Hooks との相性がよい—現フロントの React usage は素朴な範疇） | 移植のみ |
| fetch GET | **有**（`fetch(input: String)`） | — |
| fetch POST + headers + body + **keepalive** | 無（GET のみ） | 小（FetchGlue 拡張） |
| localStorage | **無** | 小 |
| `matchMedia`（theme.ts の prefers-color-scheme） | **無** | 小 |
| `pagehide` / `animationend`（弾幕の削除保険） | 有の addEventListener で足りる | 極小 |
| **EventSource（SSE・名前付きイベント・lastEventId・再接続）** | **無** | **中**（@JsFun  callbacks・B-7 パターン適用） |
| **getDisplayMedia / getUserMedia + MediaStream→`<video>` 接続** | **無** | 中 |
| **RTCPeerConnection（offer/answer/ICE キュー/recvonly/bitrate cap/renegotiation）** | **無** | **大（最大の橋・推定 300〜500 行）**。ただしシグナリングは元々 JSON 文字列経由（`share.ts`）なので SDP/candidate を文字列で往復させる橋にできる |
| **SpeechRecognition（webkit）** | **無** | 中 |
| `isSecureContext` / `execCommand` フォールバック / URL・searchParams | 無 | 極小〜小（文字列操作で代替可） |

→ **橋の追加は推定 700〜1,000 行**。wasm-dom の建前（「kotlinx-browser が宣言していないものを自分で宣言する」`js/`）に合致するので、同リポジトリの `js/` 拡張として version bump + Maven Local 配給で乗せるのが正しい置き場所

**このルート固有の決定的リスク（移行作業量より重い）**:

1. **WasmGC のブラウザ下限**: Kotlin/Wasm は Chrome 119+ / Firefox 120+ / **Safari・iOS 26+** 必須。現行 React 版は古いスマホでも動くが、wasm 版の `/p`（参加者）・`/m`（マイク）は **iOS 26 未満の客席で白画面**になる。QR で客席スマホを呼ぶ運用そのものが対象。対策は「非対応検出フォールバックページ」か「司会・上映（同一 Mac の Chrome）のみ wasm 化し Pad/Mic は別経路」の分割になる
2. WebRTC 橋の再発実測: `share.ts` の教訓（Safari recvonly・connected 後の bitrate cap・candidate キュー・offer 差し替え再造作・iceRestart）を wasm 側で一から再検証する必要がある（P11/P23 の教訓が実装ごと消える）
3. DOM 出力契約: reconciler が消えるのでスナップショット差分ゼロ狙いは手描き構造の一致になる（契約セレクタ自体は保持可能）

**利点（kreact 経路 A との対比）**:
- **npm 依存ゼロ**（kotlin-wrappers 案は react/react-dom npm と seskar 等の第三方実行依存がバンドルに入る。D-22 的にこちらが最もクリーン。「bun/JS ランタイム排除」の目的にも一番近い—ビルドに yarn 解決が要らない）
- Kotlin 2.4.21 一致・同機械で本番実績あり・教訓（B-1〜）が済んでいる
- サイズ anchors: Konpetomoide 実測 wasm 816KB → 本アプリも同等〜1.5MB（推定・gzip 前。wasm は gzip で 1/3〜1/4）

**工数（推定）**: UI 層 1,755 行の手描き DOM 移植 + 橋 700〜1,000 行 + WebRTC/SSE/字幕の再実測込みで **4〜8 人週**（kreact 経路の 2〜4 人週に対し約 2 倍）

**裁定に上げる論点**: D′ を「本命 A（kreact）の最悪案」として置くか、「D-22 クリーンさ優先で D′ を本命」とするかは、**客席スマホのブラウザ下限を許容できるか**（iOS 26 未満を切り捨てられるか）の一点で決まる。許容できないなら Pad/Mic は React か Kotlin/JS のままの分割（E 案・2 パイプライン化でゲート二重管理の代価あり）

### 4-2. 経路別試算（すべて推定。実測はスパイク S3 で確定）

| 経路 | 内容 | 工数（推定） | リスク |
|---|---|---|---|
| **A. Kotlin/JS + kreact（本命）** | React 19.3.1 ランタイム維持。JSX→kreact DSL がほぼ 1:1（React  usage が素朴な範疇のため） | **2〜4 人週** | 低。DOM 出力は同一 reconciler（React 本体）が決めるので差分検証が意味を持つ |
| B. Kotlin/WasmJS + kreact | 同上を wasm ターゲットで | **2.5〜5 人週** | 中。デバッグ・サイズ・成熟度で A に劣後。目的への追加分なし → **不採用推奨** |
| C. React 離脱（kotlinx-browser + 手描き DOM・JS か Wasm） | UI 層 ~1,755 行 TSX を命令 DOM 化（差分適用・購読解除を自前管理） | **3〜6 人週 + 回帰リスク大** | reconciler が消える = DOM 出力契約が作り直し。useEffect 依存 semantics の再設計で状態駆動バグが再発し得る |
| D. 第三方「wasm-dom」系ライブラリ adoption | 直接 DOM アクセス | **成立不能** | プロジェクト退役 + 標準化否決。金額の付かない最悪案 |
| **D′. 自社 `~/github/wasm-dom` 土台（React 離脱・Kotlin/Wasm）** | signal/effect + 手描き DOM + `js/` 橋拡張（詳細 §4-1） | **4〜8 人週** | npm 依存ゼロで最もクリーンだが **WasmGC 下限（iOS 26+）で客席スマホが白画面になり得る**のが決定的リスク。WebRTC 橋が最大の山 |

- 成果物サイズ: 現行 `index.js` 258KB（React 同梱）。A 経路の移行後は **推定 500〜700KB（gzip 前）**。LAN 内 `--lt-serve` 配信なので実害は小さいが、スパイク実測で予算化し、**1.2MB 超なら再考**（実測値を DESIGN.md に記録）

## 5. 回帰を防ぐ移行方針（別エージェント設計案・ドラフト）

### 5-1. 設計結論

| 決定 | 内容 |
|---|---|
| 描画ランタイムは React のまま | 2026.10.x 世代の kotlin-react（React 19.3.1 完全一致）で「書く言語」だけ TS→Kotlin に変える。DOM 出力契約のドリフト要因を「自分のコード」に限定する。ランタイムごと乗り換える案（C 経路）は reconciler 差が回帰源になり不採用 |
| 移行単位は「アプリ丸ごと並列クローン + 差分ゲート通過後に一括切替」 | 共有モジュール（api/sse/shared）が全画面共通のためバンドル内混在ストラングラーは割に合わない。TS 1,893 行は推定 2〜3 週で移植可能量。同一サーバ・同一 fixture で DOM 差分一致を検証してから切替 |
| 検査台の強化を移行**前**にやる | 現 check-browser は司会中心 ~24 検査で Display/Pad/Mic の DOM ゲートが薄い。**網を張ってから移植するのが「回帰なし」の本体** |
| bun は lt-check（dev 計測器）に残置 | 成果物と danmaku テストだけ Kotlin 化。計測器を書き換えると「計測器自体の回帰」が増えるだけ |
| js ターゲット 1 本 | wasmJs は意図的に不採用（§4）。裁定を DESIGN.md に記録 |
| 構造的ボーナス | `shared.ts` の EVT 定数・型を KMP の `contract` モジュール化 → K/N サーバとフロントで**コンパイル時共有**。サーバ EVT とフロント定数のドリフトが構造的に消える |

### 5-2. フェーズ（各末に git タグ = ロールバックポイント。abort しても本番無傷）

| Phase | 内容 | 工期（推定） |
|---|---|---|
| 0 計測器強化 | DOM 契約の凍結（check-browser 実測セレクタの一文化）、browser 検査 4 ルート拡張（+~40 件・推定）、固定 sleep→条件 poll 化、**dev 専用 `--lt-webroot <dir>` flag** で webRoot 上書き（既定=現状不変。`PresentationRuntime.kt:63` の差し替え口が流用できるかも）、ベースラインスナップショット保存 | 2〜4 日 |
| 1 スパイク | §5-4 の abort ゲート S1〜S7。別ブランチ・影響ゼロ | 1〜2 日 |
| 2 並列クローン | `:web` モジュール（js）+ `contract`（KMP・core と共有）。移植順: 骨格→danmaku(テスト 377 行 1:1 ポート)→api/sse→Pad→UrlsModal→Mic→Display→Host。最後に React バンドル⇔Kotlin バンドルの DOM スナップショット差分ゼロを機械判定 | 2〜3 週 |
| 3 切替裁定 | 差分ゲート + 実機確認を材料に**ユーザー裁定**（✅ 実機確認規則） | — |
| 4 本番切替 | タグ切り → Kotlin 版成果物を `Resources/PresentationWeb` へ・SOURCE.txt 来歴更新・check-web-artifact を Gradle 版へ置換。**`kn-release.sh` 変更ゼロ**（PresentationWeb はそのまま同梱）。差分が `Resources/PresentationWeb/**` のみである証明 | 1 日 |
| 5 退役 | `Web/presentation/` を git rm（履歴に残す）。AGENTS/README の bun 記述更新 | 1 日 |

### 5-3. DOM 出力契約（回帰ゲートの芯）

- 契約 = **class 名・要素種別（native `<dialog>`）・テキスト一致**（例 `.host-top` / `dialog.urls:modal` / `.url-row`・`.url-label`（index 依存は P23 教訓）/ `.qr-img` naturalWidth>0 / `.no-page`）。React の fiber 構造・属性順は契約外
- **スナップショット差分検査（新設）**: 同一 fixture 状態を REST で決定論的に作り、React バンドルと Kotlin バンドルそれぞれを CDP で開き `document.body.outerHTML` を normalize して diff ゼロ。QR src 等の非決定部は理由付き allow-list
- 既存ゲートの扱い: check-api 180・check-start 52 は**不変**（API・ライフサイクル契約）。check-browser の既存期待値は移行期に書き換え原則禁止（「回帰を期待値に寄せる」行為のため、変更は DESIGN.md に理由記録）

### 5-4. スパイク abort 基準（S1〜S7）

S1 依存解決（react npm 解決版=19.3.1・Kotlin 2.4.21 で解決不能なら abort）/ S2 API 結線（EventSource・RTCPeerConnection・webkitSpeechRecognition shim ≤20 行）/ S3 サイズ予算（raw ≤700KB 推定・1.2MB 超で再考）/ S4 ビルド環境（開発シェルで `:web` 緑・node/yarn 自動ダウンロードの落下先確認・GUI ターミナル側は無影響）/ S5 **決定的ビルド**（同一コミット 2 回ビルドのバイト一致＝check-web-artifact 成立の前提）/ S6 source map で Kotlin 源码に breakpoint / S7 StrictMode 二重実行時の SSE 挙動一致

### 5-5. ダブルサポート・ロールバック・bun 棚卸し

- **並列期（Phase 0〜2）は React 側 fix-only 凍結**。機能変更は Kotlin 側へ（逆方向は書かない）。緊急バグのみ両側同一 PR 両書き + 差分ゲート再走必須
- ロールバック: 切替コミット revert / タグから `Resources/PresentationWeb` 復元。前後端契約が同一なので**新旧クライアント混在可**。リリース分離規則: フロント切替と同じリリースにサーバ API 変更を混ぜない
- 実機確認（✅ 判定材料）: SSE 再接続+since リプレイ / 弾幕大量同時 / WebRTC 共有（Chrome+Safari・iceServers なし）/ Mic 字幕（Chrome・Safari・isSecureContext）/ clipboard フォールバック / ダークモード初帧 / モバイル Safari `/p` `/m` / モーダル Esc / localStorage 保持 / 4 画面 10 分回し
  → **2026-12-29 ユーザー実機確認 OK（10 項目すべて）＝ M26 P3 通過**（wasm 版での実機確認）
- bun 残置の棚卸し: 移行後も bun が要る場所は `check-start.ts`（Bun.spawn・偽 tailscale 注入）と CDP harness のみ。将来撤去は future-task 候補（本件では扱わない）
- リスク台帳要旨: R1 ラッパー churn（exact 固定+並列期バージョン上げ禁止）/ R3 サイズ増（S3 予算化）/ R6 固定 sleep の偽陽性（Phase 0 で先に潰す＝移行前提条件）/ R7 node 自動ダウンロード（dev toolchain と成果物の分離を DESIGN.md 裁定）/ R11 funnel 不変（新検査でも実 tailscale 起動禁止・drift 読取検査継続）

### 5-6. 見積り合計

**暦 4〜6 週（推定）**: Phase 0 2〜4 日 + スパイク 1〜2 日 + クローン/差分検証 2〜3 週 + 切替/実機 2〜3 日 + 棚卸し 1 日。A 経路（kreact）の単独実装見積りは 2〜4 人週（§4-2）。

## 6. ユーザー裁定が要る事項（plan 化の前に）

1. **React ランタイム維持**の是非（設計案は維持。排除は C 経路=再開発）→ DESIGN.md `D-` 採番候補
2. **kotlin-wrappers 採用 + 内部第三方依存（seskar 等）の D-22 適合**の裁定
3. **js ターゲット単一・wasmJs 不採用**の裁定
4. 機能凍結期間（推定 4〜6 週）の受容
5. dev toolchain としての node 自動ダウンロード許容と、成果物サイズ予算の実数（スパイク実測後）
6. **本命 A（kreact）⇔ D′（自社 wasm-dom）の選択**—分岐点は WasmGC ブラウザ下限（**iOS 26+/Safari 26+**）の受容可否の一点。客席スマホ（`/p`・`/m`）で iOS 26 未満を切り捨てられるか。不可なら分割 E 案（司会・上映のみ wasm 化・2 パイプラインのゲート二重管理が代価）

## 7. 本調査で却下した案

| 案 | 却下理由 |
|---|---|
| 第三方 wasm-dom（直接 DOM アクセス系）adoption | 系 WIP/退役 + 標準化否決（2025）。経路として成立しない（**自社 `~/github/wasm-dom` は該当しない**→§4-1） |
| Kotlin/WasmJS 優先 | JS 版に対して二重 interop で目的への追加分なし。デバッグ・成熟度で劣後（B 経路） |
| React 離脱の手描き DOM | reconciler 消滅で DOM 出力契約が作り直し。検査台の期待値が全壊し「回帰ゼロ」を証明できない（C 経路） |
| バンドル内画面別ストラングラー | api/sse/shared 共有のため混在期のコストが高い。並列クローン+一括切替を採る |
| lt-check まで Kotlin 書き換え | 計測器自体の回帰リスクが増える。bun 残置が最安 |
| kotlin-wrappers 最新世代（2026.12.x）採用 | Kotlin 2.5.0 要求で現ツールチェーン固定（2.4.21）と衝突 + 第三方実行依存が増える。2026.10.x 世代で固定 |
