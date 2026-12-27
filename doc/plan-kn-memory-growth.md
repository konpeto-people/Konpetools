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
| PowerReader（battery 1s の主 suspect 候補） | console leakcheck | **50,000 loop で resident diff -144KB**（リーク無し。CF 自動 RC の再確認） |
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
