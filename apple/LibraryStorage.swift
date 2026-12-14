import Foundation
import CryptoKit

enum Shelf: String, CaseIterable, Identifiable {
    case device = "本地资源", cloud = "iCloud 资源"
    var id: String { rawValue }
    var icon: String { self == .device ? "internaldrive" : "icloud" }
    var other: Shelf { self == .device ? .cloud : .device }
}

struct LibraryIssue: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

struct Resource: Identifiable, Hashable {
    let url: URL
    let folder: Bool
    let bytes: Int
    let date: Date?
    let pending: Bool
    let uploading: Bool
    var id: URL { url }
    var name: String { url.lastPathComponent }
    var ext: String { url.pathExtension.lowercased() }
    var media: Bool { ["mp4","m4v","mov","mkv","mp3","wav","aac","m4a","caf","aiff","flac","webm"].contains(ext) }
    var text: Bool { ["txt","md","srt","vtt","csv"].contains(ext) }
    var icon: String {
        if folder { return "folder.fill" }
        if media { return ["mp4","m4v","mov","mkv","webm"].contains(ext) ? "play.rectangle.fill" : "waveform" }
        if ["srt","vtt"].contains(ext) { return "captions.bubble" }
        return ext == "pdf" ? "doc.richtext" : "doc.text"
    }
    var summary: String {
        if pending { return "轻点下载" }
        if folder { return "文件夹" }
        return ByteCountFormatter.string(fromByteCount: Int64(bytes), countStyle: .file) + (uploading ? " · 同步中" : "")
    }
}

final class FolderGrant {
    let url: URL
    private let scoped: Bool
    init(_ folder: URL) throws {
        let active = folder.startAccessingSecurityScopedResource()
        let values = try? folder.resourceValues(forKeys: [.isDirectoryKey,.isUbiquitousItemKey,.isSymbolicLinkKey])
        #if os(macOS)
        let drive = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Mobile Documents/com~apple~CloudDocs").resolvingSymlinksInPath().path
        #else
        let drive = "/private/var/mobile/Library/Mobile Documents/com~apple~CloudDocs"
        #endif
        let path = folder.resolvingSymlinksInPath().path
        guard values?.isDirectory == true, values?.isSymbolicLink != true,
              values?.isUbiquitousItem == true || path == drive || path.hasPrefix(drive + "/") else {
            if active { folder.stopAccessingSecurityScopedResource() }
            throw LibraryIssue("请选择 iCloud 云盘中的文件夹。请确认系统已登录 iCloud 并打开云盘。")
        }
        scoped = active
        url = folder
    }
    deinit { if scoped { url.stopAccessingSecurityScopedResource() } }
    func bookmark() throws -> Data {
        #if os(macOS)
        if let data=try? url.bookmarkData(options:.withSecurityScope,includingResourceValuesForKeys:nil,relativeTo:nil) { return data }
        return try url.bookmarkData(options:.minimalBookmark,includingResourceValuesForKeys:nil,relativeTo:nil)
        #else
        return try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
        #endif
    }
    static func restore(_ data: Data) throws -> FolderGrant {
        var stale = false
        #if os(macOS)
        if let url=try? URL(resolvingBookmarkData:data,options:[.withSecurityScope,.withoutUI],relativeTo:nil,bookmarkDataIsStale:&stale) { return try FolderGrant(url) }
        let options: URL.BookmarkResolutionOptions = [.withoutUI]
        #else
        let options: URL.BookmarkResolutionOptions = [.withoutUI]
        #endif
        return try FolderGrant(URL(resolvingBookmarkData: data, options: options, relativeTo: nil, bookmarkDataIsStale: &stale))
    }
}

