# 計画: Accessibility.kt の CF 参照明示解放（M24-c・M24「AX 系継続観測」の実測確定）

作成: 2026-12-28 / 起源: v0.8.0 本番（pid 56652・22:14 kexe）の leaks 実測。
`doc/plan-kn-memory-growth.md` の元凶①（PowerReader CFRelease・`cfd3b9d`）と同型で、
「AX 系は本番デプロイ後に成否を確定してから着手」（M24-b 次タスク候補）の**成否=要修正が確定**したため後継として起こす。優先度: **P0**（本番 footprint が S6 gate ≤35MB を超え、観測窓の gate が腐るため）

## 実測データ（2026-12-28 22:16-22:35・本番 v0.8.0・M24①②修正入り）

| 項目 | 実測 |
|---|---|
| 前提の健全性 | NSMenuItem 生存 **63 個/10KB**（修正前は 56,279 個/9MB）→ M24-b ゲート作動確認。battery 1h 傾斜 flat（元凶①）も本 kexe 込み |
| `leaks 56652` @22:29:34 | 18,284 leaks / 992,976 B |
| `leaks 56652` @22:35:20 | **35,445 leaks / 1,927,264 B** → 5.8 分で **+17,161 件（≈50 件/秒・≈160KB/分 ≈10MB/h）** |
| クラス分布（2 回目） | **AXValue 14,216 / AXUIElement 7,088 / CFString 7,081**（+CFData が子として随伴） |
| footprint | 起動 12 分で 49MB → 50MB（gate 35MB 超。増分は上記リークと整合） |
| 駆動源 | **TilingModule ドラッグ監視 Timer（0.1s=10Hz・armed 中）**: 毎ティック焦点窓再取得+frame 読みで ≈5 個/ティック置き忘れ → 10Hz×5≈50 件/秒で観測率と一致。**armed 中に増続し、idle（未 armed）では増えない** |

## 原因箇所（`Kmp/bind/src/macosArm64Main/.../bind/facade/Accessibility.kt`）

CF の Get/Copy/Create rule の置き忘れ。解放口 `CFRelease` は `appservices.def` に宣言済（cfd3b9d・line 39）。

| # | 箇所 | 置き忘れ | 対応 |
|---|---|---|---|
| 1 | `copyAttributeValue`（368 行）・`copyAttr`（546 行） | ①attr 名の `CFStringCreateWithCString`（Create rule）②返り値 `out.value`（Copy rule +1）を**どの callers も解放しない**契約になっている | attr は関数内で消費後即解放。返り値は**消費側（呼出元）で解放**する契約に変更し、各呼出元を追随 |
| 2 | `readWindow`（335 行） | title（CFString）/ focused（CFBoolean）/ pos・size（**AXValue**）の返り値 | `cfToKString`/`CFBooleanGetValue`/`AXValueGetValue` 後それぞれ解放 |
| 3 | `readAxValuePoint`（557 行）/ `readAxValueSize`（568 行） | `copyAttr` 返り値 AXValue | 値抽出後解放 |
| 4 | `writeAxValue`（588 行） | `AXValueCreate`（Create rule）の value と attr CFString。**584 行コメント「解放は K/N 自動 RC」が誤診**（本次 leaks 実測が反証。AXValue 14K 個が本体） | set 呼び出し後に value・attr とも解放。コメント訂正（kb-kotlin-native §13 と同じ落とし穴である旨） |
| 5 | 列挙経路: `windowsList`（207・225 行・kAXWindowsAttribute の CFArray）/ `focusedWindow*`（247・325・518 行・AXUIElement）/ 全画面判定（449 行） | 配列・要素ハンドル（AXUIElement 7,088 個の発生源） | 配列は Copy rule の所有なので 1 回解放（要素は配列所有分としてまとめて解放）。**配列寿命を越えて要素を持ち回る箇所は保持意図を確認してから** CFRetain or 即コピー抽出で対応 |
| 6 | `isTrusted` 系（120・137-177 行） | options 辞書・value の CFString/CFArray | 呼び出し頻度低（起動時等）だが同様に解放して leak ベースラインをゼロに |

