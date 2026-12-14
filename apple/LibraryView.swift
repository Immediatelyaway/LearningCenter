import AuthenticationServices
import SwiftUI
import UniformTypeIdentifiers

struct AppleWorkspace: View {
    @StateObject private var account = AppleAccount()
    var body: some View {
        LibraryView(account:account).id(account.subject)
            .onReceive(NotificationCenter.default.publisher(for:ASAuthorizationAppleIDProvider.credentialRevokedNotification)) { _ in
                account.logout()
            }
    }
}

private struct LibraryView: View {
    enum PickerMode { case cloud, files }
    @ObservedObject var account: AppleAccount
    @Environment(\.scenePhase) private var phase
    @State private var shelf: Shelf? = .device
    @State private var path = [String]()
    @State private var files = [Resource]()
    @State private var grant: FolderGrant?
    @State private var showingAccount = false
    @State private var picker: PickerMode?
    @State private var opened: Resource?
    @State private var query = ""
    @State private var error = ""
    @State private var busy = ""
    @State private var create = false
    @State private var newName = ""
    @State private var makeDocument = false
    @State private var removing: Resource?
    @State private var generation = UUID()
    private var bookmarkKey: String { "drive." + LibraryStorage.profile(account.subject) }
    private var current: Shelf { shelf ?? .device }
    @Environment(\.colorScheme) private var scheme
    @State private var tab:WorkspaceTab = .library
    @State private var panel=true
    @State private var overlay=false
    @State private var filter="全部"
    @State private var byType=false
    @State private var selecting=false
    @State private var selected=Set<URL>()
    @AppStorage("library-layout") private var layout=1
    @AppStorage("library-sidebar") private var sideWidth=238.0
    @GestureState private var delta=0.0
    private var c:WorkspacePalette { WorkspacePalette(scheme) }
    private var visible:[Resource] {
        files.filter { file in
            let value=byType ? file.ext : file.name
            guard query.isEmpty || value.localizedCaseInsensitiveContains(query) else { return false }
            switch filter {
            case "音视频": return file.media
            case "文稿":return !file.folder && !file.media
            case "文件夹":return file.folder
            default:return true
            }
        }
    }
    private func directory() throws -> URL {
        try path.reduce(LibraryStorage.root(current,user:account.subject,grant:grant)) { try LibraryStorage.child($0,$1) }
    }
    func switchShelf(_ next:Shelf) {
        shelf=next; overlay=false; path=[]; query=""; filter="全部"; selecting=false; selected=[]; reload()
    }
    var body: some View {
        GeometryReader { geo in
            let phone=geo.size.width<690 || geo.size.height<420
            let wide=geo.size.width>1020
            VStack(spacing:0) {
                HStack(spacing:0) {
                    if !phone { rail(false); Divider() }
                    if tab == .library {
                        if wide && panel { sidebar(wide); divider }
                        browser(phone,wide)
                    } else {
                        LearningTools(tab:tab,user:account.subject,colors:c).id(tab)
                    }
                }
                if phone { Divider(); rail(true) }
            }
            .frame(maxWidth:.infinity,maxHeight:.infinity)
            .background(c.page)
            .overlay(alignment:.leading) {
                if overlay && !wide {
                    Color.black.opacity(0.26).ignoresSafeArea().onTapGesture { overlay=false }
                    sidebar(false).shadow(color:.black.opacity(0.12),radius:12)
                }
            }
            .onChange(of:wide){ _,_ in overlay=false }
        }
        .font(.system(size:16)).foregroundStyle(c.ink).tint(c.accent)
        .onChange(of:phase) { _,next in if next == .active { reload() } }
        .onReceive(NotificationCenter.default.publisher(for:NSNotification.Name.NSUbiquityIdentityDidChange)) { _ in
            opened=nil; disconnect()
        }
        .onAppear {
            if let data=UserDefaults.standard.data(forKey:bookmarkKey) {
                do { try connect(FolderGrant.restore(data)) }
                catch { self.error="请重新选择 iCloud 云盘文件夹。" }
            }
            reload()
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(for:.seconds(5))
                if current == .cloud && phase == .active && opened == nil && busy.isEmpty && !Task.isCancelled { reload() }
            }
        }
        .disabled(!busy.isEmpty)
        .overlay { if !busy.isEmpty { ProgressView(busy).padding(24).background(.regularMaterial,in:RoundedRectangle(cornerRadius:16)) } }
        .sheet(isPresented:$showingAccount) { AccountPanel(account:account) }
        .sheet(item:$opened,onDismiss:reload) { resource in ReaderView(resource:resource) }
        .fileImporter(isPresented:Binding(get:{picker != nil},set:{_ in}),allowedContentTypes:picker == .cloud ? [.folder] : [.data],
                      allowsMultipleSelection:picker == .files,onCompletion:pick,onCancellation:{picker=nil})
        .alert("操作未完成",isPresented:Binding(get:{!error.isEmpty},set:{if !$0 { error="" }})) { Button("好",role:.cancel){} } message: { Text(error) }
        .alert(makeDocument ? "新建文稿" : "新建文件夹",isPresented:$create) {
            TextField("名称",text:$newName)
            Button("取消",role:.cancel){}
            Button("创建"){ createItem() }.disabled(newName.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
        }
        .confirmationDialog("删除「"+(removing?.name ?? "")+"」？",isPresented:Binding(get:{removing != nil},set:{if !$0 { removing=nil }}),titleVisibility:.visible,presenting:removing) { item in
            Button("删除",role:.destructive){ perform { try FileManager.default.removeItem(at:item.url) } }
        } message: { _ in Text(current == .cloud ? "将从 iCloud 云盘和同步设备删除此文件。" : "将永久删除资料库中的副本。") }
    }

