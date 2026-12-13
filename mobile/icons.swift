import AppKit
let folder = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory:true)
let mark = NSImage(contentsOf:folder.appendingPathComponent("mark.svg"))!
for size in [180,192,512,1024] {
    let canvas = CGContext(data:nil, width:size, height:size, bitsPerComponent:8, bytesPerRow:0,
        space:CGColorSpaceCreateDeviceRGB(), bitmapInfo:CGImageAlphaInfo.noneSkipLast.rawValue)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(cgContext:canvas,flipped:false)
    let rect = NSRect(x:0,y:0,width:size,height:size)
    NSColor(srgbRed:81/255,green:76/255,blue:223/255,alpha:1).setFill()
    rect.fill()
    mark.draw(in:rect)
    NSGraphicsContext.restoreGraphicsState()
    let bitmap = NSBitmapImageRep(cgImage:canvas.makeImage()!)
    let name = size == 180 ? "apple-touch-icon.png" : "icon-\(size).png"
    let file = size == 1024 ? URL(fileURLWithPath: CommandLine.arguments[2]) : folder.appendingPathComponent(name)
    try bitmap.representation(using:.png,properties:[:])!.write(to:file)
}