## 手順

1. 上面表 #1-#6 を修正。**方針は #1 の契約変更が中心**: `copyAttr`/`copyAttributeValue` は「attr は内部解放・返り値は呼出元が解放」にし、全呼出元（readWindow・readAxValue*・列挙・write 系）で消費後即解放。解放は「生成/受領→消費→即解放」で参照を関数外へ逃がさない（over-release 事故防止）
2. 584 行の誤診コメントを訂正。AX 書き込み経路の自己照射検証は 27.3 で SIGTRAP の罠（kb-kotlin-native）なので**自分の窓では検証しない**
3. 自動検証: `:core:macosArm64Test` `:ui:macosArm64Test` 緑 + gui-selftest 24 項目 + `Kmp/bind/scripts/demo-*.sh`（AX ハーネス。demo は TCC 未許可の**失敗 path だが、attr CFString 漏れは失敗でも起きるので Δ 減少が見える**）。mem-probe に AX 経路の Δ/回 が決定的に映れば台として昇格（無理に新装置を作らない）
4. 本番デプロイ（**ユーザー GUI ターミナルで `bash scripts/kn-release.sh`**・開発シェルから /Applications を上書きしない）→ 実機クローズ計測:
   - タイル適用+ドラッグ監視 armed 窓（≥5 分）で `leaks <pid>` 2 点 → **件数 Δ≈0**（現行 ≈50 件/秒が消えること）
   - 1 日稼働で footprint ≤35MB（S6 gate・floor 自体は M24-b で下がっているはず）+ idle 傾斜 ≤1MB/h
   - タイル操作・ドラッグ復帰・⌘↑ の**動作回帰無し**（ユーザー実機確認）
5. 知見: kb-kotlin-native §13 に追記（「AXValueCreate の解放は K/N 自動 RC」は誤診・Copy rule 返り値の契約化）+ plan-kn-memory-growth の「AX 系残記」を本 plan へリンクして閉じる

## 注意

- **over-release は即クラッシュ**（SIGTRAP/EXC_BAD_ACCESS）。1 参照 1 解放を厳守し、所有権が動く箇所（配列→list 化、ハンドル保持 `AxAppHandle`/`AxWindowHandle`）は「値だけ抽出して即解放」か「明示 retain+対応解放の対」かを決めてから触る。`watchedApp`/`watchedHandle` のような**意図的保持ハンドル**（259 行コメント: 毎ティック作り直さないための持ち回り）は解放対象にしない
- 本番 pid 56652 は 2 点の leaks ベースライン取得済み。デプロイまで落とさない必要は無いが、更新確認で勝手に置換されないよう触らない
- funnel 禁止不変（本調査・修正で tailscale に触れる作業なし）

## 完了条件

- #1-#6 の修正がコミットされ、自動検証（core/ui テスト・gui-selftest・AX ハーネス）緑
- 本番（修正入り）でドラッグ監視 armed 窓の leaks 件数 **Δ≈0**（50 件/秒 → 0）・1 日稼働 footprint ≤35MB・傾斜 flat の実測
- タイル/ドラッグ復帰の動作回帰無しを**ユーザー実機確認**（✅ は実機確認 OK を受けてから・progress-flow）
- 知見を kb-kotlin-native §13 に追記し、PROGRESS の関連ドキュメントとタスク表から参照が張れていること

## リスク

