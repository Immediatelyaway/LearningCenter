import Foundation
import Network
import UniformTypeIdentifiers

// Streams byte ranges on loopback. Each URL is an unguessable capability for one selected file.
final class LocalPlayback {
    private let listener: NWListener
    private let queue = DispatchQueue(label: "io.lingua.local-playback")
    private let allowedOrigin: String
    private var boundPort: NWEndpoint.Port?
    private var files: [String: URL] = [:]
    private var keys: [URL: String] = [:]
    private var movie: (token: String, stream: MatroskaStream)?
    func url(for stream: MatroskaStream) -> URL? {
        queue.sync {
            guard let port = boundPort, port != .any else { return nil }
            let token = UUID().uuidString + UUID().uuidString
            movie = (token, stream)
            return URL(string: "http://127.0.0.1:\(port.rawValue)/\(token)/index.m3u8")
        }
    }

    private var order: [String] = []

    init(origin: URL) throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        listener = try NWListener(using: parameters)
        var address = URLComponents(url: origin, resolvingAgainstBaseURL: false)
        address?.path = ""
        // A browser's Origin header omits an explicitly configured default port.
        if (address?.scheme == "http" && address?.port == 80)
            || (address?.scheme == "https" && address?.port == 443) {
            address?.port = nil
        }
        allowedOrigin = address?.string ?? ""
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { connection.cancel(); return }
            connection.start(queue: self.queue)
            self.receive(connection, Data())
        }
        listener.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            if case .ready = state { self.boundPort = self.listener.port }
            else { self.boundPort = nil }
        }
        listener.start(queue: queue)
    }

    deinit { listener.cancel() }

    func url(for file: URL) -> URL? {
        queue.sync {
            guard let port = boundPort, port != .any else { return nil }
            let token = keys[file] ?? UUID().uuidString + UUID().uuidString
            if keys[file] == nil {
                if order.count == 32 {
                    let removed = order.removeFirst()
                    if let old = files.removeValue(forKey: removed) { keys.removeValue(forKey: old) }
                }
                files[token] = file
                keys[file] = token
            }
            touch(token)
            return URL(string: "http://127.0.0.1:\(port.rawValue)/\(token)")
        }
    }

    private func touch(_ token: String) {
        guard order.last != token else { return }
        order.removeAll { $0 == token }
        order.append(token)
    }

    func revoke(_ file: URL) {
        queue.sync {
            if let token = keys.removeValue(forKey: file) {
                files.removeValue(forKey: token)
                order.removeAll { $0 == token }
            }
        }
    }

    private func receive(_ connection: NWConnection, _ accumulated: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, complete, error in
            guard let self, error == nil, let data else { connection.cancel(); return }
            let request = accumulated + data
            guard request.count <= 16384 else { connection.cancel(); return }
            if let end = request.range(of: Data("\r\n\r\n".utf8)) {
                self.respond(connection, String(decoding: request[..<end.lowerBound], as: UTF8.self))
            } else if !complete {
                self.receive(connection, request)
            } else { connection.cancel() }
        }
    }

    private func respond(_ connection: NWConnection, _ request: String) {
        let lines = request.components(separatedBy: "\r\n")
        let start = lines[0].split(separator: " ")
        let path = start.dropFirst().first ?? ""
        let token = String(path.dropFirst())
        guard start.count == 3, start[0] == "GET" || start[0] == "HEAD", path.hasPrefix("/"),
              !token.isEmpty else { connection.cancel(); return }
        let range = lines.first { $0.lowercased().hasPrefix("range:") }?.dropFirst(6).trimmingCharacters(in: .whitespaces)
        let head = start[0] == "HEAD"
        if let movie, token.hasPrefix(movie.token + "/") {
            let name = String(token.dropFirst(movie.token.count+1))
            if name == "index.m3u8" {
                let list = movie.stream.playlist
                let header = "HTTP/1.1 200 OK\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: \(list.count)\r\nAccess-Control-Allow-Origin: \(allowedOrigin)\r\n\r\n"
                finish(connection, head ? header : header + String(decoding:list,as:UTF8.self))
                return
            }
            if name.hasSuffix(".ts"), let index = Int(name.dropLast(3)) {
                MatroskaStream.worker.async { [weak self] in
                    guard let self, self.queue.sync(execute: { self.movie?.token == movie.token }) else {
                        connection.cancel(); return
                    }
                    let file = movie.stream.segment(index)
                    self.queue.async { self.serve(connection,file,head,range,"video/mp2t") }
                }
                return
            }
        }
        if files[token] != nil { touch(token) }
        serve(connection,files[token],head,range,nil)
    }

    private func serve(_ connection: NWConnection, _ file: URL?, _ head: Bool, _ range: String?, _ type: String?) {
        guard let file,
              let attributes = try? FileManager.default.attributesOfItem(atPath: file.path),
              let size = (attributes[.size] as? NSNumber)?.uint64Value, size > 0,
              let handle = try? FileHandle(forReadingFrom: file) else {
            finish(connection, "HTTP/1.1 404 Not Found\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
            return
        }
        guard let interval = Self.interval(range, size: size) else {
            try? handle.close()
            finish(connection, "HTTP/1.1 416 Range Not Satisfiable\r\nConnection: close\r\nContent-Range: bytes */\(size)\r\nContent-Length: 0\r\n\r\n")
            return
        }
        let mime = type ?? UTType(filenameExtension: file.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
        let count = interval.upperBound - interval.lowerBound + 1
        let status = range == nil ? "200 OK" : "206 Partial Content"
        var headers = "HTTP/1.1 \(status)\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Type: \(mime)\r\nContent-Length: \(count)\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: \(allowedOrigin)\r\n"
        if range != nil { headers += "Content-Range: bytes \(interval.lowerBound)-\(interval.upperBound)/\(size)\r\n" }
        headers += "\r\n"
        if head {
            try? handle.close()
            finish(connection, headers)
            return
        }
        do { try handle.seek(toOffset: interval.lowerBound) }
        catch { try? handle.close(); connection.cancel(); return }
        connection.send(content: Data(headers.utf8), completion: .contentProcessed { [weak self] error in
            guard error == nil, let self else { try? handle.close(); connection.cancel(); return }
            self.stream(connection, handle, count)
        })
    }

    private func stream(_ connection: NWConnection, _ file: FileHandle, _ remaining: UInt64) {
        guard remaining > 0, let data = try? file.read(upToCount: Int(min(remaining, 256 * 1024))), !data.isEmpty else {
            try? file.close()
            connection.cancel()
            return
        }
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            guard error == nil, let self else { try? file.close(); connection.cancel(); return }
            self.stream(connection, file, remaining - UInt64(data.count))
        })
    }

    private func finish(_ connection: NWConnection, _ response: String) {
        connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in connection.cancel() })
    }

    static func interval(_ range: String?, size: UInt64) -> ClosedRange<UInt64>? {
        guard size > 0 else { return nil }
        guard let range else { return 0...(size - 1) }
        guard range.hasPrefix("bytes=") else { return nil }
        let bounds = range.dropFirst(6).split(separator: "-", omittingEmptySubsequences: false)
        guard bounds.count == 2 else { return nil }
        if bounds[0].isEmpty, let suffix = UInt64(bounds[1]), suffix > 0 {
            return (size - min(size, suffix))...(size - 1)
        }
        guard let first = UInt64(bounds[0]), first < size else { return nil }
        if bounds[1].isEmpty { return first...(size - 1) }
        guard let last = UInt64(bounds[1]), last >= first else { return nil }
        return first...min(last, size - 1)
    }
}
