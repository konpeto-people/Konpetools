# plan-kn-menu-rebuild-gate — M24-b: メニュー rebuild 署名ゲート

作成: 2026-12-28 / 親: `doc/plan-kn-memory-growth.md`（M24 元凶②）/ 優先度: 高（floor 高水位の主因）
実行モデル: 司会直（変更点は shell 1 ファイル + ui 1 ファイル。AppKit 内部保持は触れない前提の**回避設計**）

## 目的

`heap` 実測（2026-12-28・`doc/plan-kn-memory-growth.md` §局所化結果）で、メニューを開くたびの
全項目再構築（`menuNeedsUpdate` → `rebuild(menuNodes())`）が **~30KB/回を保持**し、捨てたはずの
NSMenuItem 56,279 個（9MB）/ NSInvocation 23,478 / NSImage 16,298 が**全個生存**していた。
GC・autoreleasepool・12s idle でも返らない（= ObjC malloc の非到達リークではなく AppKit 内部
保持。`leaks` には出ず `heap` の生存数でのみ可視）。アプリケーション側で解放する口は無いので、
**「作って捨てること自体をやめる」**のが本タスク。

期待効果: メニュー開閉の steady-state で NSItem churn ゼロ → 高水位 floor が実質ベースライン
（~16-20MB）近辺に下がる。開くたびに ~19 item + submenu 2 + tileIcon 12 を作り直すコスト自体も消える。

## 現状の構造（実測確認済）

- `ShellApplication`: `menuController.onMenuNeedsUpdate = { menuController.rebuild(menuNodes()) }`
  （本番 rebuild 呼び出しは**起動時 1 回 + このフックのみ**。`--mem-probe`/selftest の直接 rebuild は別物）
- `menuNodes()` の可変部は **プレゼン submenu の中身だけ**（`presentationMenuNodes()` =
  `presentation.menuItems()` の写像）。他は静的宣言:
  - 貼付権限行は `MenuLiveEntry` — `menuNeedsUpdate` のライブ行再評価（rebuild とは無関係）で更新され続ける ✓
  - バッテリー行は**独立ステータスアイテム＋情報メニュー**（`configureBatteryStatusItem` が 1 回構築。
    メニュー内行ではなく rebuild と無関係・doc コメントに「メニュー内ライブ行は廃止」と明記）✓
  - タイル 12 アイコン/「履歴を表示…」/「設定…」/「終了」/区切り — 全部静的 ✓
- プレゼン spec の action は `{ copyParticipantURL() }` 形式の**モジュール生存参照クロージャ**
  （呼ばれたときに現在状態を読む）→ **同一 id/title 構造なら古い項目を再利用しても挙動は同一**
  （スナップショット捕捉の陳腐化は無い・`PresentationToolModule.menuItems()` 実読で確認）
- 構造可変の入力 = `runtime.isRunning` / `runtime.funnelURL` / `runtime.resumeAvailable` の 3 状態が
  spec の **id 集合と title** として表面化するのみ（「起動」↔「停止+…」、「resume」出現、
  「funnel を開ける/閉じる」title 反転）

## 方針（署名ゲート）

**MenuKit は変えない。** ゲートは宣言を知る shell 側に置く（依存方向 shell→ui 不変）。

### T1 プレゼン署名関数（shell・`menuNodes()` の隣に置く）

```kotlin
/** menuNodes() の構造的可変部プレゼンのみを映す署名。
 *  **menuNodes() に可変要素を増やしたら必ずここも更新すること**（契約コメント必須）。 */
private fun menuSignature(): String = presentation.menuItems().joinToString(";") { spec ->
    when (spec) {
        is PresentationMenuSpec.Item -> "${spec.id}|${spec.title}"
        PresentationMenuSpec.Separator -> "-"
    }
}
```

### T2 ゲート付きフック（shell）

```kotlin
private var lastMenuSig: String? = null
// 起動時: menuController.rebuild(menuNodes()); lastMenuSig = menuSignature()
menuController.onMenuNeedsUpdate = {
    val sig = menuSignature()
    if (sig != lastMenuSig) {           // 構造が変わったときだけ再構築（M24-b）
        menuController.rebuild(menuNodes())
        lastMenuSig = sig
    }
}
```

- 不変時は `menuNodes()` 自体を呼ばない（宣言構築 + tileIcon 12 画像生成自体も節約）
- ライブ行（貼付権限）は MenuKit 側の `liveEntries` 再評価がゲート前に走るため、rebuild 無しで
  従来どおり毎回更新される（`MenuKit.menuNeedsUpdate` の順序: ライブ行 → ゲートフック）

### T3 TileIcons 画像キャッシュ（ui・rebuild が実際に走ったときのコストも下げる）

`TileIcons` に `private val cache = mutableMapOf<Tile, NSImage>()` を持たせ `tileIcon()` を
キャッシュ経由に変更（アイコンは Tile ごとに静的不変・main thread 前提は TargetAction と同じ約束を
コメント化）。設定窓の行アイコン共用口にも同じ利益。`menuNeedsUpdate` ごとの
`+imageWithSize:drawingHandler:` 新造（tileIconChurn 実測 13KB/回）が消える。

### T4 ゲートの自己検証可能化（自己検証から操作できる縫い口）

フックの比較ロジックを小さく切り出す（自己検証は**検証専用のゲートインスタンス**でテストし、
本番ゲートは通さない — プレゼン実サーバ起動なしで決定的に検証するため）:

