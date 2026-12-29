import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

/**
 * `:contract` — プレゼンの EVT・状態 DTO・弾幕純ロジックの契約（M26・plan-presentation-wasm-dom P2-1/P2-2）。
 *
 * 純 Kotlin commonMain のみ（依存ゼロ・platform.* なし）。native 側は **core が test 専用依存で
 * golden 一致を張る**（`ContractGoldenTest`・製品コードには触らせない）。
 * `:web`（wasmJs）が P2-3 以降で本番参照する（api/sse/danmaku エンジンがここを読む）。
 */
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64()
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            testTask { enabled = false } // Chrome 実体が必要。検査は konpetools 側の検査台で行う（M26）
        }
    }

    sourceSets {
        commonMain.dependencies {
            // 依存ゼロを貫く（kotlinx-serialization も入れない — byte 順制御は core 側の契約）
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
