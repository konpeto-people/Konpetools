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
   tool ref ピン（`release-vN`）、drafter 設定パス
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
