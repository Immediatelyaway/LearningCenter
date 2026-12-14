using System;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Diagnostics;
using System.Windows.Forms;
using System.Threading.Tasks;
using Microsoft.Web.WebView2.WinForms;
using Microsoft.Web.WebView2.Core;
[assembly:System.Reflection.AssemblyVersion(Release.Version)]

class Workspace : Form {
    readonly WebView2 view = new WebView2 { Dock=DockStyle.Fill };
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
        child=Process.Start(start);
        child.BeginErrorReadLine();
        var ready=child.StandardOutput.ReadLineAsync();
        if (await Task.WhenAny(ready,Task.Delay(60000))!=ready) throw new TimeoutException("打开资料库超时");
        var parts=(await ready ?? "").Split(' ');
        ushort port;
        if(parts.Length!=2 || !ushort.TryParse(parts[0],out port) || parts[1].Length!=44)
            throw new IOException("无法打开资料库，请确认没有重复启动映语且磁盘有可用空间。");
        origin=new Uri("http://127.0.0.1:"+port);
        var env=await CoreWebView2Environment.CreateAsync(null,Path.Combine(home,"WebView2"));
        await view.EnsureCoreWebView2Async(env);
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
        base.OnFormClosed(e);
    }

    readonly Button check = new Button { Text="检查更新", AutoSize=true };
    static Button ActionButton(string title, EventHandler action) {
        var b = new Button {Text=title,AutoSize=true};
        b.Click += action;
        return b;
    }
    Workspace() {
        Text="映语"; Width=1250; Height=840;
        var bar=new FlowLayoutPanel {Dock=DockStyle.Top, AutoSize=true};
        bar.Controls.Add(ActionButton("后退",delegate { if(view.CanGoBack) view.GoBack(); }));
        bar.Controls.Add(ActionButton("前进",delegate { if(view.CanGoForward) view.GoForward(); }));
        bar.Controls.Add(ActionButton("刷新",delegate { if(view.CoreWebView2!=null) view.Reload(); }));
        check.Click += async delegate { await CheckVersion(true); };
        bar.Controls.Add(ActionButton("模型设置",delegate {
            if(view.CoreWebView2!=null) view.CoreWebView2.ExecuteScriptAsync(
                "if (window.dispatchEvent(new CustomEvent('lingua-desktop-command',{detail:'model-settings',cancelable:true}))) location.href='/settings/ai';");
        }));
        check.Enabled=false;
        if(deployed!=null) bar.Controls.Add(check);
        Controls.Add(view); Controls.Add(bar);
        Shown += async delegate {
            try {
                Text="映语 · 正在打开资料库…";
                await Boot();
                view.CoreWebView2.NavigationStarting += (sender,e)=>{
                    Uri url;
                    e.Cancel=!Uri.TryCreate(e.Uri,UriKind.Absolute,out url) || url.GetLeftPart(UriPartial.Authority)!=origin.GetLeftPart(UriPartial.Authority);
                };
                view.CoreWebView2.NewWindowRequested += (sender,e)=>{
                    e.Handled=true;
                    Uri url;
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
                view.CoreWebView2.Navigate(new Uri(origin,"/library").AbsoluteUri);
                if(deployed!=null) await CheckVersion(false);
            } catch(Exception ex) {
                MessageBox.Show("映语启动失败，请确认已完整解压安装包并安装 Edge WebView2。\\n"+ex.Message,"映语");
                Close();
            }
        };
    }
    async Task CheckVersion(bool manual) {
        var server=deployed;
        check.Enabled=false;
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
        finally {check.Enabled=true;}
    }
    [STAThread] static void Main() { Application.EnableVisualStyles(); Application.Run(new Workspace()); }
}
