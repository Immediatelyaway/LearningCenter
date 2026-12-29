using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Net;
using System.Net.Http;
using System.Diagnostics;
using System.Windows.Forms;
using System.Threading.Tasks;
using Microsoft.Web.WebView2.WinForms;
using Microsoft.Web.WebView2.Core;
[assembly:System.Reflection.AssemblyVersion(Release.Version)]

class Workspace : Form {
    sealed class Tab {
        public readonly string id=Guid.NewGuid().ToString();
        public string title="资料库";
        public readonly WebView2 page=new WebView2 { Dock=DockStyle.Fill };
    }
    readonly List<Tab> tabs=new List<Tab>();
    Tab active;
    CoreWebView2Environment environment;
    bool tabBusy;
    void PublishTabs() {
        var items=tabs.Select(t=>new {t.id,t.title}).ToArray();
        var json=new System.Web.Script.Serialization.JavaScriptSerializer();
        foreach(var t in tabs) {
            var core=t.page.CoreWebView2;
            if(core!=null && OwnPage(core.Source))
                core.PostWebMessageAsJson(json.Serialize(new {type="workspace-tabs",current=t.id,active=active.id,items}));
        }
    }
    void Activate(Tab tab) {
        if(active!=tab) {
            var previous=active;
            active=tab;
            active.page.Visible=true;
            active.page.BringToFront();
            if(previous!=null) previous.page.Visible=false;
            active.page.Focus();
        }
        PublishTabs();
    }
    async Task OpenTab(string url,string title) {
        if(!OwnPage(url)) throw new ArgumentException();
        var tab=new Tab { title=String.IsNullOrWhiteSpace(title)?"新标签页":title };
        tab.page.Visible=false;
        Controls.Add(tab.page);
        try {
            await tab.page.EnsureCoreWebView2Async(environment);
            if(IsDisposed || Disposing) return;
            await Configure(tab.page);
            tab.page.CoreWebView2.Navigate(url);
            tabs.Add(tab);
            Activate(tab);
        } catch {
            tabs.Remove(tab);
            tab.page.Dispose();
            throw;
        }
    }
    async Task CloseTabs(List<Tab> targets) {
        if(targets.Count==0) return;
        foreach(var t in targets) {
            if(!OwnPage(t.page.CoreWebView2.Source)) continue;
            var safe=await t.page.CoreWebView2.ExecuteScriptAsync("window.dispatchEvent(new Event('beforeunload',{cancelable:true}))");
            if(safe!="true") {
                Activate(t);
                MessageBox.Show("此标签页有未保存的内容，请保存后再关闭。","映语");
                return;
            }
        }
        if(targets.Count==tabs.Count) await OpenTab(new Uri(origin,"/library").AbsoluteUri,"资料库");
        if(targets.Contains(active)) {
            int i=tabs.IndexOf(active);
            Activate(tabs.Skip(i+1).Concat(tabs.Take(i).Reverse()).First(t=>!targets.Contains(t)));
        }
        foreach(var t in targets) {
            tabs.Remove(t);
            t.page.Dispose();
        }
        PublishTabs();
    }
    async Task TabCommand(WebView2 view,Request r) {
        var owner=tabs.Find(t=>t.page==view);
        if(owner==null) return;
        if(r.action=="tabTitle") {
            if(!String.IsNullOrWhiteSpace(r.filename) && r.filename.Length<=160) owner.title=r.filename;
            PublishTabs();
            return;
        }
        if(owner!=active || tabBusy) return;
        tabBusy=true;
        try {
            if(r.action=="tabOpen") {
                await OpenTab(r.url,r.filename);
                return;
            }
            var target=tabs.Find(t=>t.id==r.key);
            if(target==null) return;
            switch(r.action) {
                case "tabSelect": Activate(target); break;
                case "tabReload": target.page.Reload(); break;
                case "tabDuplicate": await OpenTab(target.page.CoreWebView2.Source,target.title); break;
                case "tabClose": await CloseTabs(new List<Tab>{target}); break;
                case "tabOthers": await CloseTabs(tabs.Where(t=>t!=target).ToList()); break;
                case "tabRight": await CloseTabs(tabs.Skip(tabs.IndexOf(target)+1).ToList()); break;
            }
        } finally { tabBusy=false; }
    }

