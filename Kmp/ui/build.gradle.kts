// :ui — AppKit interop UI（所有: エージェント C・P1）。
// ステータスメニュー・設定窓・履歴パネル・録音部品。AppKit は K/N 同梱の
// `platform.AppKit`（ObjC interop）を直呼びする。.app バンドル化は製品側で
// scripts/kn-bundle-shell.sh（demo）/ scripts/kn-release.sh（本番）。ui/demo 足場は退役済（K23-4 T2）。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        // K23-4 T2: ui/demo 足場（konpeUiDemo executable・SelfTest）は退役。
        // 部品検査は `macosArm64Test`（UiComponentsSelfTest）へ移管済。
        // 製品成果物はこのモジュール単体では executables を持たない（shell がリンクして .app 化）。
    }

    sourceSets {
        named("macosArm64Main") {
            dependencies {
                // P2-V で core 依存を追加（タイル間取り図が core の Tile.unit を単一データ源に
                // するため）。依存方向は ui → core の一方向のみ（D-7 の境界は維持。core は
                // OS 非依存のまま）。P1 の「:core 非依存」はデモ足場の制約で、結線本体が
                // 実データ型を扱う P2 では境界を跨ぐ型が要る。
                implementation(project(":core"))
            }
        }
        // K23-4 T2: 部品検査の移管先（ui/demo SelfTest → ここ）。kotlin.test のみ。
        named("macosArm64Test") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
