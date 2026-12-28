// Compile alongside LocalMedia.cs. Arguments are a temporary data root, the runtime directory and a test video.
using System;
using System.IO;
class LinkTest {
    static void Check(bool ok) { if (!ok) throw new Exception("Unexpected local media result"); }
    static void Denied(Action action) {
        try { action(); }
        catch(IOException) { return; }
        catch(ArgumentException) { return; }
        throw new Exception("Unexpected access");
    }
    static void Main(string[] args) {
        var source=new FileInfo(args[2]);
        var key=Guid.NewGuid().ToString();
        var length=source.Length;
        string grants;
        using(var media=new LocalMedia(args[0],args[1])) {
            grants=media.Grants;
            media.Save("1",key,source.FullName,length);
            Check(media.Duration(source.FullName)>1000);
            Denied(()=>LocalMedia.LocalPath(@"\\host\share\video.mp4"));
            Denied(()=>LocalMedia.LocalPath(@"C:\notes.txt"));
            Denied(()=>LocalMedia.LocalPath(@"C:\test.mp4:extra.mp4"));
            var linked=media.ImportConfirmed("1",source.FullName);
            Check((string)linked.GetType().GetProperty("key").GetValue(linked,null)==key);
            var captions=Path.Combine(args[0],"test.srt");
            File.WriteAllText(captions,"test");
            var imported=media.ImportConfirmed("1",captions);
            Check((string)imported.GetType().GetProperty("subtitle").GetValue(imported,null)=="test");
            Denied(()=>media.Resolve("2",key,length));
            Denied(()=>media.Resolve("1","../"+key,length));
            Denied(()=>media.Playback("1",key,length+1));
            Denied(()=>media.Save("1",key,source.FullName,length,"wrong.mp4"));
            var first=media.FirstFrame("1",key,length).GetAwaiter().GetResult();
            var jpeg=Convert.FromBase64String(first);
            Check(jpeg.Length>2 && jpeg[0]==0xff && jpeg[1]==0xd8);
            var poster=Path.Combine(args[0],"MediaLinks","Posters","1-"+key+".jpg");
            var saved=File.GetLastWriteTimeUtc(poster);
            Check(media.FirstFrame("1",key,length).GetAwaiter().GetResult()==first);
            Check(File.GetLastWriteTimeUtc(poster)==saved);
            Denied(()=>media.FirstFrame("1",key,length+1).GetAwaiter().GetResult());
            media.Authorize("1",key,length);
            Check(File.ReadAllText(Path.Combine(grants,"1-"+key))==source.FullName);
            var url=media.Playback("1",key,length);
            Check(!url.Contains(source.Name) && url.StartsWith("/api/v1/desktop-media/"));
            var audio=media.Excerpt("1",key,length,0,1000);
            string clip=Path.Combine(grants,Path.GetFileName(audio)+".m4a");
            Check(new FileInfo(clip).Length>0);
            media.Release("1",audio);
            Check(!File.Exists(clip));
        }
        Check(!Directory.Exists(grants));
        using(var next=new LocalMedia(args[0],args[1])) {
            Check(next.Resolve("1",key,length)==source.FullName);
            var dest=Directory.CreateDirectory(Path.Combine(args[0],"moved")).FullName;
            var relocated=Path.Combine(dest,source.Name);
            File.Copy(source.FullName,relocated);
            Denied(()=>LocalMedia.FolderPath(@"\\server\share"));
            var other=Guid.NewGuid().ToString();
            var report=next.RelinkConfirmed("1",dest,new []{
                new LocalMedia.LinkItem {key=key,filename=source.Name,sizeBytes=length},
                new LocalMedia.LinkItem {key=other,filename=source.Name,sizeBytes=length+1},
                new LocalMedia.LinkItem {key=other,filename=source.FullName,sizeBytes=length},
                new LocalMedia.LinkItem {key=other,filename=@"..\"+source.Name,sizeBytes=length}
            });
            Check((int)report.GetType().GetProperty("linked").GetValue(report,null)==1);
            Check(String.Join(",",(int[])report.GetType().GetProperty("skipped").GetValue(report,null))=="1,2,3");
            Denied(()=>next.Resolve("1",other,length));
            Check(next.Resolve("1",key,length)==relocated);
        }
        Console.WriteLine("Link, playback grant, isolation, excerpt, restart and relink OK");
    }
}
