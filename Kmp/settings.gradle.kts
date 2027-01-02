// KonpeTools Kotlin/Native 再構築（P0 足場・司会専用ファイル）。
// 単一ターゲット `macosArm64`・外部依存ゼロ（doc/feasibility-kotlin-native.md / doc/plan-kotlin-native-migration.md）。
pluginManagement {
    // konpetolin convention plugin `app.konpetolin.embed`（内蔵成果物・P8・konpetolin plan-p8）
    includeBuild("../../konpetolin/embed-gradle")
    // アイコン・アプリ名焼き込み（M31・`konpetolin.icon` / `konpetolin.pwa.name`・0.8.0）
    includeBuild("../../konpetolin/icon-gradle")
    includeBuild("../../konpetolin/pwa-gradle")
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 解決先は mavenLocal（自社土台）+ mavenCentral（D-30）。
    repositories {
        // 自社土台 konpetolin の Maven Local 配給（D-30・D-26 改訂。mavenLocal は
        // 「機械内で ../konpetolin をビルドした人だけ通る」供給チェーン。SOURCE.txt に版本来歴を残す）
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