| リスク | 緩和 |
|---|---|
| over-release クラッシュ（最も重い） | 解放を消費箇所の直後に限定・保持ハンドルは対象外・対称性（Create/Copy↔Release）を表で管理。実機はタイル 7 キー+ドラッグ復帰の回帰確認を必須に |
| 失敗 path（demo・TCC 未許可）だけでは成否 path の検証にならない | クローズ計測は本番デプロイ後の `leaks` 2 点に置く（成否 path 実測の場として本番を使う） |
| 修正後に残る微傾斜（K/N GC 高水位・AXValue 以外の別漏れ） | 修正は 1 原因 1 コミット（M24 と同じ締め方）。残傾斜が出たら leaks クラス分布で次の元凶を局所化 |
| TCC・署名の事故（本番 ID 触る） | 手順は既定の kn-release.sh 経路のみ。bundle ID・署名 ID・TeamIdentifier 不変（D-2） |

## 実施記録（2026-12-28・手順 1-3 完了・手順 4 の本番クローズ計測待ち）

**差分**（#1-#6 すべて実装。自動検証緑・実機クローズは未＝✅ ではない）:

- `Kmp/bind/.../facade/Accessibility.kt` — 所有権契約を明文化し全呼出元を追随:
  `copyAttributeValue`/`copyAttr` は attr 名 CFString を内部解放・返り値 +1 は呼出元所有。
  `readWindow`/`readFocusedWindow`/`readAxValuePoint`/`readAxValueSize`/`isFullScreen`/`writeAxValue`
  は抽出後即 `CFRelease`（584 行の誤診コメントも訂正）。`focusedWindow`/`windows`/
  `windowHandles`/`focusedWindowHandle`/`isTrusted` 系は app 要素・配列・辞書・value を対応解放。
  配列要素→ハンドルは `CFRetain`、`AxWindowHandle.dispose()`/`AxAppHandle.dispose()`
  （idempotent）で解放対。`appservices.def` の「CFRelease 未生成」コメントも事実に訂正
  （platform klib の CoreFoundationBase モジュール由来で `platform.CoreFoundation.CFRelease` が使える）。
- `Kmp/shell/.../system/TilingModule.kt` — ハンドル回しを dispose 対に: `adoptWatchHandle`
  （乗り換え時に旧窓ハンドルを即 dispose・golden の偽観測 handle=null は素通り）、
  `dragWatchTick` 末尾で非 adopt の fresh を dispose（**FullRestore は検証連鎖が捕捉するため除外**
  ＝後刻 use の use-after-free 回避）、`clearWatchState` で `watchedApp` を dispose
  （`watchedHandle` は同一ティック内の連鎖生存 possibility があるためここで dispose しない）。
  `restoreLast` は使い切り dispose。`applyTile` の連鎖捕捉ハンドルは有界残量として ponytail 注記。
- `Kmp/shell/.../MemProbe.kt` — H 位相の churn を dispose 込みに変更（解放済み前提の Δ 測定に更新）。

**自動検証（2026-12-28・開発シェル）**:
- `:shell:linkKonpeShellDebugExecutableMacosArm64` 緑（`platform.CoreFoundation.CFRelease/CFRetain` 型解決・リンク可を実証）
- `:core:macosArm64Test` `:ui:macosArm64Test` 緑（変更不要・UP-TO-DATE 緑）、`audit-shell-syscalls.sh` OK
- demo バンドル gui-selftest **24 項目 PASS**・tile apply write=Ok（demo bundle は AX 許可出ており
  **成功 path 実走**・検証連鎖リトライ経由で over-release クラッシュ無し）
- `--mem-probe` H は TextEdit 不在でヒット 0/50＝判定不可（成否 path の Δ は手順 4 の本番 leaks 2 点で確定させる）

**残作業（クローズ条件）**＝本手順 4: ユーザー GUI ターミナルで `bash scripts/kn-release.sh` →
デプロイ後、ドラッグ監視 armed 窓で `leaks <pid>` 2 点（Δ≈0・50 件/秒が消えること）＋1 日 footprint
≤35MB＋タイル/ドラッグ復帰の動作回帰無しの実機確認。**手順 5 の知見追記は済**（kb-kotlin-native §13・§13.1）。
