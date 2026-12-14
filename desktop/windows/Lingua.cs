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
    static readonly Uri local = new Uri("http://127.0.0.1:8088");
    static readonly Uri deployed = new Uri(Release.Origin);
    readonly string preference = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Lingua","workspace.txt");
    Uri origin = local;
    readonly Button change = new Button { AutoSize=true };
    DateTime lastRecovery = DateTime.MinValue;

    void SelectWorkspace(Uri service) {
        origin = service;
        Text = origin == local ? "映语 · 本机工作区" : "映语 · 云端工作区";
        change.Text = origin == local ? "切换到云端…" : "切换到本机…";
        view.CoreWebView2.Navigate(new Uri(origin,"/library").AbsoluteUri);
    }

    void SwitchWorkspace(object sender, EventArgs e) {
        Uri next = origin == local ? deployed : local;
        if (MessageBox.Show((sender==change ? "" : "本机映语服务未连接。")+"将连接 "+next+"。登录、学习记录和模型配置由所选服务处理。工作区之间不会自动迁移数据。请先保存正在编辑的内容。","切换工作区",MessageBoxButtons.OKCancel)!=DialogResult.OK) return;
        try {
            Directory.CreateDirectory(Path.GetDirectoryName(preference));
            File.WriteAllText(preference,next.AbsoluteUri);
            SelectWorkspace(next);
        } catch(Exception ex) { MessageBox.Show("无法切换工作区。"+ex.Message,"映语"); }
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
        change.Enabled = check.Enabled = false;
        change.Click += SwitchWorkspace;
        if (deployed!=local) bar.Controls.Add(change);
        bar.Controls.Add(check);
        Controls.Add(view); Controls.Add(bar);
        Shown += async delegate {
            try {
                string profile=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Lingua","WebView2");
                var env=await CoreWebView2Environment.CreateAsync(null,profile);
                await view.EnsureCoreWebView2Async(env);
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
                        if (origin==local && deployed!=local) SwitchWorkspace(sender,e);
                        else MessageBox.Show("无法连接 "+origin+"，请检查服务后刷新。","映语");
                    }
                };
                change.Enabled = true;
                try { if(File.Exists(preference) && File.ReadAllText(preference)==deployed.AbsoluteUri) origin=deployed; }
                catch(IOException) {} catch(UnauthorizedAccessException) {}
                SelectWorkspace(origin);
                await CheckVersion(false);
            } catch(Exception ex) {
                MessageBox.Show("请安装 Microsoft Edge WebView2 Runtime 后重试。\n"+ex.Message,"映语");
            }
        };
    }
    async Task CheckVersion(bool manual) {
        var server=origin;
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
