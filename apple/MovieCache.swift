#if os(macOS)
import Foundation
import CryptoKit

enum MovieCache {
    static func compatibleMovie(_ source: URL, identity: String) throws -> URL {
        let fm = FileManager.default
        let attributes = try source.resourceValues(forKeys: [.fileSizeKey,.contentModificationDateKey])
        let signature = [identity,source.path,String(attributes.fileSize ?? 0),String(attributes.contentModificationDate?.timeIntervalSince1970 ?? 0)].joined(separator:"\n")
        let name = SHA256.hash(data: Data(signature.utf8)).map { String(format:"%02x",$0) }.joined()
        let folder = try fm.url(for:.cachesDirectory,in:.userDomainMask,appropriateFor:nil,create:true).appendingPathComponent("io.lingua/compatible-movies")
        try fm.createDirectory(at:folder,withIntermediateDirectories:true)
        let target = folder.appendingPathComponent(name+".mp4")
        if fm.fileExists(atPath:target.path) { return target }
        #if arch(arm64)
        let platform = "mac-aarch64"
        #else
        let platform = "mac-x64"
        #endif
        let bundled = Bundle.main.resourceURL?.appendingPathComponent("Service/"+platform+"/ffmpeg").path
        guard let binary = [bundled,"/opt/homebrew/bin/ffmpeg","/usr/local/bin/ffmpeg"].compactMap({ $0 }).first(where:fm.isExecutableFile(atPath:)) else {
            throw NSError(domain:"Lingua",code:1,userInfo:[NSLocalizedDescriptionKey:"本地播放 MKV 需要 FFmpeg。请安装 FFmpeg，再打开文件。"])
        }
        let temp = folder.appendingPathComponent(UUID().uuidString+".mp4")
        defer { try? fm.removeItem(at:temp) }
        let probe = URL(fileURLWithPath:binary).deletingLastPathComponent().appendingPathComponent("ffprobe")
        let inspect = Process(), pipe = Pipe()
        inspect.executableURL=probe
        inspect.arguments=["-v","error","-protocol_whitelist","file","-f","matroska","-select_streams","v:0","-show_entries","stream=codec_name,pix_fmt","-of","csv=p=0",source.path]
        inspect.standardOutput=pipe
        var copyVideo=false
        if (try? inspect.run()) != nil {
            let format=String(decoding:pipe.fileHandleForReading.readDataToEndOfFile(),as:UTF8.self)
            inspect.waitUntilExit()
            copyVideo=["h264,yuv420p","h264,yuvj420p"].contains(format.trimmingCharacters(in:.whitespacesAndNewlines))
        }
        let process=Process()
        process.executableURL=URL(fileURLWithPath:binary)
        process.arguments=["-nostdin","-v","error","-protocol_whitelist","file","-f","matroska","-i",source.path,"-map","0:v:0","-map","0:a:0?"] +
            (copyVideo ? ["-c:v","copy"] : ["-c:v","libx264","-preset","veryfast","-vf","pad=ceil(iw/2)*2:ceil(ih/2)*2","-pix_fmt","yuv420p"]) +
            ["-c:a","aac","-ac","2","-movflags","+faststart",temp.path]
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus==0 else { throw NSError(domain:"Lingua",code:2,userInfo:[NSLocalizedDescriptionKey:"MKV 兼容转换失败，请检查源文件和本机剩余空间。"]) }
        try fm.moveItem(at:temp,to:target)
        return target
    }

}
#endif
