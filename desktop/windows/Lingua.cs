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
    readonly Uri origin = new Uri(Release.Origin);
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
                view.Source=new Uri(origin,"/library");
                await CheckVersion(false);
            } catch(Exception ex) {
                MessageBox.Show("请安装 Microsoft Edge WebView2 Runtime 后重试。\n"+ex.Message,"映语");
            }
        };
    }
    async Task CheckVersion(bool manual) {
        check.Enabled=false;
        try {
            using(var client=new HttpClient(new HttpClientHandler{AllowAutoRedirect=false})) {
                client.Timeout=TimeSpan.FromSeconds(10);
                var version=Version.Parse((await client.GetStringAsync(new Uri(origin,"/downloads/version.txt"))).Trim());
                if(version>Version.Parse(Release.Version)) {
                    if(MessageBox.Show("发现映语 "+version+"，当前版本 "+Release.Version+"。前往下载？","映语",MessageBoxButtons.YesNo)==DialogResult.Yes)
                        Process.Start(new ProcessStartInfo(new Uri(origin,"/downloads/").AbsoluteUri){UseShellExecute=true});
                } else if(manual) MessageBox.Show("映语 "+Release.Version+" 已是最新桌面版。","映语");
            }
        } catch { if(manual) MessageBox.Show("无法检查更新，请确认映语服务可用后重试。","映语"); }
        finally {check.Enabled=true;}
    }
    [STAThread] static void Main() { Application.EnableVisualStyles(); Application.Run(new Workspace()); }
}