    static readonly Uri deployed = String.IsNullOrEmpty(Release.Origin) ? null : new Uri(Release.Origin);
    readonly string service = Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"Service");
    readonly string home = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                                        Release.Lite ? "Lingua Lite" : "Lingua Desktop");
    Uri origin;
    Process child;
    DateTime lastRecovery = DateTime.MinValue;
    async Task Boot() {
        Directory.CreateDirectory(home);
        var start = new ProcessStartInfo {
            FileName=Path.Combine(service,"windows-x64","jre","bin","java.exe"),
            Arguments="-Xmx640m -Djava.awt.headless=true -jar \""+Path.Combine(service,"service.jar")+"\" \""+service+"\" windows-x64 .exe",
            WorkingDirectory=home, UseShellExecute=false, CreateNoWindow=true,
            RedirectStandardInput=true, RedirectStandardOutput=true, RedirectStandardError=true
        };
        foreach (var key in new[]{"JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS","SPRING_APPLICATION_JSON","SPRING_CONFIG_LOCATION"})
            start.EnvironmentVariables.Remove(key);
        media=new LocalMedia(home,Path.Combine(service,"windows-x64"));
        start.EnvironmentVariables["LINGUA_MEDIA_GRANTS"]=media.Grants;
        child=Process.Start(start);
        child.BeginErrorReadLine();
        var ready=child.StandardOutput.ReadLineAsync();
        if (await Task.WhenAny(ready,Task.Delay(60000))!=ready) throw new TimeoutException("打开资料库超时");
        var parts=(await ready ?? "").Split(' ');
        ushort port;
        if(parts.Length!=2 || !ushort.TryParse(parts[0],out port) || parts[1].Length!=44)
            throw new IOException("无法打开资料库，请确认没有重复启动映语且磁盘有可用空间。");
        origin=new Uri("http://127.0.0.1:"+port);
        var view=active.page;
        environment=await CoreWebView2Environment.CreateAsync(null,Path.Combine(home,"WebView2"));
        await view.EnsureCoreWebView2Async(environment);
        var cookies=view.CoreWebView2.CookieManager;
        var cookie=cookies.CreateCookie("LINGUA_APP",parts[1],"127.0.0.1","/");
        cookie.IsHttpOnly=true;
        cookie.IsSecure=false;
        cookie.SameSite=CoreWebView2CookieSameSiteKind.Lax;
        cookies.AddOrUpdateCookie(cookie);
        Text=Release.Lite ? "映语 · 精简版" : "映语";
        child.SynchronizingObject=this;
        child.Exited += delegate {
            if(!IsDisposed && !Disposing) { view.Dispose(); MessageBox.Show("资料库服务已停止，请重新打开映语。"); Close(); }
        };
        child.EnableRaisingEvents=true;
    }

    protected override void OnFormClosed(FormClosedEventArgs e) {
        if(child!=null && !child.HasExited) {
            child.EnableRaisingEvents=false;
            child.StandardInput.Close();
        }
        if(media!=null) media.Dispose();
        base.OnFormClosed(e);
    }

    LocalMedia media;
    bool checking, picking;
    sealed class Request {
        public LocalMedia.LinkItem[] files {get;set;}
        public string directory {get;set;}
        public string id {get;set;}
        public string action {get;set;}
        public string account {get;set;}
        public string key {get;set;}
        public string filename {get;set;}
        public long sizeBytes {get;set;}
        public long startMs {get;set;}
        public long endMs {get;set;}
        public string url {get;set;}
    }
    bool OwnPage(string source) {
        Uri url;
        return Uri.TryCreate(source,UriKind.Absolute,out url) &&
            url.GetLeftPart(UriPartial.Authority)==origin.GetLeftPart(UriPartial.Authority);
    }
    async Task<object> Pick(Request request) {
        if (picking) return null;
        bool relink=request.action=="relink";
        string[] paths;
        picking=true;
        try {
            using(var dialog=new OpenFileDialog {
                Title=relink ? "重新定位原文件" : "添加本地链接", Multiselect=!relink,
                Filter=LocalMedia.Filter, CheckFileExists=true, RestoreDirectory=true
            }) {
                if (dialog.ShowDialog(this)!=DialogResult.OK) return null;
                paths=dialog.FileNames;
            }
        } finally { picking=false; }
        return await Task.Run<object>(() => {
            if (relink) {
                if(String.IsNullOrEmpty(request.filename)) throw new IOException();
                media.Save(request.account,request.key,paths[0],request.sizeBytes,request.filename);
                return media.Playback(request.account,request.key,request.sizeBytes);
            }
            var results=new System.Collections.Generic.List<object>();
            foreach(var path in paths) {
                var file=new FileInfo(path);
                if(!file.Exists || file.Length==0) continue;
                var key=Guid.NewGuid().ToString();
                media.Save(request.account,key,path,file.Length);
                results.Add(new {key,filename=file.Name,sizeBytes=file.Length,
                    durationMs=paths.Length<=6 ? media.Duration(path) : null});
            }
            if(results.Count==0) throw new IOException();
            return results;
        });
    }
    async void HandleMessage(WebView2 view,string source,string message) {
        if (IsDisposed || Disposing || view.IsDisposed || !OwnPage(source) || !OwnPage(view.CoreWebView2.Source)) return;
        var json=new System.Web.Script.Serialization.JavaScriptSerializer();
        Request r;
        try { r=json.Deserialize<Request>(message); } catch { return; }
        Guid id;
        if(r==null || !Guid.TryParseExact(r.id,"D",out id)) return;
        object result=null;
        string error=null;
        try {
            if(r.action!=null && r.action.StartsWith("tab",StringComparison.Ordinal))
                await TabCommand(view,r);
            else switch(r.action) {
                case "relinkFolder":
                    if(picking || !view.Visible || active==null || active.page!=view || r.files==null || r.files.Length==0)
                        throw new IOException();
                    picking=true;
                    try {
                        string folder;
                        if(String.IsNullOrEmpty(r.directory)) {
                            using(var picker=new FolderBrowserDialog { Description="选择原视频所在目录，按文件名和大小重新链接",ShowNewFolderButton=false }) {
                                if(picker.ShowDialog(this)!=DialogResult.OK) break;
                                folder=picker.SelectedPath;
                            }
                        } else {
                            folder=LocalMedia.FolderPath(r.directory);
                            if(MessageBox.Show(this,"在以下目录中按原文件名和大小匹配 "+r.files.Length+" 个视频，更新匹配成功的本地链接？\n\n"+folder+
                                "\n\n仅匹配本层文件，不上传视频。","确认重新链接",MessageBoxButtons.YesNo,
                                MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes) break;
                        }
                        result=await Task.Run<object>(()=>media.RelinkConfirmed(r.account,folder,r.files));
                    } finally { picking=false; }
                    break;
                case "linkPath":
                    if (picking || !view.Visible || active==null || active.page!=view) throw new IOException();
                    var path=LocalMedia.LocalPath(r.filename);
                    picking=true;
                    try {
                        var subtitle=System.Text.RegularExpressions.Regex.IsMatch(path,@"\.(srt|vtt)$",System.Text.RegularExpressions.RegexOptions.IgnoreCase);
                        var note=subtitle ? "将这份字幕作为附件交给智能体？字幕内容可能发送给所选模型。" :
                            "允许映语读取并在资料库链接这个文件？仅保存本地链接。";
                        if (MessageBox.Show(this,note+"\n\n"+path,"授权访问文件",MessageBoxButtons.YesNo,
                                MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes) break;
                        result=await Task.Run<object>(()=>media.ImportConfirmed(r.account,path));
                    } finally { picking=false; }
                    break;
                case "firstFrame":
                    result=await media.FirstFrame(r.account,r.key,r.sizeBytes);
                    break;
                case "pick": case "relink": result=await Pick(r); break;
                case "version": result=deployed!=null; break;
                case "update": await CheckVersion(true); break;
                default:
                    result=await Task.Run<object>(() => {
                        switch(r.action) {
                            case "playback": case "find": return media.Playback(r.account,r.key,r.sizeBytes);
                            case "recognitionDuration": return media.Duration(media.Resolve(r.account,r.key,r.sizeBytes));
                            case "authorizeRecognition": media.Authorize(r.account,r.key,r.sizeBytes); return true;
                            case "extractAudio": return media.Excerpt(r.account,r.key,r.sizeBytes,r.startMs,r.endMs);
                            case "releaseAudio": media.Release(r.account,r.url); return null;
                            default: throw new ArgumentException();
                        }
                    });
                    break;
            }
        } catch {
            error=r.action!=null && r.action.StartsWith("tab",StringComparison.Ordinal) ? "无法操作标签页，请重试。" :
                r.action=="linkPath" ? "本地路径不可读。请检查文件和读取权限。仅支持本机媒体及 4 MiB 以内的 UTF-8 SRT、VTT 字幕，不支持网络路径或重定向目录。" :
                r.action=="relinkFolder" ? "无法匹配目录，请确认本机路径和读取权限，或重新选择目录。" :
                r.action=="relink" ? "名称或大小不一致，请选择原文件。" :
                r.action=="extractAudio" ? "无法提取音轨，请确认原文件可读且含有音频。" :
                "无法读取本地文件，请检查文件位置和权限，或手动重新定位。";
        }
        if (!IsDisposed && !Disposing && !view.IsDisposed && OwnPage(view.CoreWebView2.Source))
            view.CoreWebView2.PostWebMessageAsJson(json.Serialize(new {id=r.id,result,error}));
    }

    async Task Configure(WebView2 view) {
        using(var stream=typeof(Workspace).Assembly.GetManifestResourceStream("StudyPlayer.js")) {
            if(stream!=null) using(var reader=new StreamReader(stream)) {
                var script=reader.ReadToEnd().Replace("__WORKSPACE_ORIGIN__",origin.GetLeftPart(UriPartial.Authority));
                await view.CoreWebView2.AddScriptToExecuteOnDocumentCreatedAsync(script);
            }
        }
        view.CoreWebView2.NavigationStarting += (sender,e)=>{
            Uri url;
            e.Cancel=!Uri.TryCreate(e.Uri,UriKind.Absolute,out url) || url.GetLeftPart(UriPartial.Authority)!=origin.GetLeftPart(UriPartial.Authority);
        };
        view.CoreWebView2.NewWindowRequested += (sender,e)=>{
            e.Handled=true;
            Uri url;
            if(e.IsUserInitiated && OwnPage(e.Uri)) {
                var urlToOpen=e.Uri;
                BeginInvoke(new Action(async ()=>{
                    try { await TabCommand(view,new Request {action="tabOpen",url=urlToOpen}); }
                    catch { MessageBox.Show("无法打开标签页。","映语"); }
                }));
                return;
            }
            if(e.IsUserInitiated && Uri.TryCreate(e.Uri,UriKind.Absolute,out url) && (url.Scheme=="https" || url.Scheme=="http"))
                Process.Start(new ProcessStartInfo(url.AbsoluteUri){UseShellExecute=true});
        };
        view.CoreWebView2.ProcessFailed += (sender,e)=>{
            if (e.ProcessFailedKind==CoreWebView2ProcessFailedKind.RenderProcessExited && (DateTime.UtcNow-lastRecovery).TotalSeconds>30) {
                lastRecovery=DateTime.UtcNow;
                view.Reload();
            } else if (e.ProcessFailedKind==CoreWebView2ProcessFailedKind.BrowserProcessExited ||
                       e.ProcessFailedKind==CoreWebView2ProcessFailedKind.RenderProcessExited) {
                MessageBox.Show("网页进程已退出，请重新打开映语。","映语");
            }
        };
        view.CoreWebView2.NavigationCompleted += (sender,e)=>{
            if (!e.IsSuccess && e.WebErrorStatus!=CoreWebView2WebErrorStatus.OperationCanceled && e.HttpStatusCode==0) {
                MessageBox.Show("加载失败，请刷新或重新打开映语。","映语");
            }
        };
        view.CoreWebView2.WebMessageReceived += (sender,e)=>{
            var source=e.Source;
            if(!OwnPage(source)) return;
            var message=e.WebMessageAsJson;
            // Open native dialogs after the WebView2 callback has returned.
            if(message.Length<=4096) BeginInvoke(new Action(()=>HandleMessage(view,source,message)));
        };
    }

    Workspace() {
        Text="映语"; Width=1250; Height=840;
        active=new Tab();
        tabs.Add(active);
        Controls.Add(active.page);
        Shown += async delegate {
            try {
                Text="映语 · 正在打开资料库…";
                await Boot();
                await Configure(active.page);
                active.page.CoreWebView2.Navigate(new Uri(origin,"/library").AbsoluteUri);
                if(deployed!=null) await CheckVersion(false);
            } catch(Exception ex) {
                MessageBox.Show("映语启动失败，请确认已完整解压安装包并安装 Edge WebView2。\\n"+ex.Message,"映语");
                Close();
            }
        };
    }
    async Task CheckVersion(bool manual) {
        var server=deployed;
        if(checking || server==null) return;
        checking=true;
        try {
            using(var client=new HttpClient(new HttpClientHandler{AllowAutoRedirect=false})) {
                client.Timeout=TimeSpan.FromSeconds(10);
                var version=Version.Parse((await client.GetStringAsync(new Uri(server,"/downloads/version.txt"))).Trim());
                if(version>Version.Parse(Release.Version)) {
                    if(MessageBox.Show("发现映语 "+version+"，当前版本 "+Release.Version+"。前往下载？","映语",MessageBoxButtons.YesNo)==DialogResult.Yes)
                        Process.Start(new ProcessStartInfo(new Uri(server,"/downloads/").AbsoluteUri){UseShellExecute=true});
                } else if(manual) MessageBox.Show("映语 "+Release.Version+" 已是最新桌面版。","映语");
            }
        } catch { if(manual) MessageBox.Show("无法检查更新，请确认映语服务可用后重试。","映语"); }
        finally {checking=false;}
    }
    [STAThread] static void Main() { Application.EnableVisualStyles(); Application.Run(new Workspace()); }
}
