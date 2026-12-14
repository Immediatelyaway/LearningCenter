import Foundation

@main
struct StorageTests {
    static func main() throws {
        let fm=FileManager.default
        let root=fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at:root,withIntermediateDirectories:true)
        defer { try? fm.removeItem(at:root) }
        let directory=try LibraryStorage.child(root,"课程")
        try fm.createDirectory(at:directory,withIntermediateDirectories:false)
        let file=try LibraryStorage.child(root,"unit.md")
        try LibraryStorage.save("初稿",to:file)
        let original=try Data(contentsOf:file)
        try LibraryStorage.copy(file,into:directory)
        try LibraryStorage.copy(file,into:directory)
        let copies=try LibraryStorage.list(directory)
        precondition(Set(copies.map(\.name))==["unit.md","unit (2).md"])
        try LibraryStorage.save("修改",to:file,original:original)
        do { try LibraryStorage.save("过期",to:file,original:original); fatalError("stale edit") } catch {}
        do { try LibraryStorage.save("覆盖",to:file); fatalError("overwrite") } catch {}
        let saved=try String(contentsOf:file,encoding:.utf8)
        precondition(saved=="修改")
        precondition(LibraryStorage.profile("u1") != LibraryStorage.profile("u2"))
        for name in ["..","../test","a/b",".hidden",""] {
            do { _=try LibraryStorage.child(root,name); fatalError("invalid child") } catch {}
        }
        try fm.createSymbolicLink(at:root.appendingPathComponent("alias"),withDestinationURL:file)
        do { _=try LibraryStorage.child(root,"alias"); fatalError("unsafe link") } catch {}
        do { _=try FolderGrant(root); fatalError("non-iCloud folder") } catch {}
        let cue=Cue(id:0,start:2.25,end:3.5,text:"A subtitle")
        let parsed=Cue.parse(cue.srt)
        precondition(parsed.count==1 && parsed[0].start==cue.start && parsed[0].end==cue.end && parsed[0].text==cue.text)
        precondition(Cue.parse("WEBVTT\n\n00:07.000 --> 00:08.000\nOK\n").first?.start==7)
        print("Storage, collision, stale writes, scope and subtitle timing checks passed")
    }
}
