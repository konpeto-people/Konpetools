#!/usr/bin/env swift
// make-konpetto-png.swift — こんぺっと本番素材 `Resources/Konpetto/konpetto.png` の生成器（M29）。
//
// 元絵 `Resources/KonpettoSrc/konpet-source.png`（ユーザー提供のFlying こんぺっと・透過 PNG）を
// ・alpha bbox でクロップ → ・正方形キャンバスに余白つき中央寄せ → ・512px 角へ高補間縮小
// して書き出す。バンドルに載るのは出力のみ（元絵はリポジトリ止まり・バンドル zip を太らせない）。
// 元絵の差し替え = konpet-source.png を入れ替えて再実行（`swift scripts/make-konpetto-png.swift`）。
//
// 元絵が白背景不透明だった場合は `--unwhite` を付ける（白→アルファ化してから同上）。
import AppKit
import CoreGraphics
import UniformTypeIdentifiers

let repo = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
var srcPath = "Resources/KonpettoSrc/konpet-source.png"
var outPath = "Resources/Konpetto/konpetto.png"
var unwhite = false
for arg in CommandLine.arguments.dropFirst() {
    if arg == "--unwhite" { unwhite = true } else if arg.hasPrefix("--out=") {
        outPath = String(arg.dropFirst("--out=".count))
    } else { srcPath = arg }
}
let SIDE = 512
let PAD = 0.04 // 正方形キャンバスに対する余白率

// CGImageDestination の原子的書き出しが失敗時に残す一時ファイル（`.名前-XXXXXX`）を掃除する。
// 失敗ランの後片付けがないとバンドル ditto でゴミ（0 バイト dotfile）が zip に同梱された実測あり
let outDir = (outPath as NSString).deletingLastPathComponent
let outBase = (outPath as NSString).lastPathComponent
for f in (try? FileManager.default.contentsOfDirectory(atPath: outDir)) ?? [] {
    if f != outBase && f.hasPrefix(".\(outBase)-") {
        try? FileManager.default.removeItem(atPath: "\(outDir)/\(f)")
    }
}

guard let srcRef = CGImageSourceCreateWithURL(repo.appendingPathComponent(srcPath).absoluteURL as CFURL, nil),
      let src = CGImageSourceCreateImageAtIndex(srcRef, 0, nil) else {
    fatalError("元絵が読めない: \(srcPath)")
}
let w = src.width, h = src.height
guard let data = src.dataProvider?.data, let base = CFDataGetBytePtr(data) else { fatalError("ピクセルデータなし") }
let bpr = src.bytesPerRow
let rgba = src.bitsPerPixel == 32
guard rgba else { fatalError("RGBA8 前提（実際 bitsPerPixel=\(src.bitsPerPixel)）。--unwhite は RGBA 対応）") }

// --- 1) 内部バッファへ RGBA8（非順走み）コピー + 必要なら白→アルファ ---
var px = [UInt8](repeating: 0, count: w * h * 4)
for y in 0..<h {
    for x in 0..<w {
        let i = y * bpr + x * 4
        let o = (y * w + x) * 4
        var r = Int(base[i]); var g = Int(base[i+1]); var b = Int(base[i+2])
        var a = Int(base[i+3])
        // 入力が順走み（premultipliedLast・実測 bitmapInfo=3）なら非順走みへ逆変換
        if a > 0 && a < 255 { r = r * 255 / a; g = g * 255 / a; b = b * 255 / a }
        if unwhite {
            // 白（全チャンネル高い）を alpha から抜く。境界は 210→250 のランプ
            let m = min(min(r, g), b)
            if m > 210 { a = a * (250 - min(m, 250)) / 40 }
        }
        px[o] = UInt8(min(r, 255)); px[o+1] = UInt8(min(g, 255)); px[o+2] = UInt8(min(b, 255)); px[o+3] = UInt8(a)
    }
}

// --- 2) alpha bbox（しきい 8）---
var x0 = w, x1 = -1, y0 = h, y1 = -1
for y in 0..<h {
    for x in 0..<w where px[(y * w + x) * 4 + 3] > 8 {
        if x < x0 { x0 = x }; if x > x1 { x1 = x }
        if y < y0 { y0 = y }; if y > y1 { y1 = y }
    }
}
guard x1 >= x0, y1 >= y0 else { fatalError("alpha が 0 枚（素材が空）") }
let cw = x1 - x0 + 1, ch = y1 - y0 + 1
print("crop bbox=(\(x0),\(y0)) \(cw)x\(ch) / \(w)x\(h) unwhite=\(unwhite)")

// --- 3) 出力: 透過 512x512 RGBA8・クロップを余白つき中央配置（高補間） ---
let cs = CGColorSpace(name: CGColorSpace.sRGB)!
// クロップ域を straight RGBA → premultiplied の行データ（上端行が先頭）へ整形して CGImage 化
// （中間 CGContext は bytesPerRow を寄せるため素の CGImage 合成が確実 — 512 化のずらし事故の実測教訓）
var cropBytes = [UInt8](repeating: 0, count: cw * ch * 4)
for y in 0..<ch {
    for x in 0..<cw {
        let s = ((y0 + y) * w + (x0 + x)) * 4
        let d = (y * cw + x) * 4
        let a = Int(px[s + 3])
        cropBytes[d] = UInt8(Int(px[s]) * a / 255)
        cropBytes[d + 1] = UInt8(Int(px[s + 1]) * a / 255)
        cropBytes[d + 2] = UInt8(Int(px[s + 2]) * a / 255)
        cropBytes[d + 3] = UInt8(a)
    }
}
guard let provider = CGDataProvider(data: Data(cropBytes) as CFData),
      let crop = CGImage(
        width: cw, height: ch, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: cw * 4,
        space: cs, bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
        provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
      ) else { fatalError("crop CGImage") }

guard let ctx = CGContext(
    data: nil, width: SIDE, height: SIDE, bitsPerComponent: 8, bytesPerRow: 0, space: cs,
    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
) else { fatalError("ctx") }
ctx.interpolationQuality = .high
ctx.setFillColor(CGColor(red: 0, green: 0, blue: 0, alpha: 0))
ctx.fill(CGRect(x: 0, y: 0, width: SIDE, height: SIDE))
// 描き方（実測で確定）: crop の行0（画像上端）は描画後メモリ row0 に来る＝PNG として正しい向き。
// ここで CTM フリップを足すと上下反転した（前ラウンド実測）。余白つき中央配置のまま直描き。
ctx.saveGState()
let usable = Double(SIDE) * (1.0 - 2 * PAD)
let scale = min(usable / Double(cw), usable / Double(ch))
let dw = Double(cw) * scale, dh = Double(ch) * scale
ctx.draw(crop, in: CGRect(
    x: (Double(SIDE) - dw) / 2, y: (Double(SIDE) - dh) / 2, width: dw, height: dh
))
ctx.restoreGState()

guard let out = ctx.makeImage() else { fatalError("out") }
let outURL = repo.appendingPathComponent(outPath).absoluteURL as CFURL
guard let dest = CGImageDestinationCreateWithURL(outURL, UTType.png.identifier as CFString, 1, nil) else {
    fatalError("PNG 書き出し失敗（dest）")
}
CGImageDestinationAddImage(dest, out, nil)
guard CGImageDestinationFinalize(dest) else { fatalError("PNG 書き出し失敗（finalize）") }
let size = (try? Data(contentsOf: repo.appendingPathComponent(outPath)).count) ?? -1
print("wrote \(outPath) (\(size) bytes・\(SIDE)x\(SIDE))")
