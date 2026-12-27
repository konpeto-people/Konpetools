# KonpeTools

macOS 常駐の**自前ユーティリティ・スイーツアプリ**。メニューバーアイコン 1 個・
権限 1 セット・LaunchAgent 1 本に、自作ユーティリティをモジュールとして集約する。

- **クリップボード履歴**: 裏でテキスト履歴を記録。⌘⌥V で履歴を出して選ぶと
  そのまま入力欄に入る（⌘V 自動送出。権限が無い環境では戻すだけ）
- **ウィンドウタイル**: 既定で ⌘←/→ 左右半分（連打でディスプレイ間も周回）・⌘⌃←/→ 上 1/4・⌘⇧←/→ 下 1/4・⌘↑ 最大化↔復元。
  **キーは設定画面の「タイルショートカット」タブで変更可**。
  タイル済み窓をドラッグするとドラッグ中に浮元のサイズへ戻る。
  ⚠ ⌘ 系はグローバル奪取のため、そのキーのテキスト編集操作（行頭/行末・範囲選択等）は
  全アプリで使えなくなる（自覚済の選択。`doc/DESIGN.md` D-13）

**外部依存ゼロ・ネイティブ API だけ。軽量と安定を最優先。**

## 構成

| 置き | 役割 |
|---|---|
| `Kmp/core` | 共有コア（Kotlin/Native）。OS 非依存。platform.* を import しない |
| `Kmp/bind` | OS 相互運用層（Carbon ホットキー / AX / IOKit / socket） |
| `Kmp/ui` / `Kmp/shell` | AppKit 部品 / 常駐本体（メニュー・履歴窓・設定・プレゼン） |
| `KonpeTools.xcodeproj` | **版数アンカー専用**（Release drafter が `MARKETING_VERSION` を bump） |
| `doc/` | 設計・進捗・計画・知見（`PROGRESS.md` がハブ） |

旧 Swift 実装（`Sources/`・`Core/`）は退役済み。履歴は git タグ（`v0.7.0` まで）にあり、
再建は `doc/runbook-kn-rollback.md` の git タグ経路で行う。

## ビルド / 実行

**本番ビルド（正式署名）は K/N 産。GUI セッション（Terminal.app）で `bash scripts/kn-release.sh`**
（開発シェルは login 鍵束を使えない。知見: `doc/kb-signing-tcc.md`）。
`dist/KonpeTools.app` と配布用 zip（`dist/KonpeTools-X.Y.Z-Release.zip`）が出る。

```bash
# コアテスト（唯一のユニットテスト口）
cd Kmp && ./gradlew :core:macosArm64Test --no-daemon

# 開発ビルド（demo ID バンドル・署名不要で開発シェル可）
./gradlew :shell:linkKonpeShellDebugExecutableMacosArm64 --no-daemon
bash ../../scripts/kn-bundle-shell.sh

# 起動（LSUIElement。Dock には出ずメニューバーにアイコンが出る）
open dist/KonpeTools.app
```

## 状態

M8 まで実装。クリップボード履歴は「⌘⌥V → 選ぶ → **自動で入力**」、
ウィンドウタイルは「⌘ 矢印系で半分/4 隅/最大化（キーは設定画面で変更可）・ドラッグで浮元へ」
（権限取得済・2026-12-19 実機）。LaunchAgent で常駐・Release zip で他 Mac へ配布可。
**2026-12-27 の P3 cutover で本番常駐は Kotlin/Native 産（`app.konpeto.konpetools` を
同一 ID/team で維持したまま差し替え・TCC 権限は継承）**。旧 Swift 実装は退役（履歴は
git タグ）。交接の経緯とロールバック手順は `doc/plan-kmp-p3-cutover.md` /
`doc/runbook-kn-rollback.md`。以降は `doc/PROGRESS.md` を見る。

## リリースの流儀

開発はブランチ → PR（`fix/…` `feature/…` 等の prefixes で semver ラベル自動付与）。
マージで GitHub が版数を採番し、配布 zip はローカル署名ビルドで添付する。
細目: `AGENTS.md`「リリース」/ `doc/kb-release-drafter.md`。

**ドラフト Release → アップロード**（PR マージ後、この順）:

1. **bump を受け取る**: Release workflow がドラフトを更新し、pbxproj の
   `MARKETING_VERSION` を bump するコミットを main に入れる。`git pull` で取る
   （取らないとビルドの版数＝zip 名がタグとズレる）
2. **Publish**: 人が Releases 画面でドラフト `vX.Y.Z` を Publish（ここでタグ確定。GitHub はビルドしない）
3. **署名 Release ビルド**（**GUI セッションの Terminal.app で**。開発シェルは login 鍵束が使えない）:

   ```bash
   git checkout main && git pull   # bump コミット入りを実行する
   bash scripts/kn-release.sh      # → dist/KonpeTools-X.Y.Z-Release.zip（K/N 産）
   ```

   **zip は必ず K/N 産を添付する**（Updater 裁定①: K/N の updater はチェックまで・
   適用は人運用。添付ミスがそのまま配布になるため手順遵守が安全側）

4. **Release へ添付**:

   ```bash
   gh release upload vX.Y.Z dist/KonpeTools-X.Y.Z-Release.zip --clobber
   ```

配布先は quarantine の付かない経路（AirDrop / scp）限定・未公証（`doc/kb-signing-tcc.md`）。
