# P13（本リポ側）— リリース管理共通化の採用（konpetolin release ツール・pbxproj 単一正）

2026-12-30 起票。**親 plan: Konpetolin `doc/plan-p13-release-unify.md`（public・
github.com/konpeto-people/Konpetolin）**。決定①〜⑦は親 plan で確定済（全推奨・2026-12-30）。
本ブランチ: `feat/p13-release-unify`（**main から作成**・ユーザー再作成 2026-12-30・
ベース main `a8eb5a5` v0.9.0）。進捗は `doc/PROGRESS.md`（進捗サマリ表）・知見は `doc/kb-*.md`。

## 目的

当リポジトリの release 仕組み（`.github/workflows/release.yml` が sed で pbxproj を書き換える
bash コピー）を退役し、Konpetolin に集約された release ツールの**薄い呼び出し側**に置き換える。
本リポは 3 リポの中で唯一の **public リポジトリ**だが、Konpetolin の public 化（決定⑥実行済・
2026-12-30）により reusable workflow / composite action がそのまま使える（親 plan §9）。
「Konpetools だけ自包含 bash」という第二実装は**作らない**。

## 本リポの射程

1. **`konpetolin-release.yml`（リリース設定・正）を新設**: version source spec
   `pbxprojMarketing`（正は `KonpeTools.xcodeproj/project.pbxproj` の `MARKETING_VERSION` —
   現在値 0.9.0・2 箇所 Debug/Release・**位置と Xcode 語彙は動かさない**。
   Xcode archive と `scripts/kn-release.sh` が同じ行を読む既存の単一正運用は不変）。
   tool ref ピン（現 `v0.2.8`= konpetolin の Release タグ・§9-6 改訂）、drafter 設定パス
2. **`.github/workflows/release.yml` を `releaseYmlRender` 生成の thin caller（~15 行）に置換**。
   旧 bash（sed 読み・`head -n1`）は**削除**。読み手（Xcode・`kn-release.sh`）は変更ゼロ。
   `release-drafter.yml`（ラベル政策）は本リポに残す
3. **BuildInfo 生成**: プレゼン web（`Kmp` の web 側）に `buildinfo` 拡張を適用。
   version source は**同じ pbxproj を読む**（`pbxprojMarketing`）→ `BuildInfo.APP_VERSION` を
   wasmJs（プレゼン about 表示等）が参照。`konpetools.version=0.7.0`（Kmp library 版本）は
   **この機構に絡めない**（アプリ版本 ≠ library 版本・親 plan §8-1）
4. **`releaseCheck`（ローカル）**: 版本=厳密 semver・MARKETING_VERSION 2 箇所一致・
   （Kmp が隣接 konpetolin を読むなら pin/kotlin 突合）

## 手順（親 plan の B5 に対応）

1. 前提: 親 plan B1/B2 完了 + KM（B3）・KP（B4）着地済み（単純→複雑の移行順・本リポが最後）
2. **ローカルで `releaseBump` の dry-run → 実 bump を 1 回実演**（pbxproj の diff が該当 2 行のみを
   目視）してから main trigger を許可
3. `konpetolin-release.yml` → `releaseYmlRender` 生成 → `releaseYmlCheck` diff ゼロ
4. 次回実マージで従来同一挙動（採番→bump commit→ドラフト）を確認 → 旧 bash 削除確定
5. `CURRENT_PROJECT_VERSION`（=1 固定）は**射程外**（上げる運用が始まったら VersionSource キー追加・
   親 plan §7）

## 完了条件

- 生成 release.yml での採番/ドラフトが従来と一致（`kn-release.sh`・Xcode archive は無変更で
  同じ pbxproj を読む）
- `releaseCheck` 緑・`releaseYmlCheck` diff ゼロ・旧 bash ゲート削除
- プレゼン web の `BuildInfo.APP_VERSION` = pbxproj の値（jvmTest 突合 1 本）
- ユーザー実機確認 OK をもって ✅

