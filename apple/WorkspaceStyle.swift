import SwiftUI

// Mirrors the shared workspace palette in frontend/src/styles/index.css.
struct WorkspacePalette {
    let dark: Bool
    init(_ scheme:ColorScheme) { dark=scheme == .dark }
    private func shade(_ light:Int,_ night:Int) -> Color {
        let rgb=dark ? night : light
        return Color(red:Double(rgb>>16)/255,green:Double(rgb>>8 & 255)/255,blue:Double(rgb & 255)/255)
    }
    var page:Color { dark ? .init(white:0.1) : .white }
    var sidebar:Color { shade(0xf7f8fb,0x20212b) }
    var rail:Color { shade(0xeef0f5,0x24252e) }
    var soft:Color { shade(0xf6f7fa,0x272831) }
    var border:Color { shade(0xe6e8ef,0x393c49) }
    var strong:Color { shade(0xd8dce7,0x494c59) }
    var ink:Color { shade(0x252736,0xeeeeff) }
    var muted:Color { shade(0x656b80,0xaeb3c9) }
    var accent:Color { dark ? .white : .black }
}
extension View {
    func box(_ color:Color,stroke:Color = .clear,radius:CGFloat=8) -> some View {
        background(color,in:RoundedRectangle(cornerRadius:radius))
            .overlay(RoundedRectangle(cornerRadius:radius).strokeBorder(stroke).allowsHitTesting(false))
            .contentShape(Rectangle())
    }
}

enum WorkspaceTab:String, CaseIterable, Identifiable {
    case library="资料库",plans="计划",tests="自测",words="词典",agent="智能体",settings="更多"
    var id:Self { self }
    var icon:String {
        switch self {
        case .library:return "house"
        case .plans:return "calendar"
        case .tests:return "checklist"
        case .words:return "book"
        case .agent:return "bubble.left.and.text.bubble.right"
        case .settings:return "slider.horizontal.3"
        }
    }
}

struct WorkspaceRail:View {
    @Binding var tab: WorkspaceTab
    let phone:Bool
    let palette:WorkspacePalette
    let account:()->Void
    var body: some View {
        let layout=phone ? AnyLayout(HStackLayout(spacing:0)) : AnyLayout(VStackLayout(spacing:9))
        layout {
            ForEach(WorkspaceTab.allCases) { section in
                if section == .settings && !phone { Spacer() }
                Button {
                    if section == .settings { account() } else { tab=section }
                } label:{
                    VStack(spacing:3) {
                        Image(systemName:section.icon).font(.system(size:17)).frame(height:21)
                        if phone { Text(section.rawValue).font(.system(size:11,weight:.medium)).lineLimit(1) }
                    }
                    .frame(minWidth:phone ? 38 : 40,maxWidth:phone ? .infinity : 40,minHeight:phone ? 48 : 40)
                    .foregroundStyle(tab==section ? palette.page : palette.muted)
                    .box(tab==section ? palette.accent : .clear)
                }.buttonStyle(.plain).accessibilityLabel(section.rawValue).help(section.rawValue)
            }
            if !phone {
                Button(action:account){ Image(systemName:"person.crop.circle").font(.title2).padding(8) }.buttonStyle(.plain)
                    .accessibilityLabel("账号与公告")
            }
        }.padding(.horizontal,7).padding(.vertical,phone ? 5 : 14)
            .frame(width:phone ? nil : 56).background(phone ? palette.page : palette.rail)
    }
}

struct LearningTools: View {
    let tab: WorkspaceTab
    let user: String
    let colors:WorkspacePalette
    private struct Entry:Codable,Identifiable {
        let id:UUID
        var title:String
        var detail:String
        var complete:Bool
    }
    @State private var rows=[Entry]()
    @State private var title=""
    @State private var detail=""
    @State private var index=0
    @State private var revealed=false
    private var key:String { "learning."+LibraryStorage.profile(user)+(tab == .plans ? ".plans" : ".words") }
    private var plans:Bool { tab == .plans }
    var body: some View {
        VStack(alignment:.leading,spacing:20) {
            Text(plans ? "学习计划" : tab == .tests ? "单词自测" : tab == .words ? "本机词典" : "智能体")
                .font(.system(size:23,weight:.bold))
            if tab == .agent { DeviceChat() }
            else if tab == .tests {
                if rows.isEmpty { Text("在词典中添加单词后即可开始自测。").foregroundStyle(colors.muted) }
                else {
                    let entry=rows[index % rows.count]
                    VStack(spacing:24) {
                        Text("\(index % rows.count+1) / \(rows.count)").foregroundStyle(colors.muted)
                        Text(entry.title).font(.title.bold())
                        if revealed { Text(entry.detail) }
                        Button(revealed ? "下一词" : "显示释义") { if revealed { index+=1 }; revealed.toggle() }
                            .buttonStyle(.borderedProminent)
                    }.padding(30).frame(maxWidth:.infinity).box(colors.page,stroke:colors.border)
                }
            } else {
                HStack {
                    TextField(plans ? "输入学习任务" : "添加单词",text:$title)
                        .textFieldStyle(.plain).padding(10).box(colors.page,stroke:colors.strong)
                    if !plans { TextField("释义",text:$detail).textFieldStyle(.plain).padding(10).box(colors.page,stroke:colors.strong) }
                    Button {
                        rows.append(Entry(id:UUID(),title:title,detail:detail,complete:false))
                        title=""; detail=""; persist()
                    } label: { Image(systemName:"plus").padding(12).foregroundStyle(colors.page).box(colors.accent) }
                        .buttonStyle(.plain).accessibilityLabel("添加")
                        .disabled(title.trimmingCharacters(in:.whitespaces).isEmpty || (!plans && detail.isEmpty))
                }
                if plans {
                    Text("已完成 \(rows.filter(\.complete).count) / \(rows.count)").foregroundStyle(colors.muted)
                    ProgressView(value:Double(rows.filter(\.complete).count),total:Double(max(rows.count,1)))
                }
                ScrollView {
                    ForEach(rows) { item in
                        HStack {
                            if plans {
                                Button {
                                    if let i=rows.firstIndex(where:{$0.id==item.id}) { rows[i].complete.toggle(); persist() }
                                } label: { Image(systemName:item.complete ? "checkmark.square.fill" : "square") }
                            }
                            Text(item.title).strikethrough(item.complete).textSelection(.enabled)
                            Spacer()
                            Text(item.detail).foregroundStyle(colors.muted)
                            Button { rows.removeAll{$0.id==item.id}; persist() } label:{ Image(systemName:"minus.circle").padding(8) }
                                .accessibilityLabel("移除")
                        }.buttonStyle(.plain)
                        Divider()
                    }
                }
            }
            Spacer(minLength:0)
        }.padding(22).frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
            .onAppear { if let data=UserDefaults.standard.data(forKey:key),let saved=try? JSONDecoder().decode([Entry].self,from:data) { rows=saved } }
    }
    func persist(){ UserDefaults.standard.set(try? JSONEncoder().encode(rows),forKey:key) }
}
