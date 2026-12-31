// ルートはプラグイン解決と**全体スパンの検査**（dependency locking・audit）だけ担う。
// モジュール固有の設定は各 build.gradle.kts（所有モジュール側の責任）。
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
}

// 依存の脆弱性スキャン（doc/plan-gradle-audit.md・D-31）: 実際に解決された依存を
// `gradle.lockfile` へ書き出す。依存を上げたら必ず同じ起動で
// `./gradlew build --write-locks` してロックファイルを更新する（忘れると STRICT で落ちる）。
subprojects {
    dependencyLocking {
        lockMode = LockMode.STRICT
    }
    // KMP の解決 classpath はターゲット別名義（`compileClasspath` は存在しない）。
    // ロックするのはアプリの compile/runtime 依存だけ。コンパイラ・プラグイン系
    // （kotlinCompilerClasspath / kotlinBuildToolsApiClasspath / kotlin-native-prebuilt 等）と
    // cinterop を STRICT にすると環境差で「locked but does not have lock state」の地雷になる
    //（doc/kb-gradle-audit.md）。`dependencyLocking { lockConfigurations = ... }` は
    // Gradle 9 Kotlin DSL で未解決になるため per-config の activate を使う
    val lockableConfigurations = setOf(
        "macosArm64CompileKlibraries", "macosArm64TestCompileKlibraries",
        "wasmJsCompileClasspath", "wasmJsRuntimeClasspath",
        "wasmJsTestCompileClasspath", "wasmJsTestRuntimeClasspath",
    )
    configurations.matching { it.name in lockableConfigurations }.configureEach {
        resolutionStrategy.activateDependencyLocking()
    }
}

// 依存の脆弱性スキャン。コミット済み `gradle.lockfile`（解決結果）を OSV データベースと突き合わせる
// （入力: 各モジュールの gradle.lockfile + あればフロントの yarn.lock・`.gitignore` 尊重で build 配下は除外）。
// 脆弱性が出れば非 0 終了。**手元実行専用**（ネットワーク必須なので check や CI には繋がない）。
// 除外はルートの `osv-scanner.toml` に**理由 + 期限**で書く
val audit by tasks.registering(Exec::class) {
    group = "verification"
    description = "依存の脆弱性を OSV-Scanner で洗う（gradle.lockfile・リポジトリ全体）"

    // スキャン root はリポジトリルート（Kmp/ の親）。将来フロント側に lockfile が足されても拾う
    val repoRoot = rootDir.parentFile
    val scannerConfig = File(repoRoot, "osv-scanner.toml")
    val lockfiles = listOf(File(rootDir, "settings-gradle.lockfile")) +
        listOf("core", "bind", "ui", "shell", "contract", "web").map { File(rootDir, "$it/gradle.lockfile") }
    // osv-scanner の候補: PATH → Homebrew → /usr/local/bin → ~/.local/bin の順。PATH は設定時に読む
    //（設定キャッシュが環境変数の追跡できるようにするため）。実行ファイルの有無は実行時に判定する
    // —— 未インストールでも `./gradlew build` は止めてはいけない
    val scannerCandidates = (providers.environmentVariable("PATH").getOrElse("") + File.pathSeparator
        + "/opt/homebrew/bin" + File.pathSeparator
        + "/usr/local/bin" + File.pathSeparator
        + System.getProperty("user.home") + "/.local/bin")
        .split(File.pathSeparator)
        .filter { it.isNotBlank() }
        .map { File(it, "osv-scanner") }

    // 「コマンドが見つからない」を Gradle 本来のメッセージで終わらせない。
    // 次に打つコマンドまで日本語で出す
    doFirst {
        val scanner = scannerCandidates.firstOrNull { it.canExecute() }?.absolutePath
            ?: throw GradleException(
                "osv-scanner が見つかりません。`brew install osv-scanner` で入れてください。" +
                    "（PATH 以外も /opt/homebrew/bin・/usr/local/bin・~/.local/bin まで見ます）",
            )
        val missing = lockfiles.filterNot { it.isFile }.joinToString(" / ") { it.path }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "ロックファイルがありません: $missing。`cd Kmp && ./gradlew build --write-locks` で生成してコミットしてください。" +
                    "（ビルドなしの `--write-locks` だと、解決されない依存はロックファイルに書かれません）",
            )
        }
        executable = scanner
        args = listOf("scan", "source", "--recursive", "--config", scannerConfig.path, repoRoot.path)
        // 終了コードは下の doLast で日本語の案内に変換する
        isIgnoreExitValue = true
    }

    doLast {
        if (executionResult.get().exitValue != 0) {
            throw GradleException(
                "脆弱性が見つかりました（上の表を参照）。1 件ずつ**このアプリの使い方で到達するか**を確認して、" +
                    "依存を上げるか `osv-scanner.toml` に理由と期限（`effectiveUntil`）付きで除外を書く。" +
                    "依存を上げたら `./gradlew build --write-locks` を忘れないでください",
            )
        }
    }
}
