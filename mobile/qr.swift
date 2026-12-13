import CoreImage
import Foundation
guard let value = readLine(), let filter = CIFilter(name: "CIQRCodeGenerator") else { exit(1) }
filter.setValue(Data(value.utf8), forKey: "inputMessage")
guard let qr = filter.outputImage else { exit(1) }
let side = Int(qr.extent.width)
var values = [UInt8](repeating:0, count:side*side)
CIContext(options:[.useSoftwareRenderer:true]).render(qr,toBitmap:&values,rowBytes:side,bounds:qr.extent,format:.L8,colorSpace:nil)
guard values.contains(where:{$0>128}) else { exit(1) }
func dark(_ x:Int,_ y:Int) -> Bool {
    x>=0 && y>=0 && x<side && y<side && values[y*side+x]<128
}
for y in stride(from:-4,to:side+4,by:2) {
    var row = ""
    for x in -4..<side+4 {
        row += [" ","▀","▄","█"][(dark(x,y) ? 1:0) + (dark(x,y+1) ? 2:0)]
    }
    print("\u{1b}[30;107m"+row+"\u{1b}[0m")
}