## リスク

- pbxproj 書き換えが本リポ固有の複雑さ（konpetolin 側の `PbxprojMarketing` golden test が守る。
  plist パーサ不採用は親 plan §8-3 の設計判断）
- **public リポジトリの公開履歴**: 秘密スキャンは Konpetolin 側で実施済。本リポは元々 public で変化なし
- tool ref ピン放置で旧ツール稼働 = 意図した挙動（升级は ref 1 行 PR で明示）


---

## 更新ノート（2026-12-30・親 plan §11 が確定変更 — konpetolin 実測で方式切替）

親 plan §11 を**唯一の正**として読むこと。この plan md を書いた時点からの差分:

- **§11-3 step 3 の「includeBuild + プラグイン適用」は廃止**。本リポの `settings.gradle.kts` に
  `pluginManagement { includeBuild(...) }` を**追加しない**・`app.konpetolin.release` を**適用しない**
  （Kotlin 系プラグイン build をアプリ realm に取り込むと KGP 二重ロードで wasm ビルドが壊れる実測・
  親 plan §11-7）
- BuildInfo は tool `generateBuildInfo` の**チェックイン生成物**に変更。正の yml に
  `buildinfoDir` / `buildinfoPackage` の 2 行を足し、初回 1 回だけ生成して commit。
  以後 CI の bump 直後に自動再生成・ズレは `releaseCheck` 軸 4 が赤くする
- §11-5 に**初回 bootstrap**ルール追加（published Release が 0 個なら版本源現値で 1 回手動 Publish。
 KM は v1.0.0・KP は v3.0.0 のリリースが既にあるので通常不要。**KT は v0.9.0 の GitHub Release
  の存在を要確認**）
- konpetolin 側は**実マージ本試験まで完了**（PR #2 → autolabel patch → bump commit
  `283407c`（gradle.properties+BuildInfo 同 commit）→ v0.2.6 ドラフト）。配線は本物

### B5 実施記録（2026-12-30・本リポ実体でローカル検査まで）

- 配線: `konpetolin-release.yml` 新設（`versionSource: pbxprojMarketing:KonpeTools.xcodeproj/project.pbxproj` /
  `konpetolinRef: release-v1`・BuildInfo 2 行無し=§11-3「KT は無し」）→ `releaseYmlRender` で
  `.github/workflows/release.yml` を thin caller 25 行に再生成（旧 bash 139 行を置換・buildinfo 入力は空文字）。
  生成は mini host 経由（`-PkonpetolinRelease.repo=$PWD`）。**アプリビルドへのプラグイン適用・includeBuild なし**（§11-7）
- 検査（すべて本リポ実体・dummy リポ不使用）: `releaseYmlCheck` 緑 / `releaseCheck` 緑
  （軸1=0.9.0 厳密 semver・軸2/3 スキップ宣言=ツールの toml 規約が root 直下で本リポは `Kmp/gradle/` 配下。
  kotlin 2.4.21 相互一致と pin 0.2.5=published konpetolin 版は**手突合済**・隣接 working copy 0.2.6 は未 Publish ドラフト）/
  `releaseGate` は対象なし・現状維持・bump・ダウングレード失敗・非厳密 semver 失敗の 5 挙動を実 pbxproj で確認 /
  `releaseBump` 往復: 0.9.1 実書き換え diff=+2/-2 のみ・TAB インデント/LF 保持をバイト列で確認 →
  `git checkout` で復元 → 同値指定は no-op（write 短絡）を確認
- **bootstrap §11-5 合格**: published Release `v0.9.0` 実在（`releases/latest` draft=false）→ 手動 Publish 不要
- 随時ドキュメント追随: AGENTS.md「リリース」1 段落（生成物化の正体）/ kb-release-drafter.md pbxproj 安全装置節に
  退役→ツール移管（旧 bash は歴史読み）の追記。`kn-release.sh`・Xcode・`release-drafter.yml`・pr-labels は無変更
