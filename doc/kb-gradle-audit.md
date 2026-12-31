# kb: gradle-audit — dependency locking × OSV-Scanner の落とし穴（2026-12-31 実測）

導入の判断は `doc/DESIGN.md` D-31、手順の契約は `doc/plan-gradle-audit.md`。
ここには「実際に踏んだ/裏取った挙動」だけ書く。

## 1. STRICT の「二枚顔」（最重要・ tribal knowledge にすると忘れる）

`--write-locks` を忘れたときの症状は 2 種類あって、**どちらも「ビルドが緑でもロックが負荷されていない」
ではないが、現れ方が違う**（2026-12-31 実測）:

- **ロックに無い新依存** → 実際のビルドタスクが落ちる:
  `Resolved 'org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2' which is not part of the dependency lock state`
  （core に coroutines を一時的に足して再現・exit 1）
- **既存依存のバージョン上げ** → **落ちない。ロックが勝つ**。toml を 1.10.2→1.10.1 に変えると
  レポートは `1.10.1 -> 1.10.2` かつ `{strictly 1.10.2} (c)`。ロック状態が `strictly` 制約として
  解決に注入されるため、**`--write-locks` なしのバージョン上げは黙って不発**する。
  「上げても効いていない」を発見するには `gradle.lockfile` と toml を突き合わせるしかない

## 2. KMP ではロック対象 classpath がターゲット別名義

- `compileClasspath` / `runtimeClasspath` は**存在しない**（Java プラグイン由来の名前）。
  K/N は `macosArm64CompileKlibraries` / `macosArm64TestCompileKlibraries`、
  wasm は `wasmJsCompileClasspath` / `wasmJsRuntimeClasspath` / `wasmJsTest*`
- 間違えてスキル既定の `compileClasspath,...` 集合のまま置くと**何も activate されず、
  lockfile は生成されない**（`--write-locks` が `settings-gradle.lockfile` だけ出す状態と紛らわしい）
- K/N の「runtime」解決は compile 設定経由（`macosArm64RuntimeKlibraries` は解決レポートに出ない）。
  executable リンクも test 実行も compile klibraries のロックで覆われる
- `dependencyLocking { lockConfigurations = ... }` / `setLockConfigurations` は Gradle 9.8.2 の
  Kotlin DSL で未解決。per-config `resolutionStrategy.activateDependencyLocking()` で効かせる
- コンパイラ/プラグイン系（`kotlinCompilerClasspath`・`kotlinBuildToolsApiClasspath`・
  `kotlin-native-prebuilt`・cinterop）を activate すると、将来別環境で
  「locked but does not have lock state」の地雷（本リポジトリは単一マシン運用なので今日の実害はないが、
  ロックに toolchain を入れると `~/.konan` の状態まで再現契約に巻き込まれる）

## 3. `--write-locks` は `build` と同じ起動で

`--write-locks` 単独だと依存が解決されず `settings-gradle.lockfile`（バージョンカタログ・`empty=` のみ）
しか更新されない。各モジュールの `gradle.lockfile` には `build`（コンパイル・テスト・dist）で
解決された実体だけが載る。**生成直後のロックファイルは「そのビルドが解決したもの」の完全写像**なので、
UP-TO-DATE 続きのビルドでは新 config のロック状態が作られない点も同じ理屈（初回はフルビルド）。

## 4. osv-scanner 2.8.1 実測

- `gradle.lockfile` を Maven エコシステムとして解決結果ごと読む（`scan source --recursive` で
  6 モジュール 22 package を認識）。Maven 表記は `group:artifact`、KMP のターゲット別 variant
  （`kotlin-stdlib-wasm-js`・`kotlinx-coroutines-core-macosarm64` 等）も別 package として載る
- `settings-gradle.lockfile`（`empty=` のみ）は package 0 で無視される（表に出ない）
- `.gitignore` 尊重で `build/` 配下（`Kmp/build/wasm/yarn.lock`・node_modules 化）は走査されない。
  「0 件」と「配線壊れ」の区別は **`Scanned ... found N packages` の N** で見る
- 開発シェル（launchd System domain）の PATH に `/opt/homebrew/bin` が無いので、
  audit タスクは絶対パス候補（Homebrew → /usr/local → ~/.local/bin）を見る。`providers.executable()` は使わない
- 検出経路の負荷確認: 仮 `gradle.lockfile` の log4j-core 2.14.1 に対し 8 件
  （GHSA-jfh8-c2jp-5v3q CVSS 10.0 含む）を検出し、`doLast` の日本語案内で exit 1 になるまで確認

## 5. このリポジトリ固有

- `app.konpeto.konpetolin:*`（mavenLocal・D-30）はロックには載るが OSV DB に存在しないので
  検出対象外（自社土台は来歴契約・SOURCE.txt 側の話）
- フロントの lockfile はリポジトリに存在しない（`kotlin-js-store/yarn.lock` は未コミット、
  `build/wasm/yarn.lock` は build 成果物）。`Resources/PresentationWeb` は同梱成果物で依存マニフェストなし。
  将来フロントに package.json 等が入ってもスキャン root はリポジトリルートなのでそのまま拾う
- `dependencies` レポートタスクはロック外依存を出しても **exit 0**（ツリーに `FAILED` マークが出るだけ）。
  STRICT の実効確認はコンパイル等の実消費者タスクで行うこと
