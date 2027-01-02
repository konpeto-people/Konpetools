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
    // アイコン・アプリ名焼き込み（M31・プロパティの正は Kmp/gradle.properties）
    id("app.konpetolin.icon")
    id("app.konpetolin.pwa")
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
            implementation(libs.konpetolin.ui)
            implementation(project(":contract"))
        }
    }
}

/**
 * konpetolin css 同梱（P9-a・plan-p9 §5 #1/#2/#7/#9）: 隣接 konpetolin の `tokens.css` を
 * dist 直下へ寄せる（`assets/tokens.css` として配られる・KM webapp と同じ「隣から Copy」方式）。
 * **実体をこの repo に複製しない** — 配色の正書は konpetolin が持つ（ユーザー方針）。
 * 順序: `wasmJsBrowserDistribution`（dist 組立）→ Copy → sync/check（Sync が dist を再実行すると
 * 消えるため copy は dist タスクの**後ろ**に置く）
 */
val copyKonpetolinCss by tasks.registering(Copy::class) {
    dependsOn("wasmJsBrowserDistribution")
    from(rootProject.projectDir.resolve("../../konpetolin/css")) {
        include("tokens.css", "base.css", "components.css")
    }
    into(layout.buildDirectory.dir("dist/wasmJs/productionExecutable"))
}

tasks.matching { it.name == "syncEmbeddedDist" || it.name == "checkEmbeddedDist" }.configureEach {
    // アイコン・名前の焼き込みは dist タスクの finalizer だが、finalizer だけで置くと
    // **sync より後に走った実測**（icons が成果物に入らない）。sync/check は explicit に待つ
    dependsOn(copyKonpetolinCss, "installKonpetolinIcons", "bakeKonpetolinNames")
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
