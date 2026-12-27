# ロールバック runbook: K/N 本番 → Swift 正（P3-S6）

**状態（2026-12-27 更新）**: 本番常駐は K/N 産。**リポジトリから Swift ソースは退役済み**
（`doc/plan-kmp-swift-retire.md`）で、再建は git タグ `v0.7.0` から行う。本機には運良く
実体が残っている:

- LaunchAgent: `~/Library/LaunchAgents/app.konpeto.konpetools.plist` →
  `/Users/konpeto/github/konpetools/dist/KonpeTools.app/Contents/MacOS/KonpeTools`
- 旧 Swift 版 plist: 同ディレクトリの **`app.konpeto.konpetools.plist.prev`**（S4 切替時に
  facade が自動退避。ProgramArguments は `build/Build/Products/Release/KonpeTools.app/...`）
- Swift .app 実体（本機のみ）: `build/Build/Products/Release/KonpeTools.app`（正式署名・
  同 bundle ID/team）
- 設定・履歴は**同一 plist / 同一 store** にあるため版をまたいでそのまま読める
  （引き継ぎ作業は不要・S1/S3 で実証済み）

> **実測免除の注記（ユーザー裁定 2026-12-27）**: この手順は**未実行**。S4 で通った
> 経路の逆順として書き起こしたもの。いざ実行するときは 1 手順ずつ確認しながら行うこと。
> TCC（アクセシビリティ）は同 ID/team の Swift 版なら継承される見込みだが未実測
> （S3 で実証したのは Swift→K/N 方向のみ）。剥がれていたらシステム設定で再許可。

## ロールバック手順

```bash
# 0) 前提: 同時併走は禁止（同一 bundle ID・ホットキー衝突）。K/N 版を先に終了
kill -TERM "$(pgrep -x KonpeTools)"

# 1) plist を Swift 版へ復元（.prev を戻す。K/N 版 plist は退避で残す）
cd ~/Library/LaunchAgents
cp app.konpeto.konpetools.plist app.konpeto.konpetools.plist.kn.bak
cp app.konpeto.konpetools.plist.prev app.konpeto.konpetools.plist

# 2) launchctl 再読込（bootout の失敗は無視してよい=未登録の場合）
launchctl bootout "gui/$(id -u)/app.konpeto.konpetools" 2>/dev/null
launchctl bootstrap "gui/$(id -u)" ~/Library/LaunchAgents/app.konpeto.konpetools.plist

# 3) 起動して確認（RunAtLoad なので bootstrap でそのまま立つ）
launchctl print "gui/$(id -u)/app.konpeto.konpetools" | grep -E "path|program|state"
pgrep -xl KonpeTools
```

**確認項目**: メニューバーに出る / ⌥⌘V で履歴窓（中身は之前的そのまま）/ タイルショートカット
/ 設定値が Swift 版時代どおり。剥がれていたら TCC 再許可（システム設定 > プライバシーとセキュリティ > アクセシビリティ）。

### Swift .app 実体が無いとき（別機械・本機の build/ を消した）— **主経路: git タグ再建**

Swift ソースは退役したので、正式署名付き Swift 版の再生成はタグ `v0.7.0`（退役前の最終
状態・`scripts/build.sh` もタグ側に存在）から行う。**GUI ターミナル**で:

```bash
cd ~/github/konpetools
git worktree add ../konpetools-v070 v0.7.0   # タグから退役前ツリーを展開
cd ../konpetools-v070 && ./scripts/build.sh Release
# → build/Build/Products/Release/KonpeTools.app（同 ID/team なので TCC は維持される見込み）
```

このパスを LaunchAgent の ProgramArguments に設定して（上記 1)〜3)、plist のパスを実態に
合わせる）、`launchctl bootstrap` で反映。plist.prev が無い機械では新規 plist を書く
（Label=`app.konpeto.konpetools`・RunAtLoad=true・KeepAlive なし・D-12）。

## 前方復旧（Swift → K/N に戻す）

手動 plist 編集でもよいが、**K/N 版の設定窓で「ログイン時起動」を OFF→ON** が正統経路
（facade が plist を K/N パスへ書き直し、現行 plist を `.prev` に更新する・S4 と同じ）。

```bash
open ~/github/konpetools/dist/KonpeTools.app
# → 設定窓（⌘,）でログイン時起動 ON → launchctl print で program が dist/ になることを確認
```

## 副次効果の注意

- ロールバック中はそのうち Updater も Swift 正になり、Release の Swift 産 zip を拾う
  自然な流れになる（Updater 裁定①の制約は K/N 本番が生きている間の話）
- K/N 本番を止めたら**観測ウィンドウは中断**（再開したければ再切替後あらためて 1 週間）
