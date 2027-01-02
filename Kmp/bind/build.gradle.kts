// :bind — cinterop バインダ（所有: エージェント B・P1）。
// Carbon(HIToolbox) / AX(ApplicationServices) / IOKit など、K/N 同梱 platform に無い
// フレームワークの .def をここに起こす。検証台（デモ/selftest）は K23-4 T3 以降
// `demo` カスタムコンパイル（sourceSet `macosArm64Demo`）に隔離し、
// main compilation は製品 facade のみにする（「製品のみ」監査をソースセット単位で可能に）。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        // cinterop（P1-B デモ①）: Carbon HIToolbox は K/N 同梱 platform に無いため .def を起こす。
        // タスク名は `cinteropCarbon<Compilation>`（既定で macosArm64Main  compilation に紐づく）。
        compilations.getByName("main").cinterops.create("carbon") {
            defFile(project.file("src/nativeInterop/cinterop/carbon.def"))
            // 生成 package は .def 側で platform.carbon。ここでは追加の compilerOpts は不要
            //（Carbon.h 系は SDK sysroot から引ける）。
        }
        // P2-R1: ApplicationServices(HIServices) の 27.3 新シンボル補完 def（appservices.def 参照）。
        compilations.getByName("main").cinterops.create("appservices") {
            defFile(project.file("src/nativeInterop/cinterop/appservices.def"))
        }
        // K23-4 T3: 検査台隔離。`demo` コンパイル（sourceSet `macosArm64Demo`）を main に
        // associate し、製品の internal（HotKeys/Accessibility/Tools の内部状態検査）と
        // main の cinterop klib（platform.carbon 等）が見えるようにする（KGP の associateWith
        // 伝播・KT-86015）。製品コードはこの compilation を参照しない（方向は demo→main のみ）。
        // 明示 receiver で取る（DSL の暗黙レシーバだと compilations accessor と衝突する実測）
        val bindTarget = this
        val demoComp = bindTarget.compilations.create("demo") {
            associateWith(bindTarget.compilations.getByName("main"))
        }
        binaries {
            // 検証台 executable 群（K23-4 T3 で compilation=demoComp に付け替え。
            // binary 名・kexe 出力経路は従来と不変 — scripts/demo-*.sh が同じパスを読む）。
            // 注意: K/N 2.4 で binaryOption("entryPoint") は廃止。Executable.entryPoint（`-e` 相当）で指定。
            // P0 足場スタブ（platform.posix のみ）
            executable("konpeBindDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.demo.main"
            }
            // ④ BSD socket HTTP/1.1 エコー（platform.posix のみ・cinterop 不要）
            executable("bindHttpDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.httpdemo.main"
            }
            // ③ IOKit 電源情報（platform.IOKit 同梱・cinterop 不要）。battery leakcheck 門の本体（demo-ps.sh）
            executable("bindPsDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.psdemo.main"
            }
            // ② Accessibility focused window（platform.ApplicationServices 同梱）
            executable("bindAxDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.axdemo.main"
            }
            // ① Carbon ホットキー（唯一の自作 .def の実証台）
            executable("bindHotKeyDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.hotkeydemo.main"
            }
            // P2-R1 製品化 facade 自己検証（hotkey 一元管理 / AX / 電源 / LaunchAgent）
            executable("bindFacadeSelfTest") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.facade.main"
            }
            // P2-R2 タイル書き込み実検証（コントローラ: 対象プロセスの窓を AX で read→write→restore）
            executable("bindTilingDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.tilingdemo.main"
            }
            // P2-R2 タイルの対象アプリ（NSWindow 1 枚・AX は呼ばない・frame 変化を Cocoa ログ）
            executable("bindTilingTarget") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.tilingdemo.targetMain"
            }
            // P2-R3 自己アップデート機構検証（フェイクサーバー+使い捨て dir・本番バンドル非接触）
            executable("bindUpdateDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.updatedemo.main"
            }
            // M30 周囲光センサー（BezelServices dlopen・cinterop 不要）。AmbientLightReader 検証台（demo-ambientlight.sh）
            executable("bindAmbientDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.ambientdemo.main"
            }
            // M2 輝度 reader + 明るさキー tap（listen-only）。実機実測台（demo-brightness.sh・M2 plan 手順 1）
            executable("bindBrightnessDemo") {
                compilation = demoComp
                entryPoint = "app.konpeto.konpetools.bind.brightnessdemo.main"
            }
        }
    }
}