    func rail(_ phone:Bool) -> some View {
        WorkspaceRail(tab:$tab,phone:phone,palette:c){ showingAccount=true }
    }
    var divider:some View {
        Rectangle().fill(c.border).frame(width:1).overlay {
            Color.clear.frame(width:8).contentShape(Rectangle()).gesture(DragGesture().updating($delta){ drag,state,_ in
                state=drag.translation.width
            }.onEnded { sideWidth=min(max(sideWidth+$0.translation.width,190),340) })
        }
    }
    func sidebar(_ wide:Bool) -> some View {
        VStack(alignment:.leading,spacing:6) {
            HStack {
                Text("资料库").font(.system(size:17,weight:.bold))
                Spacer()
                Button { if wide { panel=false } else { overlay=false } } label: {
                    Image(systemName:"sidebar.left").foregroundStyle(c.muted).frame(width:36,height:36)
                }.accessibilityLabel("收起目录")
            }.padding(.horizontal,6).padding(.bottom,12)
            ForEach(Shelf.allCases) { item in
                Button { switchShelf(item) } label: {
                    Label(item.rawValue,systemImage:item.icon)
                        .font(.system(size:15,weight:item==current ? .semibold : .regular))
                        .frame(maxWidth:.infinity,alignment:.leading).padding(10)
                        .foregroundStyle(item==current ? c.accent : c.muted)
                        .box(item==current ? c.accent.opacity(0.1) : .clear)
                }
            }
            if !files.isEmpty {
                Text("当前文件夹").font(.system(size:13,weight:.semibold)).foregroundStyle(c.muted).padding(.top,20).padding(.leading,10)
                ScrollView {
                    ForEach(files.filter(\.folder)) { folder in
                        Button { open(folder); overlay=false } label:{
                            Label(folder.name,systemImage:"folder").lineLimit(1).frame(maxWidth:.infinity,alignment:.leading).padding(9)
                        }
                    }
                }
            }
            Spacer()
            Button { showingAccount=true } label: {
                Label(account.profile?.nickname ?? "本机访客",systemImage:"person.crop.circle").padding(10)
            }
        }.buttonStyle(.plain).padding(.horizontal,12).padding(.vertical,18)
            .frame(width:wide ? min(max(sideWidth+delta,190),340) : 254)
            .frame(maxHeight:.infinity).background(c.sidebar)
    }
    func browser(_ phone:Bool,_ wide:Bool) -> some View {
        VStack(alignment:.leading,spacing:phone ? 9 : 14) {
            HStack(spacing:10) {
                if !wide || !panel {
                    Button { if wide { panel=true } else { overlay.toggle() } } label: {
                        Image(systemName:"sidebar.left").foregroundStyle(c.muted).frame(width:34,height:34)
                    }.accessibilityLabel("资料库目录")
                }
                VStack(alignment:.leading,spacing:5) {
                    Text(path.last ?? "我的资料库").font(.system(size:wide ? 24:20,weight:.bold)).lineLimit(1)
                    if wide { Text("管理视频、音频和文档，查找字幕。").font(.system(size:14)).foregroundStyle(c.muted) }
                }
                Spacer()
                if !wide { roots }
            }
            if phone { search }
            HStack(spacing:7) {
                if !phone { search }
                Menu {
                    Picker("筛选",selection:$filter) {
                        ForEach(["全部","音视频","文稿","文件夹"],id:\.self){ Text($0) }
                    }
                } label:{ tool("slider.horizontal.3",filter=="全部" ? "筛选" : filter,active:filter != "全部") }
                    .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
                if !phone { Spacer(minLength:0) }
                addMenu
                Button { selecting.toggle(); selected=[] } label:{ tool("checklist",selecting ? "完成" : "选择",active:selecting) }
                if phone { Spacer(minLength:0) }
                HStack(spacing:1) {
                    ForEach(0..<3,id:\.self) { i in
                        Button { layout=i } label:{
                            Image(systemName:["square.grid.2x2","list.bullet","list.dash.header.rectangle"][i])
                                .font(.system(size:15)).frame(width:34,height:34).foregroundStyle(layout==i ? c.accent : c.muted)
                                .box(layout==i ? c.accent.opacity(0.10) : .clear,stroke:layout==i ? c.accent.opacity(0.24) : .clear,radius:6)
                        }.accessibilityLabel(["网格","列表","详细信息"][i])
                    }
                }.padding(3).box(c.soft,stroke:c.border)
            }
            if selecting {
                HStack {
                    Text("已选择 \(selected.count) 项").foregroundStyle(c.muted)
                    Spacer()
                    if current == .device && grant == nil {
                        Button("连接 iCloud 云盘"){ picker = .cloud }
                    } else {
                        Button("复制到"+current.other.rawValue) {
                            perform { copy(Array(selected),to:try LibraryStorage.root(current.other,user:account.subject,grant:grant)) }
                            selecting=false; selected=[]
                        }.disabled(selected.isEmpty)
                    }
                }.font(.system(size:14))
            }
            VStack(spacing:0) {
                if layout != 0 {
                    HStack {
                        Text("名称"); Spacer()
                        if !phone {
                            Text("类型").frame(width:74,alignment:.leading)
                            Text("大小").frame(width:100,alignment:.leading)
                            if layout==2 { Text("更新时间").frame(width:115,alignment:.leading) }
                            Color.clear.frame(width:35)
                        }
                    }.font(.system(size:13,weight:.semibold)).foregroundStyle(c.muted)
                        .padding(.horizontal,12).frame(height:38).background(c.soft)
                    Divider()
                }
                contents(phone)
            }.frame(maxWidth:.infinity,maxHeight:.infinity).clipShape(RoundedRectangle(cornerRadius:10)).box(c.page,stroke:c.border,radius:10)
            Divider()
            HStack(spacing:6) {
                roots
                if !path.isEmpty {
                    Button { path.removeLast(); resetFolder() } label:{
                        Image(systemName:"arrow.up").frame(width:26,height:26)
                    }.accessibilityLabel("上一级")
                    Text(path.joined(separator:" / ")).lineLimit(1)
                }
                Spacer()
                Text("\(visible.count) 项").foregroundStyle(c.muted)
            }.font(.system(size:13,weight:.medium))
        }.buttonStyle(.plain).padding(.horizontal,phone ? 12 : 22).padding(.vertical,phone ? 8 : 18)
            .frame(maxWidth:.infinity,maxHeight:.infinity)
    }
    var roots:some View {
        Menu { ForEach(Shelf.allCases){ item in Button(item.rawValue,systemImage:item.icon){ switchShelf(item) } } }
        label: { Label(current.rawValue,systemImage:current.icon).font(.system(size:13,weight:.medium)).padding(.vertical,5) }
            .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
    }
    var search:some View {
        HStack(spacing:8) {
            Image(systemName:"magnifyingglass")
            TextField(byType ? "搜索扩展名…" : "搜索资源名称…",text:$query).textFieldStyle(.plain).frame(minWidth:65)
            if !query.isEmpty { Button { query="" } label:{ Image(systemName:"xmark") }.accessibilityLabel("清空搜索") }
            Divider()
            Menu {
                Button("资源信息"){ byType=false; query="" }
                Button("文件类型"){ byType=true; query="" }
            } label: {
                HStack { Text(byType ? "文件类型" : "资源信息"); Image(systemName:"chevron.down").font(.caption) }
            }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
        }.font(.system(size:15)).foregroundStyle(c.muted).padding(.horizontal,11).frame(maxWidth:445).frame(height:40).box(c.page,stroke:c.strong)
    }
    func tool(_ icon:String,_ label:String="",active:Bool=false) -> some View {
        HStack(spacing:6) {
            Image(systemName:icon)
            if !label.isEmpty { Text(label).fontWeight(.semibold) }
        }.font(.system(size:15)).lineLimit(1).padding(.horizontal,10).frame(height:40)
            .foregroundStyle(active ? c.page : c.ink).box(active ? c.accent : c.page,stroke:active ? .clear : c.strong)
    }
    var addMenu:some View {
        Menu {
            if current == .device || grant != nil {
                Button("添加资源",systemImage:"square.and.arrow.down"){ picker = .files }
                Button("新建文件夹",systemImage:"folder.badge.plus"){ newName=""; makeDocument=false; create=true }
                Button("新建文稿",systemImage:"doc.badge.plus"){ newName=""; makeDocument=true; create=true }
            }
            Button("刷新",systemImage:"arrow.clockwise"){ reload() }
            Divider()
            Button(grant == nil ? "连接 iCloud 云盘" : "更换 iCloud 文件夹",systemImage:"icloud"){ picker = .cloud }
            if grant != nil { Button("断开 iCloud 文件夹"){ disconnect() } }
            Button("账号与公告",systemImage:"person.crop.circle"){ showingAccount=true }
        } label: { tool("plus",active:true) }
        .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("新建或添加")
    }
    @ViewBuilder func contents(_ phone:Bool) -> some View {
        if current == .cloud && grant == nil {
            empty("icloud","连接 iCloud 云盘","选择各设备共用的云盘文件夹，映语将在其中建立「映语资料库」。","选择 iCloud 文件夹"){ picker = .cloud }
        } else if visible.isEmpty {
            if !query.isEmpty || filter != "全部" {
                empty("magnifyingglass","没有匹配的结果","试试其他关键词或调整筛选条件。","清空筛选"){ query=""; filter="全部" }
            } else {
                empty("folder","文件夹为空",current == .device ? "导入的副本保存在本机，可离线打开。" : "导入的文件将通过 iCloud 云盘同步。","选择资源"){ picker = .files }
            }
        } else {
            ScrollView {
                LazyVGrid(columns:layout==0 ? [GridItem(.adaptive(minimum:140),spacing:10)] : [GridItem(.flexible())],spacing:0) {
                    ForEach(visible){ item in row(item,phone) }
                }.padding(layout==0 ? 10 : 0)
            }.refreshable { reload() }
        }
    }
    func empty(_ icon:String,_ title:String,_ detail:String,_ action:String,work:@escaping ()->Void)->some View {
        ScrollView {
            VStack(spacing:10) {
                Image(systemName:icon).font(.system(size:32)).foregroundStyle(c.muted)
                Text(title).font(.headline)
                Text(detail).font(.system(size:14)).foregroundStyle(c.muted).multilineTextAlignment(.center)
                Button(action:work) { tool("square.and.arrow.down",action) }.padding(.top,4)
            }.padding(22).frame(maxWidth:.infinity)
        }.defaultScrollAnchor(.center)
    }
    func row(_ file:Resource,_ phone:Bool)->some View {
        let grid=layout==0
        let stack=grid ? AnyLayout(VStackLayout(spacing:8)) : AnyLayout(HStackLayout(spacing:10))
        return HStack {
            Button {
                if selecting && !file.folder && !file.pending {
                    if !selected.insert(file.url).inserted { selected.remove(file.url) }
                } else { open(file) }
            } label: {
                stack {
                    if selecting && !file.folder { Image(systemName:selected.contains(file.url) ? "checkmark.square.fill":"square") }
                    Image(systemName:file.pending ? "icloud.and.arrow.down":file.icon).font(.system(size:21)).foregroundStyle(c.muted)
                        .frame(width:grid ? nil : 70,height:grid ? 84:42).frame(maxWidth:grid ? .infinity : nil).box(c.page,stroke:c.border,radius:6)
                    VStack(alignment:.leading,spacing:4) {
                        Text(file.name).font(.system(size:15,weight:.semibold)).lineLimit(grid ? 2:1).truncationMode(.middle)
                        if phone || grid { Text(file.summary).font(.system(size:13)).foregroundStyle(c.muted) }
                    }.frame(maxWidth:.infinity,alignment:.leading)
                    if !phone && !grid {
                        Text(file.folder ? "文件夹":file.ext.uppercased()).frame(width:74,alignment:.leading)
                        Text(file.summary).frame(width:100,alignment:.leading)
                        if layout==2 { Text(file.date?.formatted(date:.numeric,time:.omitted) ?? "—").frame(width:115,alignment:.leading) }
                    }
                }.font(.system(size:13)).contentShape(Rectangle())
            }
            if !file.folder && !selecting {
                Menu { actions(file) } label: { Image(systemName:"ellipsis").frame(width:30,height:36) }
                    .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("更多操作")
            } else if !grid { Color.clear.frame(width:30,height:1) }
        }.padding(.horizontal,10).padding(.vertical,8)
            .background(selected.contains(file.url) ? c.rail : c.page)
            .overlay(alignment:.bottom){ if !grid { Divider() } }
            .contextMenu { if !file.folder { actions(file) } }
    }
    func resetFolder(){
        query=""; filter="全部"; selected=[]; selecting=false; reload()
    }
    @ViewBuilder func actions(_ item:Resource) -> some View {
        if !item.pending {
            ShareLink(item:item.url)
            Button("复制到"+current.other.rawValue,systemImage:current.other.icon) { copyOther(item) }
                .disabled(current == .device && grant == nil)
        }
        Button("删除",systemImage:"trash",role:.destructive) { removing=item }
    }
    func connect(_ folder:FolderGrant) throws {
        _ = try LibraryStorage.root(.cloud,user:account.subject,grant:folder)
        UserDefaults.standard.set(try folder.bookmark(),forKey:bookmarkKey)
        grant=folder
    }
    func disconnect() {
        grant=nil; UserDefaults.standard.removeObject(forKey:bookmarkKey)
        if current == .cloud { path=[]; reload() }
    }
    func reload() {
        let token=UUID()
        generation=token
        if current == .cloud && grant == nil { files=[]; return }
        do {
            let folder=try directory()
            if files.first?.url.deletingLastPathComponent().path != folder.path { files=[] }
            Task {
                let result=await Task.detached(priority:.utility) { Result { try LibraryStorage.list(folder) } }.value
                guard generation==token else { return }
                do { files=try result.get() }
                catch { files=[]; self.error=error.localizedDescription }
            }
        } catch { files=[]; self.error=error.localizedDescription }
    }
    func perform(_ work:()throws->Void) {
        do { try work() } catch { self.error=error.localizedDescription }
        reload()
    }
    func pick(_ result:Result<[URL],Error>) {
        defer { picker=nil }
        perform {
            let urls=try result.get()
            if picker == .cloud, let url=urls.first {
                try connect(FolderGrant(url)); switchShelf(.cloud)
            } else if picker == .files { copy(urls,to:try directory()) }
        }
    }
    func copyOther(_ item:Resource) {
        perform { copy([item.url],to:try LibraryStorage.root(current.other,user:account.subject,grant:grant)) }
    }
    func copy(_ urls:[URL],to folder:URL) {
        busy="正在导入…"
        Task {
            var failures=[String]()
            for (i,url) in urls.enumerated() {
                busy="正在复制 \(i+1) / \(urls.count)"
                do { try await Task.detached(priority:.utility) { try LibraryStorage.copy(url,into:folder) }.value }
                catch { failures.append(url.lastPathComponent+" · "+error.localizedDescription) }
            }
            busy=""; error=failures.joined(separator:"\n"); resetFolder()
        }
    }
    func createItem() {
        perform {
            let url=try LibraryStorage.child(directory(),newName + (makeDocument && !newName.hasSuffix(".md") ? ".md" : ""))
            if makeDocument { try LibraryStorage.save("",to:url) }
            else { try FileManager.default.createDirectory(at:url,withIntermediateDirectories:false) }
            query=""
        }
    }
    func open(_ item:Resource) {
        if item.pending { perform { try FileManager.default.startDownloadingUbiquitousItem(at:item.url) } }
        else if item.folder { path.append(item.name); resetFolder() }
        else { opened=item }
    }
}
