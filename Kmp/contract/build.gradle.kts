import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

/**
 * `:contract` — プレゼンの EVT・状態 DTO 契約（M26・plan-presentation-wasm-dom）。
 *
 * 純 Kotlin commonMain のみ。ネイティブ（core/shell）と wasmJs（web）の両方から引かれるが、
 * **どちらもまだ参照していない**（P2-1 で結線）。依存ゼロ・platform.* なしの境界を維持する。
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
