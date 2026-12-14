import Foundation
import AVFoundation
import ImageIO

/// One decoder at a time. Cache only small thumbnails, never pass the media stream to JavaScript.
actor MediaPreviews {
    private let cache=NSCache<NSString, NSString>()
    init() { cache.countLimit=100 }
    func image(_ handle:PlayingFile) -> String? {
        let file=handle.resource
        guard !Catalog.audio.contains(file.ext) else { return nil }
        let key=(handle.id+"-"+String(file.bytes)+"-"+String(file.date?.timeIntervalSince1970 ?? 0)) as NSString
        if let encoded=cache.object(forKey:key) { return encoded as String }
        let asset=AVURLAsset(url:file.url)
        let generator=AVAssetImageGenerator(asset:asset)
        generator.appliesPreferredTrackTransform=true
        generator.maximumSize=CGSize(width:400,height:240)
        guard let image=try? generator.copyCGImage(at:.zero,actualTime:nil) else { return nil }
        let bytes=NSMutableData()
        guard let encoder=CGImageDestinationCreateWithData(bytes,"public.jpeg" as CFString,1,nil) else { return nil }
        CGImageDestinationAddImage(encoder,image,[kCGImageDestinationLossyCompressionQuality:0.7] as CFDictionary)
        guard CGImageDestinationFinalize(encoder) else { return nil }
        let result="data:image/jpeg;base64,"+bytes.base64EncodedString()
        cache.setObject(result as NSString,forKey:key)
        return result
    }
}

/// Only opaque identifiers from this catalog may cross into the embedded UI.
/// Bookmarks never leave the native process.
struct MediaLink: Codable {
    let id: String
    let name: String
    let folder: String
    let bookmark: Data
    func resolve() throws -> URL {
        var stale = false
        #if os(macOS)
        let options: URL.BookmarkResolutionOptions = [.withoutUI]
        #else
        let options: URL.BookmarkResolutionOptions = []
        #endif
        return try URL(resolvingBookmarkData:bookmark, options:options, relativeTo:nil, bookmarkDataIsStale:&stale)
    }
}

final class PlayingFile: Identifiable {
    let id: String
    let resource: Resource
    private let active: Bool
    init(id: String, resource: Resource) {
        self.id=id
        self.resource=resource
        active=resource.url.startAccessingSecurityScopedResource()
    }
    deinit { if active { resource.url.stopAccessingSecurityScopedResource() } }
}

struct Catalog {
    static let audio: Set<String> = ["mp3","wav","aac","m4a","caf","aiff","flac"]
    static let formats = audio.union(["mp4","m4v","mov","mkv","webm"])
    var rows = [[String:Any]]()
    var files = [String:Resource]()
    var directories = [String:URL]()
    var links = [MediaLink]()
    var warnings = [String]()

