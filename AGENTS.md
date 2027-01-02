# リポジトリ配置

| 置き | 役割 |
|---|---|
| `Kmp/core` | **OS 非依存の共有コア**（Kotlin/Native・commonMain）。platform.* を import しない |
| `Kmp/bind` | **OS 相互運用層**。Carbon ホットキー / AX / IOKit / socket の cinterop・facade |
| `Kmp/ui` | AppKit 部品（K/N interop 経由）。履歴窓・設定窓・メニュー部品 |
| `Kmp/shell` | 常駐本体（メニュー・結線・プレゼン `--lt-serve`・gui-selftest） |
| `Resources/Info.plist` | 本番 Info.plist キー構成（`kn-release.sh` が組立。`LSUIElement`） |
| `Resources/PresentationWeb` | プレゼンフロント成果物。**K/N バンドルに同梱**（check-web-artifact で検証）。再ビルドは Gradle `:web`（`syncEmbeddedDist`）のみ。React era ソース `Web/presentation` は退役（M26 P5・bun は lt-check のみ） |
| `KonpeTools.xcodeproj` | **版数アンカー専用**。Release drafter が `MARKETING_VERSION` を bump する。以後 xcodebuild しない |
| `doc/DESIGN.md` | 設計と選定記録 `D-*`。**判断はここに書く** |
| `doc/PROGRESS.md` | 進捗のハブ。タスク表と関連ドキュメントのみ（知見の詳細は書かない） |
| `doc/plan-*.md` | 実装前の計画（目的 / 手順 / 完了条件 / リスク）。着手前に作る |
| `doc/kb-*.md` / `doc/feasibility-*.md` | 知見・調査。PROGRESS の「関連ドキュメント」に必ず登録する |

> **Swift 製品コードは退役した**（2026-12-27・`doc/plan-kmp-swift-retire.md`）。
> 旧 `Sources/`・`Core/`・`scripts/build.sh` は git 履歴（タグ `v0.7.0` まで）に存在。
> 再建が必要なとき（ロールバック等）は `doc/runbook-kn-rollback.md` の git タグ経路。
> 旧知見 `doc/kb-xcodeproj.md` 等は「歴史」読みで残す

# ビルド / テスト

- **本番ビルド（正式署名・K/N 産）**: **GUI セッション
  （Terminal.app）で `bash scripts/kn-release.sh`**。成果物 `dist/KonpeTools.app`
  （本番 ID・TeamIdentifier アサート済み）+ `dist/KonpeTools-X.Y.Z-Release.zip`
  （版数の単一ソースは pbxproj `MARKETING_VERSION`。同名 zip が既存なら `-kn` 退避名）。
   開発シェルでは署名 identity が無いため即停止する（罠は `doc/kb-signing-tcc.md` §5 §6）
- 開発ビルド（開発シェルで可）: `cd Kmp && ./gradlew :shell:linkKonpeShellDebugExecutableMacosArm64 --no-daemon`
  → `bash scripts/kn-bundle-shell.sh`（demo ID バンドル・**Debug kexe を積む**教訓）
- **ユニットテスト口は K/N のみ**: `cd Kmp && ./gradlew :core:macosArm64Test :ui:macosArm64Test :contract:macosArm64Test --no-daemon`
  （ui は部品検査 `UiComponentsSelfTest`・K23-4 T2 で ui/demo SelfTest から移管。
  contract は EVT golden 込・M26 P2 で追加）。
  gui-selftest は `open <バンドル> --args --gui-selftest`（ログ `~/Library/Logs/KonpeShell/`）。
  bind 検査台は `Kmp/bind/scripts/demo-*.sh`（`macosArm64Demo` 隔離ソースセット・K23-4 T3）。
  系呼び境界監査: `bash scripts/audit-shell-syscalls.sh`（製品コードの非 UI 系呼び直呼び=宣言済み例外のみ。K23-4 T4）
