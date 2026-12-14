import AppKit
import WebKit

@MainActor
final class EmbeddedService {
    static let lite = Bundle.main.object(forInfoDictionaryKey: "LinguaLite") as? Bool == true
    static let grants = FileManager.default.temporaryDirectory.appendingPathComponent("lingua-grants-" + UUID().uuidString)
    #if arch(arm64)
    nonisolated static let runtime = "mac-aarch64"
    #else
    nonisolated static let runtime = "mac-x64"
    #endif

    // AVFoundation cannot always read MKV metadata before the playback copy is ready.
    nonisolated static func durationMs(_ video: URL) -> Int? {
        let probe = Process(), output = Pipe()
        probe.executableURL = Bundle.main.resourceURL?.appendingPathComponent("Service/"+runtime+"/ffprobe")
        probe.arguments = ["-v","error","-protocol_whitelist","file,pipe","-show_entries","format=duration",
                           "-of","default=nw=1:nk=1","-i",video.path]
        probe.standardOutput = output
        probe.standardError = FileHandle.nullDevice
        do { try probe.run() } catch { return nil }
        let deadline = ProcessInfo.processInfo.systemUptime + 8
        while probe.isRunning {
            if ProcessInfo.processInfo.systemUptime >= deadline { probe.terminate(); return nil }
            Thread.sleep(forTimeInterval: 0.05)
        }
        guard probe.terminationStatus == 0,
              let text = String(data: output.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8),
              let seconds = Double(text.trimmingCharacters(in: .whitespacesAndNewlines)),
              seconds.isFinite, seconds > 0, seconds < Double(Int.max)/1000 else { return nil }
        return Int(seconds*1000)
    }

    private var child: Process?
    private var input: Pipe?
    var running: Bool { child?.isRunning == true }

    // A private pipe supplies the port and a fresh cookie. Never put credentials in URLs or argv.
    func start(onExit: @escaping @MainActor () -> Void) async throws -> URL {
        let files = FileManager.default
        let root = try files.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            .appendingPathComponent(Self.lite ? "Lingua Lite" : "Lingua Desktop")
        try files.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        try files.createDirectory(at: Self.grants, withIntermediateDirectories: true, attributes: [.posixPermissions:0o700])
        let service = Bundle.main.resourceURL!.appendingPathComponent("Service")
        let arch = Self.runtime
        let process = Process(), request = Pipe(), response = Pipe()
        process.currentDirectoryURL = root
        process.executableURL = service.appendingPathComponent("\(arch)/jre/bin/java")
        process.arguments = ["-Xmx640m","-Djava.awt.headless=true","-jar",service.appendingPathComponent("service.jar").path,service.path,arch,""]
        process.environment = ["LINGUA_MEDIA_GRANTS":Self.grants.path,"HOME":NSHomeDirectory(),"TMPDIR":NSTemporaryDirectory(),"LANG":"en_US.UTF-8","PATH":"/usr/bin:/bin"]
        process.standardInput = request
        process.standardOutput = response
        let log = root.appendingPathComponent("startup.log")
        files.createFile(atPath: log.path, contents: nil, attributes: [.posixPermissions:0o600])
        process.standardError = try FileHandle(forWritingTo: log)
        try process.run()
        child = process
        input = request
        let timeout = Task {
            try await Task.sleep(for:.seconds(60))
            if process.isRunning { process.terminate() }
        }
        defer { timeout.cancel() }
        let line = await Task.detached {
            var bytes = Data()
            while bytes.count < 128 {
                let block = response.fileHandleForReading.availableData
                guard !block.isEmpty else { break }
                bytes.append(block)
                if bytes.contains(10) { break }
            }
            return String(decoding:bytes, as:UTF8.self)
        }.value
        let parts = line.split(whereSeparator:\.isWhitespace)
        guard parts.count == 2, let port = UInt16(parts[0]), port > 0, parts[1].count == 44,
              let cookie = HTTPCookie(properties:[.name:"LINGUA_APP",.value:String(parts[1]),
                .domain:"127.0.0.1",.path:"/",.discard:"TRUE",HTTPCookiePropertyKey("HttpOnly"):"TRUE"]) else {
            stop()
            throw CocoaError(.executableLoad)
        }
        await Self.store.httpCookieStore.setCookie(cookie)
        process.terminationHandler = { [weak self] ended in
            Task { @MainActor in
                if self?.child === ended { self?.child = nil; onExit() }
            }
        }
        return URL(string:"http://127.0.0.1:\(port)")!
    }
    static let store = WKWebsiteDataStore(forIdentifier: UUID(uuidString:
        lite ? "FF5DC166-D42B-4F55-8865-A456FF4F67BC" : "8F9AD2CA-448A-4022-AF66-E31AC4496010")!)

    func stop() {
        try? FileManager.default.removeItem(at: Self.grants)
        child?.terminationHandler = nil
        try? input?.fileHandleForWriting.close()
        input = nil
        child = nil
    }
}
