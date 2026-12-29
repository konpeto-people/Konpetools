// KonpeTools Kotlin/Native 再構築（P0 足場・司会専用ファイル）。
// 単一ターゲット `macosArm64`・外部依存ゼロ（doc/feasibility-kotlin-native.md / doc/plan-kotlin-native-migration.md）。
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 解決先は mavenCentral のみ。依存ロック（gradle.lockfile）・監査は P2 で導入する。
    repositories {
        // 自社土台 wasm-dom の Maven Local 配給（D-26・mavenLocal は「機械内で wasm-dom を
        // ビルドした人だけ通る」供給チェーン。SOURCE.txt に版本来歴を残す）
        mavenLocal()
        mavenCentral()
    }
}

rootProject.name = "konpetools-kmp"

// 所有権は plan の分担表どおり: core=A / bind=B / ui=C / 結合 shell=司会（P2 で新設）
// M26 プレゼンフロント Kotlin/Wasm 化（D-24）: contract=EVT 契約 / web=wasmJs 実行体（唯一の binaries.executable）
include(
    ":core",
    ":bind",
    ":ui",
    ":shell",
    ":contract",
    ":web",
)