```kotlin
/** 署名が変わったときだけ rebuild するゲート（M24-b）。自己検証は偽 sig/rebuild で駆動する。 */
internal class MenuRebuildGate(signature: () -> String, rebuild: () -> Unit) {
    private var lastSig: String? = null
    /** 呼び出すと必要なら rebuild。戻り値=rebuild を走らせたか。 */
    fun tick(): Boolean { ... }
}
```

ShellApplication の本番フックもこのゲートを使う（自己検証と同一実装を検証する）。

## gui-selftest 新項目（22 → 24）

1. `rebuildGateSameSigSkips`: MenuController + Gate を偽 sig プロバイダ（固定文字列）で構築、
   rebuild 回数をカウント → tick() ×3 で rebuild 1 回、カウント 1 のまま / メニュー項目の
   NSMenuItem 参照がゲート呼び出し前後で**同一ポインタ**（F5 罠により `===` 不可・`==` で照合）
2. `rebuildGateChangedSigRebuilds`: 偽 sig を切り替えて tick() → rebuild 発火・項目が作り直される

（既存 `submenuNoRebuild`（F3/F5 ゲート）はそのまま緑を要求）

## 完了条件・ゲート

- `cd Kmp && ./gradlew :core:macosArm64Test --no-daemon` 246/0（変更なし想定）
- gui-selftest **24 項目** PASS
- **`--mem-probe` 回帰実証**: フック経由の `menuRebuild batch×300` の **Δ/回 ≈ 0**（ゲートが効くと
  rebuild がスキップされ item churn ゼロになるはず。A3 静的 direct rebuild は生 churn 基準値として
  据置 = ~30KB のまま出て然り。この差分自体がゲートの動作証明）
- check-api 180/0（`menuItems()` の契約不変の確認として回す）
- ラウンド締め funnel drift 読み取り検査（禁止不変・読み取りのみ）
- **ユーザー実機**: メニューを開閉してプレゼン項目が起動/停止実態どおり出る・「参加者 URL をコピー」等
  が従来どおり動く（= 再利用項目の action が現在状態を打つ）→ OK で M24-b ✅

## リスクと逃げ道

- **署名更新漏れ**（menuNodes に将来可変要素を足したときゲートが黙って取り逃す）: 署名関数を
  `menuNodes()` と同じ位置に置き契約コメント明記 + gui-selftest の skip 項目が「ゲート存在」を
  固定。さらに安全側として、署名に含める対象に迷ったら**含める方向**（過検出=余剰 rebuild は
  高コストだが正しさは保たれる）
- 古いクロージャ再利用: action がモジュール生存参照であることは実読確認済。将来 spec が
  スナップショット捕捉のクロージャを作らないこと（`item()` 生成口の契約コメントに一行足す）
- ライブ行の hidden↔表示反転は rebuild 不要（MenuKit のタイトル再評価側が担う・F3/F5 実測済み経路）
- 変更は `ShellApplication.kt`（shell）+ `TileIcons.kt`（ui）の 2 ファイルだけ。MenuKit/結線契約不変

## 実施結果（2026-12-28・自動検証完・残=実機）

計画どおり実装（変更 2 ファイル + 自己検証）。**実測で計画より良かった点**: ゲート後は
rebuild 自体が走らないので `menuNodes()` 構築（tileIcon 新造含む）ごとスキップされた。

- T1/T2/T4: `MenuRebuildGate`（shell・ファイル末尾 internal class）+ `menuSignature()`
  （`presentationMenuNodes()` の隣・契約コメント付き）。本番フックは
  `onMenuNeedsUpdate = { gate.tick() }` + 起動時 `gate.tick()` でシード
- T3: `TileIcons.tileIcon` を Tile キーの HashMap キャッシュ化（main thread 前提をコメント化）
- gui-selftest **24 項目 PASS**: `rebuildGateSameSigSkips`（初回構築→同一署名 2 回スキップ・
  発火 1 のまま）+ `rebuildGateChangedSigRebuilds`（署名変化で発火 2）。`submenuNoRebuild`/
  `selectorReuse` はそのまま緑
- **`--mem-probe` 回帰実証**: ゲート経由 `menuHookGated×300` が batch2/3 **Δ/回=0KB**
  （batch1 の 4KB は初回構築+揺れ）。対照群の direct rebuild（A3）は **28KB/回 のまま**で
  AppKit 内部保持そのものは不変であることが確認できた（=回避設計の意義が数値で対比）。
  `tileIconChurn` も 13→6KB/回 に低下（キャッシュ効き）
- 付随: 更新確認ダイアログの表示名 `KonpeShell`→`KonpeTools`（`runManualUpdateCheck` の
  appName 呼び出し側上書きが原因。`AlertCopy.DEFAULT_APP_NAME`="KonpeTools" と統一・
  ユーザー実機で「v0.7.0 は最新です」表示確認済）
- ゲート: core 246/0・gui-selftest 24・check-api 180/0・drift 検査はコミット時実施

**残=ユーザー実機**: メニュー開閉でプレゼン項目が実態どおり（起動⇄停止の切り替えが反映、
「参加者 URL をコピー」等が従来どおり動作）+ メニュー開閉を繰り返しても footprint が高水位化
しないこと（任意: `footprint -p $(pgrep -x KonpeTools)` を開閉 20 回前後で比較）。

→ **2026-12-28 実機確認 OK 受けて M24-b ✅  clos**。`--mem-probe`（一時的検査コード）は
当面据置（ゲート効き·対照群の回帰器具として有用）。 Retirement（K23-4 の demo/probe 隔離監査）
で処置を決定する。
