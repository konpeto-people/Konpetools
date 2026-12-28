# 計画: 常駐 footprint 増加の調査（M24・S6 観測ウィンドウでの発見）

作成: 2026-12-28 / 起源: S6 観測ウィンドウ（2026-12-27〜2027-01-03）の跟踪対象
「流入時 footprint +9MB の増続性」が実機で顕在化 / 優先度: **P0**（gate ≤35MB を
長時間稼働で超える。K23 ラウンドの足場が腐るため先に解く）

## 実測データ（2026-12-28 07:30-08:45 段階）

| 対象 | 状態 | 数値 |
|---|---|---|
| 本番 `dist/KonpeTools.app`（coroutine 導入**前**の Release kexe・pid 4719） | 起動 +9h5m | **Footprint 171MB**（`footprint -p`。うち Malloc Small 160MB dirty・50 regions・Reclaimable 0） |
| 同・直近の idle 傾斜 | ~35 分 | +2〜3MB/h（**稼働時間帯に速く、idle に遅い**） |
| 新 demo バンドル（現 HEAD・Release kexe・coroutine 込み・idle のみ） | ~10 分 | 16→18MB でほぼ横ばい |
| 同一条件の初期値 | 起動直後 | 15MB（S6 gate 実測）→ 9 時間で ~11 倍 |
| ディスク側履歴 | — | history.json 70KB・194 件（上限 trim 正常。**メモリ側の問題**） |
| PowerReader（battery 1s の主 suspect 候補） | console leakcheck | **50,000 loop で resident diff -144KB**（**訂正 2026-12-28**: 「リーク無し・CF 自動 RC」は**偽陰性**だった。本番 leaks で PowerReader が元凶①と判明・`CFRelease` 明示化で leaks 90→0。空振り＋KB 台が解像度外＋`GC.collect` が ObjC ページを返さない罠。§13 罠②） |
| **--copy 傾斜（ユーザー GUI ターミナル・2026-12-28）**: 新ビルド demo に対し 120s 流入（~200 コピー） | CPU avg 0.76%/max 1.93% | footprint 起動時 ~16MB → **流入直後 23MB** → **5 分 idle で 19MB に回収**。= 盛った分の大半は返るが **~+3MB 残存**（コピーあたり小リーク + ヒープ高水位の合わせ技示唆） |

**作動仮説**: 増加は**インタラクション相関**（コピー記録経路 / menuNeedsUpdate 再構築の
ライブ行クロージャ / 履歴窓 / AX）。純 idle タイマー（battery 1s・poll 0.5s）はデモ実測で
ほぼ平坦。S6 の「流入時 +9MB」とも整合。malloc small 160MB は K/N GC ヒープ内の
retained か、K/N が OS に返さない回収済みページかのどちらか（切り分け要）。

## 手順（証拠を壊す順に）

1. **傾斜の再現（ユーザー GUI ターミナル必要・開発シェル pbcopy は別セッションで不達）**:
   新ビルドの本番を起動したばかりの状態で `./scripts/measure-load.sh 120 --copy flow` を走らせ、
   実行前後で `footprint -p <pid>`。コピー 1 回あたり増分を見積もる
2. **メニュー再構築ループ傾斜**: 同じプロセスでメニューを開閉 50 回 → footprint 増分
3. **retained か回収済みページか**: 増やした直後に long idle（≥1h）で footprint が
   下がるならページ返却問題（binary options 領）、そのままなら retained（クロージャ/表 領）
4. retained の場合の局所化: ①ClipboardModule `onHistoryChanged` 購読側 ②MenuController
   ライブ行（S1 の selector 収束化は selector 表のみ。**クロージャ/MenuLiveEntry 寿命は未検査**）
   ③HistoryPanel cell 生成 ④battery 表示更新経路（refreshBatteryStatus）を 1 個無効化デモで
   傾斜比較（デバッグ用結線フラグは一時的・本番化しない）
5. それでも見えなければ malloc stack logging（GUI セッションで
   `MallocStackLogging=1 open dist/KonpeTools.app` → `malloc_history <pid>`）で retention 箇所を特定
6. 修正は「1 原因 1 コミット」。K/N GC 調整（binary options）は**原因特定後**の最後手段

## 注意

- **pid 4719（171MB）は vmmap/malloc_history の標本なので、手順 1 の新ビルド実測が始まる
  まで落とさない**（`open` で上書き起動しない）。調査完了後に再起動で解消する
- funnel 禁止不変（この調査で tailscale に触れる作業なし）

## 完了条件

- retention 源の特定と修正、`--copy` 120s 前後の footprint 増分が S6 値（+9MB）以下に収まり、
  以後 **idle 傾斜 ≤ ~1MB/h**・実機 1 日稼働で footprint ≤35MB（S6 gate）を再実測
- 知見を `doc/kb-kotlin-native.md`（または新 `kb-memory.md`）に追記、S6 観測記録へ反映

