# plan: gradle-audit — 依存脆弱性スキャン（OSV-Scanner）と dependency locking

作成: 2026-12-31（実装前）/ ブランチ `chore/gradle-audit`

## 目的

`./gradlew audit` で **実際に解決された依存**（宣言ではない）を OSV データベースと突き合わせる。
その入力として dependency locking の `gradle.lockfile` を各モジュールにコミットし、
再現ビルドの担保も同時に得る。

方針裁定（ユーザー確認済 2026-12-31）:

- **手元実行のみ**。CI・pre-commit には繋がない（`check` にもぶら下げない — osv-scanner はネットワーク必須）
- Dependabot / GitHub code scanning は**入れない**（remote はあるが手元監査で足りる）
- osv-scanner 2.8.1 は `/opt/homebrew/bin` に導入済（開発シェルの PATH に無いことはタスク側で絶対パス候補を見て吸収）

## 手順

1. **ロック対象の選定（KMP のためスキル既定から書き換え）**: KMP の解決 classpath は
   `compileClasspath` ではなくターゲット別名義。環境非依存で実依存が載るものだけ activate する
   - `macosArm64CompileKlibraries` / `macosArm64TestCompileKlibraries`（core/bind/ui/shell/contract）
   - `wasmJsCompileClasspath` / `wasmJsRuntimeClasspath` / `wasmJsTest*`（contract/web）
   - コンパイラ・プラグイン系（`kotlinCompilerClasspath` / `kotlinBuildToolsApiClasspath` /
     `kotlin-native-prebuilt` 等）と cinterop は**ロックしない**（環境差で STRICT が割れる地雷）
   - `dependencyLocking { lockConfigurations = ... }` は Gradle 9 Kotlin DSL で未解決になるため
     per-config `resolutionStrategy.activateDependencyLocking()` + `lockMode = STRICT`
2. **ロック生成・コミット**: `cd Kmp && ./gradlew build --write-locks`
   （`--write-locks` 単独では依存が解決されず `settings-gradle.lockfile` しか出ない。必ず `build` と同じ起動で）
3. **audit タスク**: ルート `Kmp/build.gradle.kts` に `Exec` で置く（スキャン root はリポジトリルート、
   `.gitignore` 尊重で `build/` 等は除外）。osv-scanner 不在・ロックfile 不在・脆弱性検出の
   3 経路を日本語案内に変換（`isIgnoreExitValue` + `doLast` で終了コード翻訳）
4. **`osv-scanner.toml`**: リポジトリルート。除外 0 件テンプレ（`effectiveUntil` 必須の作法コメント）
5. **検証**:
   - `./gradlew audit` が package 数 N>0 出して完走（N が極小なら配線壊れ）
   - 負荷確認: 仮の `gradle.lockfile`（log4j 2.14.1）で GHSA-jfh8-c2jp-5v3q が出る→削除
   - `./gradlew clean build` 緑（STRICT 照合込み）
6. **記録**: DESIGN `D-31`（採用判断）・`doc/kb-gradle-audit.md`（落とし穴）・
   AGENTS.md 規約 1 行（「依存を上げたら必ず同じ起動で `build --write-locks`・lockfile 同コミット」）・
   PROGRESS タスク行 + 関連ドキュメント参照

## 完了条件（2026-12-31 自動検証結果）

- [x] 各モジュールの `gradle.lockfile` がコミットされ `./gradlew clean build` 緑
- [x] `./gradlew audit` が package 数を出して完走（`tasks --group verification` に出る）— **6 モジュール 22 package / No issues**
- [x] 偽 lockfile 負荷確認で必ず検出、仮ファイル片付け済（log4j 2.14.1 → GHSA-jfh8-c2jp-5v3q 込 8 件・`git status` クリーン）
- [x] `osv-scanner.toml` あり（除外 0 件可）
- [x] ユーザーに実出力を見せ「回せる」と確認（**OK 2026-12-31**。✅ 受けて R9 クローズ）

## リスク・既知の棚上げ

- STRICT の忘れたときの実挙動は二枚顔（実測 2026-12-31・`doc/kb-gradle-audit.md` §1）:
  **新依存はビルドが落ちる**（"not part of the dependency lock state"）が、
  **バージョン上げはロックが勝って黙って不発**する（`1.10.1 -> 1.10.2` の strictly 注入を実測）。
  CI・hook は無いので AGENTS.md 規約で担保（忘れた人は kb に復旧手順）
- 固定されないもの: K/N ツールチェーン自体（`kotlin-native-prebuilt`・konan サポートファイル）、
  Gradle/プラグイン本体、macOS SDK。OSV のスコープ外というだけでなく意図的にロックもしない
- `app.konpeto.konpetolin:*`（mavenLocal・D-30）は自社製で OSV DB に存在しない → ロックには載るが
  検出は期待できない（来歴は SOURCE.txt / D-26 契約側の話）
- 単一マシン運用（D-26 既知の弱点）に依存する構成。別マシンで回す日は lockfile が再現の足場になる
