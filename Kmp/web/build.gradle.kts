import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

/**
 * `:web` — プレゼンフロント Kotlin/Wasm 実行体（M26・D-24）。
 *
 * **このリポジトリで唯一 `binaries.executable()` を呼ぶ wasm モジュール**（wasm-dom の境界ルール）。
 * 依存は wasm-dom（自社土台・kotlinx-browser を api で再-export）+ :contract のみで、
 * shell/ui/bind/core には依存しない（別配布の静的成果物。HTTP+SSE のみで会話する）。
 */
plugins {
    alias(libs.plugins.kotlin.multiplatform)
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
            implementation(libs.wasm.dom)
            implementation(project(":contract"))
        }
    }
}