- **依存脆弱性スキャン（手元実行のみ・D-31）**: `cd Kmp && ./gradlew audit`（osv-scanner・
  コミット済み `gradle.lockfile` を OSV と突き合わせる）。**依存を上げたら必ず同じ起動で
  `./gradlew build --write-locks` して各モジュールの `gradle.lockfile` を同コミット**
  （忘れると**新依存は STRICT でビルドが落ち**、**バージョン上げはロック優先で黙って不発**。
  ロック対象はアプリの compile/runtime classpath のみ・落とし穴は `doc/kb-gradle-audit.md`）。
  CI・hook には繋がない（ネットワーク必須のため）
- プレゼン検査台（`scripts/lt-check/`・bun/python3 前提。実行口と依存 runtime）:
  - `bash scripts/lt-check/check-api.sh` — API 黒箱。`--lt-serve` を**新しい LOG ファイル**へ
    出してから `BASE=... LOG=... bash ...`（ヘッダに例。curl 完結 + python3。`timeout` 不要）
  - `bun scripts/lt-check/check-start.ts` — 起動/funnel/終了の Lifecycle 台（偽 tailscale/pmset を
    差し替えて決定的に検証）。bun 必須
  - `bun scripts/lt-check/check-browser.ts <司会URL>` — 司会モーダルのブラウザ検査。
    **Terminal.app の GUI セッション**で実行（Chrome の CDP 起動が開発シェルから不可）
  - `bash scripts/check-web-artifact.sh` — コミット済みフロント成果物（`Resources/PresentationWeb`）の
    再ビルド差分検証（中身は konpetolin 規約プラグイン `:web:checkEmbeddedDist` へ委譲・bun 不要。
    更新は `:web:syncEmbeddedDist`、契約は konpetolin `doc/kb-embed-mode.md`）
- 起動: `open dist/KonpeTools.app`（本番）または demo バンドル（LSUIElement。終了はメニューバーメニューから）

# リリース（PR ラベル採番・D-14）

開発はブランチ → PR → merge。ブランチ名で semver ラベルが
自動付与され（`fix/… chore/…` → patch・`feature/…` → minor・`docs/…` → 採番除外）、
merge 時に GitHub Actions が次の版を採番して **pbxproj の `MARKETING_VERSION` を bump** し、
ドラフト Release を更新する（P13・2026-12-30〜: `release.yml` は**生成物**の thin caller で、
`Konpetolin/.github/workflows/release-lib.yml@v0.2.8` を呼ぶ（ピン=konpetolin の published Release タグ・
§9-6 改訂。CI の tool checkout には同じ値が `tool-ref` で自動で乗る）。リリース設定の正は
`konpetolin-release.yml`・更新は「正を編集 → `releaseYmlRender` で再生成」・親 plan §11）。
main 直 push も「外部変更」として採番に数えられる（kb-release-drafter）ので、原則 PR に乗せる。

1. （作成時）PR に採番根拠のラベル。無いと `PR Labels` check が赤くなる
2. merge → `Release` workflow が pbxproj bump + ドラフト更新（ビルドはしない）
3. **人が** Releases 画面で Publish（ここでタグ `vX.Y.Z` 確定）
4. GUI ターミナルで `bash scripts/kn-release.sh`（zip 名は pbxproj の版数＝タグと一致・**K/N 産**）
5. `gh release upload vX.Y.Z dist/KonpeTools-X.Y.Z-Release.zip --clobber`

**Updater 裁定改訂②（D-23・2026-12-28・ユーザー裁定で裁定①「チェックまで」を廃止）**: K/N の
updater は**本番自己適用あり**（「今アップデート」→ 検証3段 → 切り離しスクリプトで差し替え →
自動再起動。Swift era と同じ挙動を K/N で復活。`doc/plan-kn-selfupdate-apply.md`）。安全装置の本体は
**版数一致 + codesign --strict + TeamID 行頭一致**（名前による一律拒否ではない）。したがって
**Releases に添付する zip は必ず K/N 産にすること**。
Swift 産 zip が最新として残ると、過去の実体が拾ってしまう余地が残る（手順の遵守が安全側）

