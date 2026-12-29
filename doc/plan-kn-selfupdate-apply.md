# 計画: 本番自己アップデートの復活（K25・P3-S5「Updater 裁定①」を D-23 で覆す）

作成: 2026-12-28 / 起源: ユーザー実機報告「Release に zip を置いたのに『今アップデート』が
**本番バンドルパス…常に拒否（demo 領域外）／現行版のまま継続します**で失敗する」。
Swift era（`v0.7.0:Sources/Updater.swift`）では動いていた機能が、K/N 移植時に
「適用経路を作らない設計決定」（P3-S5・裁定①）で意図的に塞がれていた。
**ユーザー裁定: 当該裁定を即刻削除し、自己アップデートを復活せよ**（2026-12-28）。
→ 設計変更として **D-23** を DESIGN.md に登録し、AGENTS.md の裁定① paragraph を差し替える。

## 現状の欠落（正 Swift との差分実査）

| 機能 | 正（Swift Updater.swift） | K/N 現在 | 手当て |
|---|---|---|---|
| 確認（fetch/decide/文案） | 動作 | **動作済**（今回の失敗はチェック成功後に適用が拒否されたもの） | 不要 |
| download→unzip→検証3段（版数/codesign strict/TeamID） | apply 内・背景 | `UpdateModule.applyUpdate` に実装済（dryRun 既定） | dryRun=false 経路を開く |
| 差し替えスクリプト（旧 pid 終了待ち→mv 二段→復元フォールバック→open 再起動→log） | spawnSwapScript | `BindUpdate.renderSwapScript` に**再現済** | 不要 |
| **切り離し実行**（アプリ終了後もスクリプト生存） | `Process.run()` を wait しない | 無し（popen 同期実行のみ） | `installSwap(detached=true)`: `sh -c 'nohup /bin/sh <apply.sh> >/dev/null 2>&1 &'`（パスの `'` は既存ガードで拒否済のため素で埋め込み可） |
| **本番名パス拒否** | 概念なし（自 bundle へ適用） | `installSwap` が `KonpeTools.app` を dryRun/実モード**常に拒否** | **削除**（裁定①の廃止）。クォート/staged 不在/残骸 prefix ガードは維持 |
| メニュー「今アップデート」→適用→terminate | downloadAndApply→ Applied で `NSApp.terminate`（busy 握ったまま） | dryRun 呼び→ Rejected アラート | `applyUpdateAsync`（背景化・waitPid=自 pid・relaunch=true・detached）→ Applied で既存 `quit()` 経路へ |

## 手順

1. **D-23 登録**（DESIGN.md）+ AGENTS.md「Updater 裁定①」paragraph 差し替え
   （「適用は人運用に収束」→「今アップデートで本番自己適用。zip は K/N 産必須・検証3段が安全装置、は不変」）
2. **bind `Update.kt`**: `installSwap` の本番名拒否を削除 + `detached` パラメータ（nohup 背景実行）。
   `isProductionBundlePath` は拒否用途が消えるため削除（`PRODUCTION_BUNDLE_NAME` は staged 名として維持）。
   ヘッダ安全装置記述を更新（**検証3段・クォート拒否・残骸 prefix ガードは維持**＝安全装置の本体は署名検証であって名前拒否ではない）
3. **shell `UpdateModule.kt`**:
   - `applyUpdate` に `detached` 透過。`!dryRun` 時は本番と同じ bundle 隣 workDir の親を掃引（正 Updater と同形。
     `removeUpdateDebris` の prefix ガード二重防御はそのまま）
   - `applyUpdateAsync(target, bundlePath, onDone)`: manualCheckAsync と同じ busy 握り span（handoff は
     **コールバック同期中に取る**）→ `Dispatchers.Default` で download/検証/swap 発火 → メイン復帰。
     detached 実適用が成功したら busy を握ったまま（正 U-2「terminate まで握る」）
   - selftest: 「本番名 dryRun 拒否」golden を**反転**（staged 実在の `/tmp` 内 `KonpeTools.app` 宛 dryRun → Planned）+
     detached 発火 golden（apply.sh が背景で走り log に swap begin/ok が増えるのを ≤5s ポーリング）
4. **shell `ShellApplication.kt`**: 「今アップデート」→ `applyUpdateAsync`（自 bundle 路径・
   waitPid=getpid・relaunch=true）。Applied → ログ+`quit()`（スクリプトが終了を待って差し替え→open 再起動）。
   Failed/Rejected → 従来「アップデートに失敗しました」文面（**この文面は真の失敗専用になる**）
5. **検証台**: bind `UpdateDemo` の「本番パス常に拒否」golden を新挙動へ更新（拒否理由は名前ではなくなる）。
   `demo-update.sh` フェイク実適用（既存緑）+ 新規 detached golden。core/ui テスト・gui-selftest・audit 緑
6. **実機クローズ（ユーザー）**: 新版を Release に上げてデプロイ →「今アップデート」→
   自動で新版が起動する（`.konpetools-update.log` に `swap ok`/`relaunch ok`）→ TCC 権限維持確認 → ✅
7. 知見: kb-kotlin-native §14（popen+nohup 切り離し・swap 中に LaunchAgent が居た場合の競合・
   TCC は bundle ID+署名で差し替え後も維持）+ PROGRESS 参照

## 完了条件

- 「今アップデート」で本番 bundle が差し替わり再起動する（実機確認）＝裁定①時代の拒否文面が二度と出ない
- 検証3段（版数/codesign/TeamID）いずれも落ちたら**差し替え前に中断**して従来失敗文面（フェイルセーフ不変）
- 自動検証緑（selftest golden 反転込み・demo-update.sh・gui-selftest・audit）
- D-23 登録・AGENTS/裁定文書の差し替え・kb §14・PROGRESS 参照

## リスク

| リスク | 緩和 |
|---|---|
| 差し替え中にアプリが消える | スクリプトの復元フォールバック（正と同じ: 退避に成功した場合だけ戻す）＋ log 常時。最悪も dist 復旧可能 |
| 化け zip の適用 | 検証3段（署名が完全性検証の本番方針のまま）。TeamID=`5VYPKFVQYU` 行頭一致。AGENTS「zip は K/N 産必須」警告は残す |
| TCC 権限消失 | 差し替えは**同一 bundle ID + 同一署名**の bundle 内容置換。TCC は ID 紐付なので維持（実機で貼付権限表示を確認してクローズ） |
| LaunchAgent 常駐機の再起動競合 | 現状本番 plist 未インストール（`installed=false` 実測）で `open` が再起動主経路。KeepAlive 併用時は二重起動しない（同 bundle の open は既存实例を起動するのみ）。kb §14 に正直記録 |
| busy ハンドオフの取り逃し（二重適用） | handoff は manualCheckAsync コールバック**同期中**に完了させる設計。selftest で二重発火防止を確認 |

## 実施結果（2026-12-29・✅ クローズ）

- 自動検証: demo-update GREEN（bind 22/0・update-module 36/0・detached golden 込）・core 246/ui 23・
  gui-selftest 24・audit OK。detached 発火は macOS nohup の exec 前失敗（exit 127・実測）により
  素の `&` 孤児化へ切替（知見 kb-kotlin-native §14）
- **実機（ユーザー・2026-12-29 OK）**: 新コードを古版数に刻んでインストール（ダウングレード刻み・
  手順は kb-kotlin-native §14）→ メニュー「アップデートを確認…」→「今アップデート」→
  検証3段 → 切り離し swap → 新版が自動起動 + TCC 権限維持（⌥⌘V・履歴窓そのまま）→ 完了条件全項目確認
