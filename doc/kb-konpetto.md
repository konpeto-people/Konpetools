# kb-konpetto — こんぺっと（デスクトップペット）の落とし穴と実測

出典タスク: M29（`doc/plan-konpetto-desktop-pet.md`・方式裁定は DESIGN D-32）。

## 1. `NSWindowStyleMaskBorderless == 0` — AND 判定不能の罠（2026-12-31 実測）

`KonpettoPanel.selfTestReport` で `mask and NSWindowStyleMaskBorderless != 0` と書いたら
常に **false**（=borderless なしと誤報告）。borderless はマスク値 **0** なので AND で立てられる
ビットがなく、`mask and 0 == 0` が常真になる（「!= 0」なら常偽）。
**borderless の判定は「titled/closable/resizable/miniaturizable の非ゼロビットが立っていないこと」**
で書く。履歴窓の selfTestReport は「titled がないか」を別に書いていたので踏まなかった。

## 2. PNG 加工スクリプト（`scripts/make-konpetto-png.swift`）の行列の罠（実測 2 件）

元絵 `Resources/KonpettoSrc/konpet-source.png`（ユーザー提供・透過済み）→
`Resources/Konpetto/konpetto.png`（512 角）生成中に踏んだ 2 件:

- **中間 CGContext は bytesPerRow を寄せる**: `bytesPerRow: 0` で作ると幅×4 とは限らない
  （行頭对齐パディング）。そこへ素の `cw*4` 前提で行コピーを流し込むと**出力が斜めにスライス**
  した（実測した 512 画像が縞模様になった真因）。回避 = 中間 bitmap を作らず
  **`CGDataProvider(data:)` + `CGImage(bytesPerRow: cw*4)` で直接合成**（行整列を自分に合わせる）。
- **上下反転は二重フリップ**: CGContext の data は「メモリ行0 = CG 空間の下端（画像下端）」で
  読むのが正。px（上端行先頭）をそのまま流し込み、描画側も y 反転 CTM を**足さない**と向きが合う
  （反転 CTM を足すと上下反転した・実測 2 巡目で確定）。
- 元絵の `hasAlpha=yes`・四隅 alpha=0 = **すでに透過**。ビューアで白背景に見えても白抜きの必要は
  ない（`--unwhite` は白背景不透明素材が来たとき用の選択肢として残し）。

## 3. 素材の置き分け（バンドルを太らせない）

- `Resources/KonpettoSrc/konpet-source.png` — 元絵（正）。**バンドルしない**
- `Resources/Konpetto/konpetto.png` — 加工後本番素材。`kn-bundle-shell.sh` / `kn-release.sh` が
  **`Resources/Konpetto` だけ** ditto する（PresentationWeb と同じ作法・1c 行）
- 差し替え運用 = 元絵を差し替えて `swift scripts/make-konpetto-png.swift` 再実行、または
  `konpetto.png` を同名で置換（コア定数 `Konpetto.RESOURCE_DIR/FILE` が唯一の参照口）

## 4. 追尾の入力読みは `NSEvent.mouseLocation`（権限なし）

`NSEvent.mouseLocation` はアクセシビリティ/入力監視**権限なしで読める**（座標問い合わせなだけ）。
グローバルイベント監視 `addGlobalMonitorForEvents(.mouseMoved)` は事件駆動で楽だが、
macOS のバージョンで入力監視の許可が絡む余地があり D-32 で不採用。
ポーリングは 1/30 秒 `.common` Timer（`Konpetto.TICK_SEC`）。**静止時（スナップ距離内）は
setFrame を呼ばない**ので、発火しても「読むだけ」tick が大半（idle gate ≤0.2% の実測は実機運用で確認）。

## 5. `--gui-selftest` で ON 経路を検証する手順（実設定を汚さない）

既定 OFF の機能なので、gui-selftest の既定検査は「非表示・Timer なし」の整合しか通らない。
ON 経路（実窓生成・素材ロード・湧き位置）の headless 検証は:

```bash
defaults write app.konpeto.konpetools konpettoEnabled -bool YES
open Kmp/shell/build/bundle/KonpeShell.app --args --gui-selftest   # 2.5s で自動終了
grep konpetto ~/Library/Logs/KonpeShell/konpeShell.log
defaults delete app.konpeto.konpetools konpettoEnabled             # 既定 OFF に戻す
```

（`konpettoState` の実測: `showing=true timer=true asset=true borderless=true
ignoresMouseEvents=true bgAlpha=0.0 level=3` — 実窓の仕様値がそのまま出る）

## 6. selftest で `&&` 短絡は検査として不十分（教訓）