- **残（ユーザー）**: `workflow_dispatch` dry-run → run 目視 → PR 実マージ 1 件で従来同一挙動
  （採番→bump commit→ドラフト）確認 → 旧 bash ゲート削除確定。この PR がその実マージ試験を兼ねる
  （`feat/` ブランチ→semver:minor→0.10.0 採番予定。patch に落とすなら PR ラベルを人が差し替え）

### 指摘検証（2026-12-30・「マージ前 dry-run は構造的に打てない」→ 部分正）

外部指摘の 3 主張を docs と実ソースで検証した結果:

- **① GitHub 仕様（docs `workflow_dispatch` 原文）**: 「ファイルがデフォルトブランチに存在すること
  が発火条件」「**一度でも run した workflow なら API/CLI で任意の branch/tag に dispatch できる**」。
  = 発火口は**ファイルパスの登録条件**であり、dispatch された run は** dispatch した ref 側の
  workflow ファイル**で走る。本リポは `release.yml`（同一パス・同一 name）が main に旧 bash 版として
  登録済み・多数回 run 済 → マージ前 `--ref feat/p13-release-unify -f dry-run=true` は理論上打てる
  （走れば branch 側 thin caller が使われ、dry-run 既定で書き込みゼロ）。指摘の「構造的に打てない」は
  **新規 workflow 初回**（main にパスが存在しない）には正しく、同一パス移行の本リポには外れる。
  ただし ② で現状打てないため実証はユーザー待ち（外れても書き込みリスクなし）
- **② gh token 401**: 事実（当セッションで `gh auth status` = gutugutu3030 token invalid 確認済）。
  `gh auth refresh -h github.com -s workflow` で再認可すれば上の dispatch が打てる
- **③ skip-changelog マージ=実質 no-op スモーク**: **実ソース上正**（`release-lib.yml` 読解）—
  skip-changelog のみの PR 群では drafter 解決が空 → gate=NoTarget → `skip=true/bump=false`
  （ローカルで緑確認済）→ bump/push（`bump==true` ゲート）・ドラフト（`skip!='true'` ゲート）が
  全部スキップでステップ全通過。真の `push:main` 発火で reusable 疎通 + `@release-v1` composite
  解決 + JDK21 + tool 実行まで CI で検証できる。代价: この PR が採番/changelog から外れる＋
  bump/ドラフトの**書き込み経路は通らない**（従来同一確認は別途 1 件必要）
- **KT 向け訂正**: 指摘 step3 の「BuildInfo 再生成」は KT では該当ステップ無し
  （buildinfo-dir 空 → `if` でスキップ）。「旧ゲート削除確定」の削除自体はブランチで上書き済
- 手順の選択肢（ユーザー判断）:
  - **A（§11-5 本来の順・安め）**: token 再認可 → マージ前 `--ref` dry-run 目視 →
    この PR を実マージ試験に兼ねる（minor 0.10.0 or 人が patch へ）
  - **B（指摘の手順）**: この PR を人手 skip-changelog でマージ（no-op スモーク）→
    マージ後 Actions UI で dry-run 目視 → 次の feature/fix 1 件で従来同一確認 → ここで ✅

---

## 更新ノート 2（2026-12-31・v0.2.8 ピン移行）

- ピン方式が改訂された（親 plan §9-6/§11-8）: `release-vN` 平行タグではなく **konpetolin の
  published Release タグ（現 `v0.2.8`）をピン**。CI の tool checkout には `tool-ref`
  （reusable と同値）が自動で乗り、wire と tool が 1 ピンで同期する（composite 廃止）
- 本リポの追随: `konpetolinRef: v0.2.8` + `release.yml` 再生成。上記「実装/検証」節の
  `release-v1` 記述は当時の記録として残す（現行の正は本节）
- 実マージ本試験も完了済（main の `chore(release): v0.10.0 [skip ci]` bump commit 実在）
