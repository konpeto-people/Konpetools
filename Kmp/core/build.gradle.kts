// :core — 純 Kotlin ロジック + kotlin.test（所有: エージェント A・P1）。
// 境界（D-7 の模倣）: ここから `platform.*` を import しない。OS 固有の穴は
// `KeyValueStore` / `PasteboardBridge` のような protocol を shell 側が実装して塞ぐ。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    // 単一ターゲット（feasibility-kotlin-native）。commonMain に置いたものがそのまま macosArm64 でビルドされる。
    macosArm64 {
        // K23-4: P0 足場スタブ konpeCoreDemo は退役（link 検証は :shell 実製品経路と
        // macosArm64Test が担う）。main compilation は製品コードのみ。
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
