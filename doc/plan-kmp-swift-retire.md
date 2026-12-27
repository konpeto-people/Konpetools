# 計画: Swift ソース退役 — コードベースの単一真実化（M22・P3 後続）

作成: 2026-12-27 / 承認待ち → ユーザー方針承認済（「やる。progress-flow に従い plan を作ってから実行」）

## 目的

- P3 cutover 完了に伴い、**fallback としての Swift ソースをリポジトリから退役**させ、
  「Swift 正 + K/N」の併走（コードベース元の 3.45 倍）を解消し **Kotlin のみ 21,334 行
  （元の 2.37 倍）へ着地する**（数値は git 追跡ファイルの実測。main 16,708 + テスト 4,626。
  当初見積 22,074 は main 内 `SelfTest` ファイルの二重計上）
- ロールバック根拠は git に移す: `v0.7.0` タグ（または merge 前 main）から
  `git checkout v0.7.0 && ./scripts/build.sh Release` で再建すればよい。同一 bundle ID/team
  なので **TCC は維持されたまま戻せる**（S3 実証の逆方向）。加えてこの機械の実体
  （`dist/`・`build/`・`.plist.prev`）は本変更で消さない
- 「常時起動できる比較正」は失うが、比較が必要になったらタグから再ビルドすれば足りる

## 削除境界

**消す**:
- `Sources/`（AppKit シェル 36 ファイルの本体側）・`Core/`（Swift Package + テスト 11 ファイル）
- `scripts/build.sh`（Swift ビルド脚本。rollback 時はタグ側に存在するので失われない）

**消さない（生存確認済の依存）**:
- `Resources/Info.plist` — kn-release.sh が本番 Info.plist のキー構成源として使用
- `Resources/PresentationWeb` — **K/N 本番バンドルが ditto で同梱するプレゼンフロント**
  （kn-bundle-shell.sh / kn-release.sh・実行時 PresentationRuntime/Serve も参照）
- `scripts/lt-check/check-qr-decode.swift` — check-api.sh が `swift` で実行する検査部品
  （製品コードではなく検査台。1 ファイルは許容）
- `KonpeTools.xcodeproj` — **版数アンカー**。Release drafter が `MARKETING_VERSION` を
  text bump する仕組みと `kn-release.sh` の版数単一ソースが pbxproj 依存のため温存
  （以後誰も xcodebuild しない。synchronized folder group なのでファイル欠損を許容）
- `.github/` — bump/drafter 機構無変更。guidance 文言のみ kn-release.sh に更新
- `scripts/` 残り（kn-*・measure-load・check-web-artifact・lt-check）— K/N 運用側

## 手順

1. plan md 本ファイルを登録（PROGRESS 関連ドキュメント）→ コミット
2. `git rm -r Sources Core scripts/build.sh`
3. 文言追随: `.github/release-drafter.yml`（Publish 後 guidance）・
   `.github/workflows/release.yml`（ヘッダコメント）・`scripts/measure-load.sh`（usage
   コメントの Swift 起動例）・`scripts/kn-bundle.sh`（旧記述があれば）
4. 運用ドキュメント更新:
   - `AGENTS.md`: 配置表（Core//Sources//Xcode プロジェクトの行を退役説明に差し替え・
     `Kmp/` 追記）・ビルド/テスト（xcodebuild 検証と swift test を削除）*・署名節の
     build.sh 参照・コメント規則 AppKit 行は K/N 実態へ
     （*設計規則の `Utility`/HotKeyCenter 記述は K/N 側の実体表現へ最小修正）
   - `README.md`: 配置表・状態（「正として保持」→「退役・履歴は git タグ」）・リリース guidance
   - `doc/runbook-kn-rollback.md`: 「実体消失時」の再ビルド経路を**主経路**に昇格
     （git tag v0.7.0 再建。スクリプトはタグから復元される旨）
5. 検証ゲート（全走）: K/N `:core:macosArm64Test` 246/0・gui-selftest 21・clip-selftest 2・
   check-api 180/0・serve-drift OK・`bash scripts/kn-release.sh --check`（版数アンカー生存確認）
6. 記録: `doc/plan-kmp-p3-cutover.md` S5/S6 に追記、`doc/PROGRESS.md` M22 更新、
   PR 報告書の数字（Swift 残存 0%・着地 22,074 行）を書き換えてユーザーに再提示

## 完了条件

- ツリーに `.swift` が検査台 1 ファイル以外ゼロ・`Sources/`/`Core/`/`build.sh` 不在
- 全ゲート緑（K/N 産は無変更のはず。退行したら即原因調査）
- `--check` 緑（pbxproj 版数アンカー + Resources/Info.plist 生存の実証）
- AGENTS/README/runbook に退役後の運用が正しい（build.sh 参照が残っていない）
- **✅ はユーザーの実機/PR 数字確認を受けてから**

## 実行記録（2026-12-27・司会）

- 削除実行: `git rm -r Sources Core scripts/build.sh`（Swift 47 ファイル 9,016 行 + build.sh）
- 文言追随: release.yml / release-drafter.yml の guidance を `kn-release.sh` へ、
  measure-load.sh usage、check-start.ts コメント
- AGENTS.md（配置表 Kmp 化・退役注記・ビルド/テストから xcodebuild/swift test 削除・
  Updater 裁定①を「チェックまで/適用は人運用」へ更新・設計規則を Kmp モジュール表現へ）・
  README（構成/状態/リリース）更新
- runbook: 「git タグ v0.7.0 再建」を主経路に昇格（`git worktree add … v0.7.0` から
  `./scripts/build.sh Release`。タグに脚本ごと存在すること確認済）
- **ゲート全緑**: core **246/0**・gui-selftest **21**・clip-selftest **2**・check-api **180/0**・
  `kn-release.sh --check` 緑（pbxproj 版数アンカー + Resources/Info.plist 生存実証）・
  serve-drift OK。`.swift` 残存は検査台 `check-qr-decode.swift` 1 個のみ（設計どおり）
- 本番（dist/ K/N・LaunchAgent・TCC）には本変更は触れない。観測ウィンドウ継続

**ステータス: 実行完了・✅ はユーザー確認（PR 数字・実機は無変更のはず）待ち**

## リスク

| リスク | 緩和 |
|---|---|
| K/N が実依存するファイルを誤消し | 境界調査済（grep）・`--check`/gui/check-api が実行時参照を検出 |
| CI が赤くなる | .github に swift ビルド/テストなし（guidance コメントのみ・文言更新で解消） |
| ロールバック不能 | タグ再建経路 + 本機実体保持（dist///.prev を消さない）。runbook 更新 |
| pbxproj 孤立で混乱 | 「版数アンカー専用」の注記を pbxproj に変えられる場所が無いので AGENTS/runbook に明記 |
| 観測期間中に正の比較実行が必要 | タグから再ビルド（数分）。`build/` の現物実体はそのままで比較可 |
