// Draws the picture behind the icons of j3's installer window, build/idea-community-images/mac/dmg_background.tiff.
//
//   swift plugins/j3/build/dmg-background.swift build/idea-community-images/mac/dmg_background.tiff [preview.png]
//
// The numbers of the window are those of platform/build-scripts/tools/mac/scripts/makedmg.py: a window of 455 x 296,
// icons of 100 pt, the app at (110, 167), Applications at (340, 167), names of 12 pt under the icons.
// With a second path it also writes a preview: the picture with both icons on it, once with black names and once
// with white names. Finder is not asked: the preview is drawn here.
import AppKit

let width: CGFloat = 455
let height: CGFloat = 296
let icon: CGFloat = 100
let app = CGPoint(x: 110, y: 167)
let applications = CGPoint(x: 340, y: 167)

func grey(_ hex: Int) -> CGColor {
  CGColor(srgbRed: CGFloat((hex >> 16) & 0xff) / 255, green: CGFloat((hex >> 8) & 0xff) / 255, blue: CGFloat(hex & 0xff) / 255, alpha: 1)
}

let ground = 0x131416
let panel = 0x1E1F22
let arrow = 0x4E5157
// Finder writes the names black or white, by the appearance of the system. This grey is read with both.
let band = 0x767676

/** The contrast of two colours as WCAG 2 counts it. */
func contrast(_ a: Int, _ b: Int) -> Double {
  func luminance(_ hex: Int) -> Double {
    func channel(_ value: Int) -> Double {
      let c = Double(value) / 255
      return c <= 0.03928 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * channel((hex >> 16) & 0xff) + 0.7152 * channel((hex >> 8) & 0xff) + 0.0722 * channel(hex & 0xff)
  }
  let (la, lb) = (luminance(a), luminance(b))
  return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

for (name, text) in [("black", 0x000000), ("white", 0xFFFFFF)] {
  let ratio = contrast(band, text)
  guard ratio >= 4.5 else { fatalError("a \(name) name on the band has a contrast of \(ratio), under 4.5") }
}

/** The place of the name under an icon whose centre is [centre]. */
func bandRect(_ centre: CGPoint) -> CGRect {
  CGRect(x: centre.x - 48, y: centre.y + icon / 2 + 2, width: 96, height: 22)
}

/** A bitmap of the window at [scale], with the origin at the top left as Finder counts. */
func context(scale: CGFloat, rows: CGFloat = 1) -> CGContext {
  let c = CGContext(
    data: nil, width: Int(width * scale), height: Int(height * rows * scale), bitsPerComponent: 8, bytesPerRow: 0,
    space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
  c.translateBy(x: 0, y: height * rows * scale)
  c.scaleBy(x: scale, y: -scale)
  return c
}

func drawBackground(_ c: CGContext) {
  c.setFillColor(grey(ground))
  c.fill(CGRect(x: 0, y: 0, width: width, height: height))

  let top = app.y - icon / 2 - 24
  let bottom = bandRect(app).maxY + 16
  c.setFillColor(grey(panel))
  c.addPath(CGPath(roundedRect: CGRect(x: 34, y: top, width: 382, height: bottom - top), cornerWidth: 10, cornerHeight: 10, transform: nil))
  c.fillPath()

  c.setFillColor(grey(band))
  for centre in [app, applications] {
    c.addPath(CGPath(roundedRect: bandRect(centre), cornerWidth: 6, cornerHeight: 6, transform: nil))
    c.fillPath()
  }

  let middle = (app.x + applications.x) / 2
  c.setStrokeColor(grey(arrow))
  c.setLineWidth(2)
  c.setLineCap(.round)
  c.setLineJoin(.round)
  c.move(to: CGPoint(x: middle - 30, y: app.y))
  c.addLine(to: CGPoint(x: middle + 30, y: app.y))
  c.move(to: CGPoint(x: middle + 20, y: app.y - 10))
  c.addLine(to: CGPoint(x: middle + 30, y: app.y))
  c.addLine(to: CGPoint(x: middle + 20, y: app.y + 10))
  c.strokePath()
}

func write(_ image: CGImage, to path: String, dpi: Double) {
  let rep = NSBitmapImageRep(cgImage: image)
  rep.size = NSSize(width: Double(image.width) * 72 / dpi, height: Double(image.height) * 72 / dpi)
  try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: path))
}

/** Draws [image] upright in a rectangle given from the top left. */
func draw(_ image: NSImage, in rect: CGRect, _ c: CGContext) {
  var proposed = CGRect(origin: .zero, size: rect.size)
  guard let cg = image.cgImage(forProposedRect: &proposed, context: nil, hints: nil) else { return }
  c.saveGState()
  c.translateBy(x: rect.minX, y: rect.maxY)
  c.scaleBy(x: 1, y: -1)
  c.draw(cg, in: CGRect(origin: .zero, size: rect.size))
  c.restoreGState()
}

func drawName(_ name: String, under centre: CGPoint, colour: NSColor, _ c: CGContext) {
  let text = NSAttributedString(string: name, attributes: [.font: NSFont.systemFont(ofSize: 12), .foregroundColor: colour])
  let line = CTLineCreateWithAttributedString(text)
  let bounds = CTLineGetBoundsWithOptions(line, [])
  c.saveGState()
  c.translateBy(x: centre.x - bounds.width / 2, y: centre.y + icon / 2 + 18)
  c.scaleBy(x: 1, y: -1)
  c.textPosition = .zero
  CTLineDraw(line, c)
  c.restoreGState()
}

let arguments = CommandLine.arguments
guard arguments.count >= 2 else { fatalError("usage: dmg-background.swift <out.tiff> [preview.png]") }
let out = arguments[1]

let work = FileManager.default.temporaryDirectory.appendingPathComponent("j3-dmg-\(ProcessInfo.processInfo.processIdentifier)")
try! FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: work) }
let one = work.appendingPathComponent("dmg_background.png").path
let two = work.appendingPathComponent("dmg_background@2x.png").path
for (path, scale) in [(one, CGFloat(1)), (two, CGFloat(2))] {
  let c = context(scale: scale)
  drawBackground(c)
  write(c.makeImage()!, to: path, dpi: 72 * Double(scale))
}
// One file with both sizes, as Finder wants it for a sharp picture on any screen.
let tiffutil = Process()
tiffutil.executableURL = URL(fileURLWithPath: "/usr/bin/tiffutil")
tiffutil.arguments = ["-cathidpicheck", one, two, "-out", out]
try! tiffutil.run()
tiffutil.waitUntilExit()
guard tiffutil.terminationStatus == 0 else { fatalError("tiffutil ended with \(tiffutil.terminationStatus)") }

if arguments.count >= 3 {
  let appIcon = NSImage(contentsOfFile: URL(fileURLWithPath: out).deletingLastPathComponent().appendingPathComponent("product.icns").path)
  let folderIcon = NSWorkspace.shared.icon(forFile: "/Applications")
  let c = context(scale: 2, rows: 2)
  for (row, colour) in [(0, NSColor.black), (1, NSColor.white)] {
    c.saveGState()
    c.translateBy(x: 0, y: CGFloat(row) * height)
    drawBackground(c)
    for (image, centre, name) in [(appIcon, app, "j3"), (folderIcon, applications, "Applications")] {
      if let image { draw(image, in: CGRect(x: centre.x - icon / 2, y: centre.y - icon / 2, width: icon, height: icon), c) }
      drawName(name, under: centre, colour: colour, c)
    }
    c.restoreGState()
  }
  write(c.makeImage()!, to: arguments[2], dpi: 144)
}