`settings.konpettoEnabled && konpetto.assetAvailable` と書くと OFF のとき右辺が**評価されず**、
`assetAvailable` の遅延ロードも走らない（初回 `asset=false` と出て素材検査が黙って素通りした）。
検査で副作用付き getter を使いたいときは**短絡せず先に val に取る**。

## 7. 現 macOS の NSTabView は横 segmented control 1 本 — tabPosition は飾り（2026-12-31 実測）

こんぺっと tab 追加で 6 タブになりラベルが横幅に収まらなかった（ユーザー実測）。
「2 列折り返し」は NSTabView に非対応、じゃあ `tabPosition=left`（システム設定風縦並び）と
思ったのが罠だった:

- `tabView.tabPosition = NSLeftTabsBezelBorder`（K/N klib に `NSTabViewLeftTabPosition` は
  **未エクスポート**。同じ値の旧 bezel 定数が唯一の export）をセットすると**getter は左を返す**のに、
  レイアウトは不変。selfTest の subviews プローブ実測:
  `subs=[NSView:(10,33 660x424); NSTabViewSegmentedControl:(11,4 658x24)]` —
  **幅イッパイの横 segmented control 1 本**（contentRect の左 inset は 10px だけ。縦リストなら
  ~140px 食うはず）。現 macOS（Big Sur 以降）の NSTabView はタブを等分セグメント描画に
  統一されており、tabPosition は見た目に効かない。
- 等分幅 = tabView 幅 ÷ タブ数なので、**窓を太らせても 10 字ラベルは切り詰められる**。
  対策は **ラベル短縮**（履歴/タイル/メニュー/プレゼン/こんぺっと/ヘルプ）が最小。
  縦サイドバーが欲しいなら NSTabViewController(segmentStyle=sidebar) か自作リストの再構築になる。
- **教訓**: 「プロパティの read-back が通る」≠「レイアウトに反映された」。AppKit の見た目は
  **subviews の frame を読むプローブ**で確かめる（`subs=[...]` は selfTestReport に常設済み）。
  ラベル文言は `settingsTabLayout` gate が `"履歴/タイル/メニュー/プレゼン/こんぺっと/ヘルプ"`
  をピン留めし、長名への逆戻り（＝また切られる）を防ぐ。

## 8. 常時表示時のメモリ実測（2026-12-31・短時間スモーク + 長期サンプラ常設）

`dist/KonpeTools.app`（0.10.2・本番 ID）にこんぺっと ON のまま 10 秒間隔で RSS を採った
（47 サンプル ≈ 8 分。うち 60 秒は `CGEvent(mouseMoved)` でカーソルを周回させ、
追従→setFrame の最悪路を回した）:

- **RSS base=116,400KB / max=116,400KB / end=113,808KB・delta=-2,592KB** —
  増加なし（末尾でむしろ減少 = K/N GC が返した）。この窓ではリーク兆候なし。
- 採ったプロセスは常駐本体そのもの（クリップボード記録・バッテリー等込みの数字）。
  こんぺっと単体の寄与は「96pt 透明窓 1 枚 + NSImage 1 枚 + Timer 1 本」なので、
  この平坦さは妥当。計測中に ON/OFF 2 往復も同居したが段差は残らなかった。
- **恒久計測**: `~/Library/Logs/KonpeShell/konpetto-mem-long.csv` に 5 分間隔・48 時間で
  `UTC時刻,PID,rssKB,threads` を追記するサンプラを常設。**nohup 版はセッション後片付けで
  消滅**（初回サンプルも残らず・実測 2026-12-31）→ automation の shell アクション
  （5 分 every・48h expiry）に作り直した。恒久監視は nohup でなく automation でやる。
  傾向を見る: `tail` / rssKB 列の推移。threads が増え続けたら Timer/ウィンドウの
  Lifecycle 側を疑う指針になる。
- **教訓**: 常駐 UI のリーク疑いは `ps -o rss=` の時系列で足りる。カーソルを自動周回させて
  追尾経路（tick ごとに坐标計算・動いた時だけ setFrame）を回してから測るのが効く。
- **最終結果（automation で 2027-01-02 14:00 収集・48h 予定の 40h ぶん 488 サンプル）**:
  単一プロセス（pid 49907）で 40.1 時間連続、欠測ゼロ・再起動ゼロ・threads 7 一定。
  RSS は 64.6MB（A/B 直後）→ +12h で 21〜23MB の床に**収束**し、以後 28 時間は 26〜28MB で
  横ばい（回帰勾配 **-740KB/時** ＝減少方向）。**判定: リークなし**。夜間の自然減は
  K/N GC のアイドル時返却。常駐こんぺっと（ON 張り付き）の実測コストはこの床に 포함済みで
  区別不要（A/B 差分 +0.47MB）。恒久サンプラは 1/2 21:31 失効で自動終了。