ビルドが GitHub Actions でできないのは正式署名が login 鍵束を要するため（kb-signing-tcc）。
`CURRENT_PROJECT_VERSION` は bump しない（App Store 配布なし）。

# 設計規則

- **依存方向は shell → ui/bind → core の一方向だけ**（旧 D-7 の境界を Kmp モジュールで
  継承）。core は platform.* を import しない（将来の iPad シェルが同じ core を引くための
  境界。崩したら境界が死ぬ）
- **外部依存は JetBrains 公式ライブラリのみ可**（D-22・2026-12-27 に「原則入れない」から
  緩和。例: `kotlinx.coroutines`）。システム API は `platform.*` klib / 既存の facade を先に
  当たる。導入は 1 ライブラリごとに評価し footprint/CPU ゲート再実測を必須とする
  （第三方・ネイティブバイナリ同梱物は依然禁止。D-1 / D-4 / D-5 / D-6 の却下理由は
  `doc/DESIGN.md` にある。自作 cinterop は Carbon 1 個までと実測済み）
- 新しい機能はモジュール単位で出す（メニュー・ホットキー・設定の出稿単位）。
  既存モジュール同士は direct import せず core の型 / protocol 経由でやり取りする
  （D-9 のクラッシュ波及緩和）
- **系呼びの境界（K23-4 T4 基準）**: UI (AppKit/Cocoa) は shell/ui から直呼びしてよい。
  **非 UI のシステム呼び（socket/net・プロセス・launchctl・IOKit 等）は bind/core の
  facade / 既存プリミティブ経由**に寄せる（例: `getifaddrs` → bind `NetworkInfo`、
  popen launchctl → core `Process`）。散在すると検査・権限・移植境界が見えなくなるため
- ホットキーは **`HotKeyCenter` 1 個で全モジュール分を一元管理**する。各モジュールが
  勝手に Carbon レジスタしない（衝突検出のため）
- **funnel 禁止不変（司会・エージェント全員の絶対遵守）**: この機械の `tailscale serve` は
  本番稼働中。**実 `tailscale serve/funnel` の実行・有効化・変更をいかなるスクリプト/検証/
  作業でも行ってはならない**（funnel 検証は必ず偽バイナリ + `command -v` アサートで行う・
  kb-kotlin-native §9）。**全ラウンドの終わりに `tailscale serve status` の読み取りのみで
  drift 検査**（`(funnel)` ハンドラが出たら DRIFT=即時停止・報告、**自己修復しない**。
  https://*.ts.net URL だけでは DRIFT と判定しない — serve でも出る為誤検出の実測あり）
- 保存場所・件数上限・ポーリング間隔等は**散在リテラルにせず core の既定値に集める**

# コーディング規約（Kotlin・`kotlin-code-style`）

- Kotlin の新規実装・変更・リファクタリング・レビューは
  **`kotlin-code-style` スキル（`~/.config/opencode/skills/kotlin-code-style`）に従う**。要旨:
  - クラス・関数・プロパティに**日本語 KDoc**（実装の言い換えでなく意図と役割。
    `@param` / `@return` / `@receiver` を欠かさない）
  - クラスに属さない関数は**拡張関数・拡張プロパティ**にする（引数不要・副作用なしはプロパティ。
    拡張は対象型ごとに `XxxExtensions.kt`）
  - `try/catch` を使わず **`runCatching` + `fold` / `orElseGet`**（失敗ブランチを明示し握りつぶさない）
  - ファイルは**責務ごと分割・400 行を目処**（行数減らしだけの分割はしない）
- 表記の衝突（コメントスタイル `///` vs `/** */` 等）は**当ファイルの「コメント規則」が正**。
  スキル側は意図・設計・例外処理・ファイル分割の規則として適用する