## リスク

| リスク | 緩和 |
|---|---|
| 長時間稼働依存で切り分けが遅い | コピー本数・開閉回数を駆動量として傾斜（MB/イベント）で測る。1 時間以内に再現狙い |
| 元凶が K/N GC のページ返却（アプリ側の非リーク） | 手順 3 で層を割る。GC 側なら binary options/アップライク回避の運用記録で足りる |

## 局所化結果と修正（2026-12-28・`--mem-probe` 位相 + leaks/heap 実測）

**判定器具**: `--mem-probe`（Main 引数・一時的検査。メニュー rebuild/記録/窓/battery/AX の
経路をプロセス内で駆動し、1 反復ごとに autoreleasepool を抜いて GC 後 footprint 増分を印字）。
`leaks <pid>`（非到達リーク）と `heap <pid>`（生存ヒストグラム）を窓睡眠中に司会が実行。

| 経路 | Δ/回（GC 後・プール抜） | 判定 |
|---|---|---|
| batteryRefresh（1Hz 同経路） | **修正前 13KB → 修正後 8KB** | 元凶① CF 参照置き忘れ（下記）。残 8KB は Kotlin arena 高水位と推定（leaks 0 のため追跡停止） |
| menuRebuild 全経路 | **~30KB（静的宣言リストでも同量）** | 元凶②。**捨てた NSMenuItem 全個が生存**（heap 実測: NSMenuItem 56,279 個/9MB・NSInvocation 23,478・NSImage 16,298）。GC+プール+12s idle でも返らず → AppKit 内部保持。設計で回避する（次タスク） |
| record+save（コピー 1 件） | 5〜24KB（揺れ大） | 高水位主体（実機 23→19MB 回収と整合） |
| historyRefresh / installAction / representedObject / submenu / tileIcon 単体 | ~0〜13KB | 微少（rebuild 全経路の加算成分） |
| nsMenuPlain（item 作って捨て） | 4KB/回 | 単体では小 |

**元凶①修正（このコミット）**: `PowerReader.read()` の Copy/Create 参照（IOPS blob/list・
registry プロパティ辞書×2・キー CFString）を明示 `CFRelease`。`CFRelease` は
platform klib に生成されないため（**のち M24-c で訂正: 生成元は CoreFoundationBase モジュールで
`platform.CoreFoundation.CFRelease` が使える。デフ宣言版も動作に問題なし**）`appservices.def` に
`extern void CFRelease(const void*)` を
宣言してリンク（新規 cinterop 增加なし）。検証: leaks 90/5.2KB→**0**・demo-ps leakcheck
1000 loop PASS・core 246・gui-selftest 22。**idle 傾斜（+3MB/h ≈ 1Hz×KB 台）の主因だった**
ため、本番デプロイ後の傾斜再実測が締めゲート（`footprint -p <pid>` を 1h 間隔で 2 点）。

**AX 系（Accessibility.kt）は後継 M24-c で修正実施（2026-12-28）**: 同じ Create/Copy 置き忘れの
パターンを実コード突合で全箇所確認し、`doc/plan-kn-ax-cfrelease.md` のとおり所有権契約化＋
明示解放で修正（ドラッグ監視のハンドル回しは dispose 対で対応）。成否 path の Δ 実測は
本番デプロイ後の `leaks` 2 点に置く（クローズ条件は M24-c plan のとおり・実機確認待ち）。

**次タスク（M24-b として PROGRESS 登録）**: ① MenuKit: 開くたび rebuild → 署名ゲート
（宣言の可変部分=プレゼン submenu 実態のみ比較、不変なら rebuild せずライブ行再評価だけ）
② 傾斜再実測（修正後ビルド・バッテリー 1Hz 稼働状態で 1h）で ① の効果確認と残傾斜の所在確定

## 傾斜再実測（本番・2026-12-28 13:16→14:16・1 時間・automation フック実施）

同一プロセス（pid 54601・dist kexe mtime 13:07:13 = CF 修正 `cfd3b9d` 入り・再起動無し）で
`footprint -p` 2 点実測: **47MB → 46MB（傾斜 ≈ -1MB/h・phys_footprint_peak も 47MB のまま）**。
修正前の idle 傾斜 **~+3MB/h** に対し有意に小さく、**元凶①（battery 1Hz の CF 参照置き忘れ）
修正の実機確認完了**。注意: 46MB という高めの絶対値は起動直後のインタラクション
（メニュー/設定窓/更新確認）で盛った**高水位の残骸**で、内訳の主体は元凶②の NSMenuItem
生存（heap 実測 56K 個・M24-b の対象）。**傾斜（増え続けるか）が flat になったことが本質の
進歩**。次は ② rebuild 抑制で floor 自体を下げる（M24-b）+ 更新確認結線修正 `677dc0f` の
本番反映（要 `bash scripts/kn-release.sh`・GUI ターミナル）。