enum LibraryStorage {
    static func profile(_ subject: String) -> String {
        subject.isEmpty ? "访客" : SHA256.hash(data: Data(subject.utf8)).map { String(format:"%02x",$0) }.joined()
    }
    static func root(_ shelf: Shelf, user: String, grant: FolderGrant?) throws -> URL {
        let fm = FileManager.default
        let base: URL
        switch shelf {
        case .device:
            #if os(macOS)
            base = try fm.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true).appendingPathComponent("io.lingua.desktop")
            #else
            base = try fm.url(for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            #endif
        case .cloud:
            guard let grant else { throw LibraryIssue("请先连接 iCloud 云盘。") }
            base = grant.url
        }
        var directory = base
        for part in ["映语资料库",profile(user)] {
            directory = try child(directory,part)
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        return directory
    }
    static func child(_ folder: URL, _ name: String) throws -> URL {
        guard !name.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty,
              !name.hasPrefix("."), !name.contains("/"), !name.contains("\0"), !name.contains(":") else {
            throw LibraryIssue("请使用有效的文件名。")
        }
        let url = folder.appendingPathComponent(name)
        guard (try? url.resourceValues(forKeys:[.isSymbolicLinkKey]).isSymbolicLink) != true else {
            throw LibraryIssue("不支持符号链接。")
        }
        return url
    }
    static func list(_ folder: URL) throws -> [Resource] {
        let keys: Set<URLResourceKey> = [.isDirectoryKey,.isRegularFileKey,.fileSizeKey,.contentModificationDateKey,
            .isSymbolicLinkKey,.ubiquitousItemDownloadingStatusKey,.ubiquitousItemIsUploadingKey]
        return try FileManager.default.contentsOfDirectory(at:folder,includingPropertiesForKeys:Array(keys),options:[.skipsHiddenFiles])
            .compactMap { file -> Resource? in
                guard let v = try? file.resourceValues(forKeys:keys), v.isSymbolicLink != true,
                      v.isRegularFile == true || v.isDirectory == true else { return nil }
                return Resource(url:file,folder:v.isDirectory == true,bytes:v.fileSize ?? 0,date:v.contentModificationDate,
                                pending:v.ubiquitousItemDownloadingStatus == .notDownloaded, uploading:v.ubiquitousItemIsUploading == true)
            }.sorted { a,b in a.folder != b.folder ? a.folder : a.name.localizedStandardCompare(b.name) == .orderedAscending }
    }
    static func copy(_ source: URL, into folder: URL) throws {
        let active = source.startAccessingSecurityScopedResource()
        defer { if active { source.stopAccessingSecurityScopedResource() } }
        let fm = FileManager.default
        let values = try source.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey])
        guard values.isRegularFile == true, values.isSymbolicLink != true else { throw LibraryIssue("请选择普通文件。") }
        var dest = try child(folder,source.lastPathComponent)
        var n = 1
        while fm.fileExists(atPath:dest.path) {
            n += 1
            let suffix = source.pathExtension.isEmpty ? "" : "." + source.pathExtension
            dest = try child(folder,source.deletingPathExtension().lastPathComponent + " (\(n))" + suffix)
        }
        var error: NSError?
        var result: Result<Void,Error>?
        NSFileCoordinator().coordinate(readingItemAt:source,options:[],writingItemAt:dest,options:[],error:&error) { input,output in
            result = Result { try fm.copyItem(at:input,to:output) }
        }
        if let error { throw error }
        guard let result else { throw LibraryIssue("无法协调文件访问。") }
        try result.get()
    }
    static func save(_ text: String, to url: URL, original: Data? = nil) throws {
        var error: NSError?
        var result: Result<Void,Error>?
        NSFileCoordinator().coordinate(writingItemAt:url, options:[],error:&error) { file in
            result = Result {
                if let original {
                    guard try Data(contentsOf:file) == original else { throw LibraryIssue("文件已被其他设备修改，请先复制当前内容，再重新打开。") }
                    try Data(text.utf8).write(to:file,options:.atomic)
                } else {
                    try Data(text.utf8).write(to:file,options:.withoutOverwriting)
                }
            }
        }
        if let error { throw error }
        guard let result else { throw LibraryIssue("无法保存文件。") }
        try result.get()
    }
}