# 署名と権限（落とし穴）

- TCC（アクセシビリティ等）は **bundle ID + 署名 ID** に紐付く。許可後にどちらかを変えると
  権限が消えて再許可になる。**`app.konpeto.konpetools` と署名 ID は一度正式許可したら変えない**（D-2 / D-9）
- **2026-12-19 に正式署名（team `5VYPKFVQYU`）へ切替済み・アクセシビリティ許可取得済み**。
  K/N 産は `kn-release.sh` が `Apple Development` 鍵で署名し `TeamIdentifier` をアサートする。
  **ad-hoc (`"-"`) へ戻したビルドで上書きしない**（権限が切れる）。制約と経緯は `doc/kb-signing-tcc.md`
- 開発シェル（launchd System domain）は login 鍵束を使えないため、**署名を伴うビルドは
  GUI セッションで**（`scripts/kn-release.sh`）。開発シェルでは identity 検出に失敗して
  即停止する設計（本番 ID の無署名残骸を残さない）
- 常駐化は LaunchAgent: `~/Library/LaunchAgents/app.konpeto.konpetools.plist`
  （`~/github/local-agent` / `~/github/installer/vnc-lookback` と同形式の plist 運用）。
  **P3-S4（2026-12-27）以降ここの ProgramArguments は dist/ の K/N 産**。Swift 版からの
  切替で旧 plist は同ディレクトリの `.plist.prev` に退避済み（ロールバックの足場）。
  **本番 ID・署名 team を変えたら TCC 権限が消える**ため K/N 産も同じ ID/team で出す（D-2）

# コメント規則

- public な型・関数には日本語の `///` doc コメント。実装の繰り返しではなく意図と役割を書く
- AppKit の画面（ステータスメニュー・パネル）は部品単位（NSStatusItem・メニュー項目など）で
  日本語コメントを入れ、「何を配置しているか」「なぜその構造か」が追える粒度にする
- コード・コマンド・識別子は英語のまま。日本語はコメントとドキュメントだけ

# ブランチ運用

- **セッション中はブランチを切り替えない。** 着いた時点で立っているブランチのまま作業を続ける。
  切り替え・新規作成は**ユーザーが明示的に指示したときだけ**行う
- **新しい要望が来て `doc/plan-*.md` を新しく切っても、それをブランチ作成のきっかけにしない。**
  plan の数とブランチの本数は対応させない（同一セッションの複数 plan は同一ブランチに積む）
- 同じセッションで 2 本目のブランチを切ろうとしたら、**切る前にユーザーに確認する**
- 新規ブランチの基点は**必ず main の先端**（`git fetch` してから `git switch -c <name> origin/main`）。
  **機能ブランチの上にさらにブランチを積まない**（差分に前タスクの変更が混ざる積み PR になる）

# セッション開始時（実装前に必ず）

- `git fetch` して現ブランチがリモートに対して遅れていないか確認する。遅れていたら
  **pull（必要なら main のマージ）してから処理を始める**。古い基点で作業すると
  後でコンフリクトと番号衝突（タスク ID の重複等）を踏む

# 進捗と知見（progress-flow）

- 実装を始める前に必ず `doc/plan-*.md` に計画を書く。**実装後に計画を書かない**
- 進捗は `doc/PROGRESS.md` のタスク表のみ。**✅ はユーザーの実機確認 OK を受けてから**
  （自動テスト合格だけでは完了にしない）
- 知見（原因・制約・不採用判断・落とし穴・実測値）は PROGRESS に書かず
  トピック別 `doc/kb-*.md` に追記し、新規作成したら PROGRESS の関連ドキュメントに足す
  （既存: `kb-rendering.md` 等がこの人の他リポジトリにある。当リポジトリは
  `kb-pasteboard-tcc.md` / `kb-window-tiling.md` 等が想定）
- plan md / kb md を作ったら必ず `doc/PROGRESS.md` から参照を張る（行方不明を作らない）
