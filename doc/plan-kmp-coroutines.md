# 計画: async 連鎖の coroutine 化（K23-1・くびき解放ラウンド）

作成: 2026-12-27 / 方針: D-22（JetBrains 公式ライブラリ許可・ユーザー承認済）/ **実装着手 2026-12-27（ユーザー「全部やれることはやりたい」）**

## 進捗（2026-12-28 実測）

- 手順 1 ✅: `libs.versions.toml` に `kotlinx-coroutines-core 1.10.2`（:shell のみ。core には入れない）。
  新設 `shell/system/MainQueueDispatcher.kt`（GCD main queue 橋渡し dispatcher・§12 罠の実測帰結）
- スモーク ✅: gui-selftest `coroutinesSmoke` 追加（**21→22 項目**。二段構成=独立 drain で判定）緑
- 手順 2 ✅: `UpdateModule.checkOnceAsync` を `checkScope.launch { withContext(Dispatchers.Default){fetch} … }`
  へ直列化。busy/handoff span・再トリガー無視の**意味は不変**（demo-update 34/0 で D-4 構造契約維持を確認）。
  `cancelPendingChecks()` を `applicationWillTerminate` に結線。**NSTimer(.common) 群は不触（据置線遵守）**
- ゲート: core 246/0・gui 22・clip 2・check-api 180/0・demo-update 34/0・drift OK・
  **サイズ**: Release kexe 3.47MB→4.01MB（**+539KB**）・idle CPU 0.08%・footprint 16-18MB（gate 内）
- 手順 3 **据置裁定 2026-12-28**: `PresentationServe` の SIGTERM 終了経路は実体が
  signal 輪番→**直列 1 本**（stop→save→funnel 確認→exit）でコールバック連鎖が存在しない。
  coroutine 化の收益ゼロ・check-start 52 の検査契約に触るリスクのみ。据置が正
- 手順 4 **adopt 見送り 2026-12-28**: ⌘V 送出は単発 `dispatch_after(60ms)`（正と同値 golden）で
  ネストなし。coroutine 化は配送 hop を 1 個足すだけで表現上の利得なし・実機確認済みの経路を
  勝手に動かすことになる。リスク表の「実機で先に検証して adopt/yield 判断」の **yield 側**に確定
- 手順 5 ✅: 現スコープの scope は UpdateModule.checkScope 1 個のみ・`applicationWillTerminate`
  で cancel 結線済（`cancelPendingChecks`）。取り越し coroutine は terminate 後に display 先が
  なく、check-start 52 の終了系回帰で挙動不変を確認
- **K23-1 自動検証完（残=ユーザー実機: 更新メニュー「アップデートを確認…」NSAlert と
  手動チェックの普段動作。⌥⌘V 貼り出しは手順 4 見送りで変更なし）**
- 副産物として発覚した長時間稼働 footprint 増加は **M24 として独立調査**（`doc/plan-kn-memory-growth.md`。
  coroutine 導入前のビルドでも発生 = 本ラウンドの退行ではない）

## 実行形態（2026-12-27 確定）

**司会直**。理由は「新種の罠（coroutine の Main dispatcher × NSApplication.run・NSMenu
tracking で delay が寝る）」で、罠の生データを持つ司会がやるほうが往復が少ない。
完了後に**レビュアー体**（別セッション）へ diff レビュー（挙動変更の混入・据置線の尊重
＝NSTimer(.common) 群に手を入れていないか）。実装者体の派遣なし（範囲が小さく共有コストが上回る）。

## 目的

Swift 由来の「タイマー + クロージャ + ゲート」自前非同期を、Kotlin の第一級機構
**kotlinx.coroutines** で直列表現に置き換える。対象の実測スコープ:

| 対象 | 現状 | coroutine 化の形 |
|---|---|---|
| `UpdateModule.kt` のチェック連鎖（10s 初回 + 日次・busy ゲート・fetch→parse→比較） | GCD 非同期移植のコールバック連鎖 | `scope.launch { checkOnce() }` + `Mutex`/フラゲ…ではなく `AtomicBoolean` or `Job` アクティブ判定で busy 置換 |
| 貼り出しの ⌘V 小遅延（150ms）+ 選択→sendAction 経路 | `dispatchAfter` 連鎖 | `scope.launch { delay(150); send() }`。**リスク高（下記）なので最終段階** |
| SIGTERM autosave・プレゼン停止処理 | シグナル→クロージャ→保存→終了の連鎖 | 受け口はクロージャのまま、内部処理を `runBlocking`/launch で直列化 |
| `CommonTimers.kt`（.common NSTimer 共通化） | .common mode 必須の理由あり | **据置**。coroutine `delay` は NSMenu tracking / モーダルモードで発火しない（darwin の Main dispatcher は main queue 駆動）。メニュー操作と同居するタイマーは NSTimer(.common) が正 |
| changeCount ポーリング（0.5s）・battery 1s・dragTimer（0.1s .common） | ポーリング設計が仕様（正同型） | **据置**（設計変更ではなく表現の問題でない） |

## 手順

1. `Kmp/gradle/libs.versions.toml` に `kotlinx-coroutines-core`（現行安定版を**実測で**確認し
   確定。macosArm64 ターゲット対応版）。依存追加は `core` ではなく**使うモジュール**
   （shell）の `implementation` に（core の軽量は境界の約束）
2. 最初に **UpdateModule**（入出力が明確・実機影響小）で導入 → ゲート → 実機
3. SIGTERM autosave / プレゼン停止処理の直列化
4. 貼り出し ⌘V 経路（**実機最優先検証**。メニューtracking との干陸を潰せてから本番化）
5. coroutine scope のライフサイクル決定（アプリ終端で cancel。`Dispatchers.Main` の
   NSApplication.run 統合を実測確認・できなければ自前 Main 準拠 dispatcher）
6. ゲート全走 + **サイズ/メモリ再測**: kexe サイズ・footprint ≤35MB・CPU idle ≤0.2%
   （D-22 の導入条件）。超過時は導入見直し（ドラフトに残す）

## 完了条件

- UpdateModule 連鎖と autosave が coroutine 表現で、check-api 180/0・core 246/0・
  gui-selftest 21・**demo-update 34** 回帰緑
- 貼り出し ⌘V・更新メニュー（確認 NSAlert・手動チェック）が**実機**で既存挙動どおり
  （✅ はユーザー実機確認後）
- ゲート: footprint/CPU/サイズが現状（15MB/0.09%/3.4MB）と比較してgate内
- kb-kotlin-native に「coroutine + NSApplication 統合の罠（menu tracking・Dispatcher.Main）」追記

## リスク

| リスク | 緩和 |
|---|---|
| NSMenu tracking / モーダルモードで `delay` が寝る | メニュー同居系は NSTimer(.common) 据置。⌘V 経路は実機で先に検証して adopt/yield 判断 |
| サイズ・メモリ増がゲートに触る | 手順 6 で実測。触ったら UpdateModule だけ残す等の部分採用 |
| ライフサイクル漏れ（scope 生存で終了時ハング） | アプリ終端で cancel + check-start 52 回帰で終了系を検証 |
| バイナリに native 同梱が走る | kotlinx-coroutines は純 Kotlin 実装（native klib）。lockfile/サイズで監査 |
