import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

/**
 * `:web` — プレゼンフロント Kotlin/Wasm 実行体（M26・D-24）。
 *
 * **このリポジトリで唯一 `binaries.executable()` を呼ぶ wasm モジュール**（konpetolin の境界ルール・旧 wasm-dom 由来）。
 * 依存は konpetolin-dom（自社土台・旧 wasm-dom の吸収先・kotlinx-browser を api で再-export）+ :contract のみで、
 * shell/ui/bind/core には依存しない（別配布の静的成果物。HTTP+SSE のみで会話する）。
 */
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // konpetolin 内蔵配り方（P8・syncEmbeddedDist / checkEmbeddedDist・konpetolin doc/kb-embed-mode.md）
    id("app.konpetolin.embed")
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            testTask { enabled = false } // karma に Chrome が要る。実測は scripts/lt-check（CDP）で行う（M26・P1）
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(libs.konpetolin.dom)
            implementation(project(":contract"))
        }
    }
}

konpetolinEmbed {
    distDir.set(layout.buildDirectory.dir("dist/wasmJs/productionExecutable"))
    outputDir.set(rootProject.projectDir.resolve("../Resources/PresentationWeb"))
    // sourcemap は同梱しない（ホスト運用・konpetolin kb-embed-mode E-3）
    excludes.set(listOf("*.map"))
    provenance.set(listOf(
        "built-from: Kmp/:web (Kotlin/Wasm・konpetolin-dom " + "0.2.4" + "・kotlin 2.4.21)",
        "generate: ./gradlew :web:syncEmbeddedDist",
    ))
}