    static func storage(_ name:String) throws -> URL {
        let base = try FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:true)
            .appendingPathComponent("io.lingua.desktop/offline-v1",isDirectory:true)
        try FileManager.default.createDirectory(at:base,withIntermediateDirectories:true)
        return base.appendingPathComponent(name)
    }

    static func bookmark(_ url:URL, folder:String) throws -> MediaLink {
        let active=url.startAccessingSecurityScopedResource()
        defer { if active { url.stopAccessingSecurityScopedResource() } }
        let values=try url.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey])
        guard formats.contains(url.pathExtension.lowercased()), values.isRegularFile == true, values.isSymbolicLink != true else {
            throw LibraryIssue("请选择支持的音视频文件。")
        }
        let data=try url.bookmarkData(options:.minimalBookmark,includingResourceValuesForKeys:nil,relativeTo:nil)
        return MediaLink(id:"link-"+LibraryStorage.profile(url.standardizedFileURL.path),name:url.lastPathComponent,folder:folder,bookmark:data)
    }

    static func readLinks() throws -> [MediaLink] {
        let url=try storage("links.json")
        if !FileManager.default.fileExists(atPath:url.path) { return [] }
        return try JSONDecoder().decode([MediaLink].self,from:Data(contentsOf:url))
    }
    static func saveLinks(_ links:[MediaLink]) throws {
        try JSONEncoder().encode(links).write(to:storage("links.json"),options:.atomic)
    }

    static func scan(_ grant:FolderGrant?) throws -> Catalog {
        var catalog=Catalog()
        try catalog.walk(LibraryStorage.root(.device,user:"",grant:nil),id:"device")
        if let grant {
            do { try catalog.walk(LibraryStorage.root(.cloud,user:"",grant:grant),id:"cloud") }
            catch { catalog.warnings.append("iCloud 云盘暂时不可用，请重新连接。") }
        }
        catalog.links=try readLinks()
        for link in catalog.links {
            let parent = catalog.directories[link.folder] == nil ? "device" : link.folder
            do {
                let url=try link.resolve()
                let active=url.startAccessingSecurityScopedResource()
                defer { if active { url.stopAccessingSecurityScopedResource() } }
                let meta=try url.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey,.fileSizeKey,.contentModificationDateKey])
                guard meta.isRegularFile == true,meta.isSymbolicLink != true,formats.contains(url.pathExtension.lowercased()) else {
                    throw LibraryIssue("源文件不可用")
                }
                let item=Resource(url:url,folder:false,bytes:meta.fileSize ?? 0,date:meta.contentModificationDate,pending:false,uploading:false)
                catalog.append(item,id:link.id,parent:parent,linked:true)
            } catch {
                catalog.rows.append(["id":link.id,"name":link.name,"parent":parent,"linked":true,"unavailable":true])
            }
        }
        return catalog
    }

    private mutating func walk(_ folder:URL,id:String) throws {
        let children=try LibraryStorage.list(folder)
        directories[id]=folder
        for item in children where item.folder || Self.formats.contains(item.ext) {
            let key=LibraryStorage.profile(id+"/"+item.name)
            if item.folder {
                do {
                    try walk(item.url,id:key)
                    rows.append(["id":key,"name":item.name,"parent":id,"folder":true])
                } catch { warnings.append("无法读取文件夹「"+item.name+"」。") }
            } else { append(item,id:key,parent:id,linked:false) }
        }
    }

    private mutating func append(_ item:Resource,id:String,parent:String,linked:Bool) {
        files[id]=item
        let defaults=UserDefaults.standard
        let position=defaults.double(forKey:"position."+LibraryStorage.profile(item.url.path))
        let date=item.date ?? Date(timeIntervalSince1970:0)
        rows.append(["id":id,"parent":parent,"name":item.name,"bytes":item.bytes,
                     "audio":Self.audio.contains(item.ext),"date":date.timeIntervalSince1970*1000,
                     "linked":linked,"pending":item.pending,"uploading":item.uploading,
                     "duration":defaults.double(forKey:"duration."+id)*1000,"position":position*1000])
    }

    func directory(_ id:String) throws -> URL {
        guard let file=directories[id] else { throw LibraryIssue("找不到目标文件夹，请刷新。") }
        var current=file
        while true {
            let meta=try current.resourceValues(forKeys:[.isSymbolicLinkKey,.isDirectoryKey])
            guard meta.isSymbolicLink != true, meta.isDirectory == true else { throw LibraryIssue("目录已变化，请刷新。") }
            if current==directories["device"] || current==directories["cloud"] { return file }
            let parent=current.deletingLastPathComponent()
            guard parent.path != current.path else { throw LibraryIssue("目录授权失效。") }
            current=parent
        }
    }
    func ready(_ id:String) throws -> PlayingFile {
        guard let file=files[id] else { throw LibraryIssue("找不到媒体，请连接原设备后刷新或重新添加链接。") }
        let handle=PlayingFile(id:id,resource:file)
        let values=try file.url.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey])
        guard values.isRegularFile==true,values.isSymbolicLink != true else { throw LibraryIssue("源文件已变更。") }
        if file.pending {
            try FileManager.default.startDownloadingUbiquitousItem(at:file.url)
            throw LibraryIssue("已请求从 iCloud 下载，完成后请刷新资料库。")
        }
        return handle
    }
}
