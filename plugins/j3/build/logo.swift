// Draws the picture the platform shows while j3 starts, community-resources/resources/j3_logo.png and j3_logo@2x.png:
// j3's icon on j3's dark ground, 640 x 400.
//
//   swift plugins/j3/build/logo.swift build/idea-community-images/mac/product.icns community-resources/resources
import AppKit

let arguments = CommandLine.arguments
guard arguments.count == 3, let icon = NSImage(contentsOfFile: arguments[1]) else { fatalError("usage: logo.swift <icon.icns> <folder>") }
let width: CGFloat = 640
let height: CGFloat = 400
let side: CGFloat = 160

for (name, scale) in [("j3_logo.png", CGFloat(1)), ("j3_logo@2x.png", CGFloat(2))] {
  let c = CGContext(
    data: nil, width: Int(width * scale), height: Int(height * scale), bitsPerComponent: 8, bytesPerRow: 0,
    space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
  c.scaleBy(x: scale, y: scale)
  c.setFillColor(CGColor(srgbRed: 0x13 / 255.0, green: 0x14 / 255.0, blue: 0x16 / 255.0, alpha: 1))
  c.fill(CGRect(x: 0, y: 0, width: width, height: height))
  var proposed = CGRect(x: 0, y: 0, width: side * scale, height: side * scale)
  c.draw(icon.cgImage(forProposedRect: &proposed, context: nil, hints: nil)!, in: CGRect(x: (width - side) / 2, y: (height - side) / 2, width: side, height: side))
  let rep = NSBitmapImageRep(cgImage: c.makeImage()!)
  try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: arguments[2]).appendingPathComponent(name))
}
