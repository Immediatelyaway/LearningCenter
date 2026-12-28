using System;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

// Paths enter via the picker or native file or folder confirmation. Subsequent calls use UUIDs.
sealed class LocalMedia : IDisposable {
    public const string Filter = "视频和音频|*.mp4;*.mov;*.mkv;*.webm;*.m4v;*.mp3;*.m4a;*.wav;*.ogg;*.flac;*.aac;*.opus";
    readonly string links, runtime;
    public readonly string Grants;
    const string Endpoint="/api/v1/desktop-media/";
    public LocalMedia(string home, string runtime) {
        this.runtime=runtime;
        links=Directory.CreateDirectory(Path.Combine(home,"MediaLinks")).FullName;
        Grants=Directory.CreateDirectory(Path.Combine(home,"Sessions",Guid.NewGuid().ToString())).FullName;
    }
    static string Id(string account, string key) {
        Guid uuid;
        if (!Regex.IsMatch(account??"", @"\A[1-9][0-9]{0,18}\z") || !Guid.TryParseExact(key,"D",out uuid))
            throw new ArgumentException();
        return account+"-"+uuid;
    }
    static void Validate(string path, long size) {
        var file=new FileInfo(path);
        if (!Path.IsPathRooted(path) || !file.Exists || size<=0 || file.Length!=size ||
            (file.Attributes & FileAttributes.ReparsePoint)!=0 ||
            !Regex.IsMatch(file.Extension,@"^\.(mp4|mov|mkv|webm|m4v|mp3|m4a|wav|ogg|flac|aac|opus)$",RegexOptions.IgnoreCase))
            throw new IOException();
    }
    public static string LocalPath(string value) {
        if (String.IsNullOrWhiteSpace(value) || !Regex.IsMatch(value,@"\A[A-Za-z]:\\[^:\x00-\x1f""<>|?*]+\z")
                || !Regex.IsMatch(Path.GetExtension(value),@"^\.(mp4|mov|mkv|webm|m4v|mp3|m4a|wav|ogg|flac|aac|opus|srt|vtt)$",RegexOptions.IgnoreCase))
            throw new IOException();
        return Path.GetFullPath(value);
    }
    public object ImportConfirmed(string account,string path) {
        path=LocalPath(path);
        Id(account,Guid.NewGuid().ToString());
        var file=new FileInfo(path);
        var drive=new DriveInfo(Path.GetPathRoot(path));
        if(drive.DriveType!=DriveType.Fixed && drive.DriveType!=DriveType.Removable) throw new IOException();
        for (var directory=file.Directory;directory!=null;directory=directory.Parent)
            if ((directory.Attributes & FileAttributes.ReparsePoint)!=0) throw new IOException();
        if (!file.Exists || file.Length==0 || (file.Attributes & FileAttributes.ReparsePoint)!=0) throw new IOException();
        if(Regex.IsMatch(file.Extension,@"^\.(srt|vtt)$",RegexOptions.IgnoreCase)) {
            if(file.Length>4*1024*1024) throw new IOException();
            return new {filename=file.Name, subtitle=File.ReadAllText(path,new System.Text.UTF8Encoding(false,true))};
        }
        Validate(path,file.Length);
        using (File.Open(path,FileMode.Open,FileAccess.Read,FileShare.ReadWrite)) {}
        var key=Guid.NewGuid().ToString();
        foreach(var entry in Directory.EnumerateFiles(links,account+"-*")) {
            Guid previous;
            if(!Guid.TryParseExact(Path.GetFileName(entry).Substring(account.Length+1),"D",out previous)) continue;
            if(!String.Equals(File.ReadAllText(entry),path,StringComparison.OrdinalIgnoreCase)) continue;
            key=previous.ToString();
            break;
        }
        Save(account,key,path,file.Length);
        return new {key,filename=file.Name,sizeBytes=file.Length,durationMs=Duration(path)};
    }
    public sealed class LinkItem {
        public string key {get;set;}
        public string filename {get;set;}
        public long sizeBytes {get;set;}
    }
    public static string FolderPath(string value) {
        if (!Regex.IsMatch(value??"", @"\A[A-Za-z]:\\[^:\x00-\x1f""<>|?*]*\z")) throw new IOException();
        return Path.GetFullPath(value);
    }
    public object RelinkConfirmed(string account,string folder,LinkItem[] files) {
        var root=new DirectoryInfo(FolderPath(folder));
        var drive=new DriveInfo(root.Root.FullName);
        if (drive.DriveType!=DriveType.Fixed && drive.DriveType!=DriveType.Removable) throw new IOException();
        for(var dir=root;dir!=null;dir=dir.Parent)
            if(!dir.Exists || (dir.Attributes & FileAttributes.ReparsePoint)!=0) throw new IOException();
        var skipped=new System.Collections.Generic.List<int>();
        int linked=0;
        for(int i=0;i<files.Length;i++) {
            var item=files[i];
            try {
                if(item==null || String.IsNullOrEmpty(item.filename) || item.filename.IndexOfAny(Path.GetInvalidFileNameChars())>=0 ||
                    Path.GetFileName(item.filename)!=item.filename) throw new IOException();
                var path=Path.Combine(root.FullName,item.filename);
                Validate(path,item.sizeBytes);
                using(File.Open(path,FileMode.Open,FileAccess.Read,FileShare.ReadWrite)) {}
                Save(account,item.key,path,item.sizeBytes,item.filename);
                linked++;
                continue;
            } catch(IOException) {} catch(UnauthorizedAccessException) {} catch(ArgumentException) {}
            if(skipped.Count<10) skipped.Add(i);
        }
        return new {linked,skipped=skipped.ToArray()};
    }
    public void Save(string account,string key,string path,long size,string original=null) {
        Validate(path,size);
        if (original!=null && !String.Equals(Path.GetFileName(path),original,StringComparison.OrdinalIgnoreCase))
            throw new IOException();
        var target=Path.Combine(links,Id(account,key));
        string temp=target+"."+Guid.NewGuid();
        File.WriteAllText(temp,path);
        if(File.Exists(target)) File.Replace(temp,target,null);
        else File.Move(temp,target);
    }
    public string Resolve(string account,string key,long size) {
        var path=File.ReadAllText(Path.Combine(links,Id(account,key)));
        Validate(path,size);
        return path;
    }
    public void Authorize(string account,string key,long size) {
        File.WriteAllText(Path.Combine(Grants,Id(account,key)),Resolve(account,key,size));
    }
    public string Playback(string account,string key,long size) {
        return Grant(account,Resolve(account,key,size),Guid.NewGuid().ToString());
    }
    string Grant(string account,string path,string token) {
        File.WriteAllLines(Path.Combine(Grants,"play-"+Id(account,token)),new[]{
            new FileInfo(path).Length.ToString(CultureInfo.InvariantCulture),path});
        return Endpoint+token;
    }
    string Tool(string name,string args,int timeout) {
        var options=new ProcessStartInfo(Path.Combine(runtime,name+".exe"),args) {
            UseShellExecute=false, CreateNoWindow=true, RedirectStandardOutput=true, RedirectStandardError=true
        };
        using(var proc=Process.Start(options)) {
            var stdout=proc.StandardOutput.ReadToEndAsync();
            proc.BeginErrorReadLine();
            if(!proc.WaitForExit(timeout)) { proc.Kill(); throw new TimeoutException(); }
            if(proc.ExitCode!=0) throw new IOException();
            return stdout.Result.Trim();
        }
    }
    public long? Duration(string path) {
        try {
            var seconds=Tool("ffprobe","-v error -protocol_whitelist file -show_entries format=duration -of default=nw=1:nk=1 \""+path+"\"",12000);
            double value;
            if(Double.TryParse(seconds,NumberStyles.Float,CultureInfo.InvariantCulture,out value) && value>0 && value<1e8)
                return Math.Max(1L,(long)Math.Round(value*1000));
        } catch (Exception) { /* The player can still discover duration on first use. */ }
        return null;
    }
    // Share thumbnails across tabs. Decode only visible, already linked videos.
    readonly SemaphoreSlim decoders = new SemaphoreSlim(2);
    public async Task<string> FirstFrame(string account,string key,long size) {
        await decoders.WaitAsync();
        try {
            return await Task.Run(() => {
                var id=Id(account,key);
                var path=Resolve(account,key,size);
                var cache=Directory.CreateDirectory(Path.Combine(links,"Posters")).FullName;
                var cover=Path.Combine(cache,id+".jpg");
                var linkTime=File.GetLastWriteTimeUtc(Path.Combine(links,id));
                var sourceTime=File.GetLastWriteTimeUtc(path);
                var modified=File.GetLastWriteTimeUtc(cover);
                if(modified<linkTime || modified<sourceTime || !File.Exists(cover)) {
                    var temp=Path.Combine(Grants,Guid.NewGuid()+".jpg");
                    try {
                        Tool("ffmpeg","-nostdin -v error -protocol_whitelist file -threads 2 -i \""+path+
                            "\" -map 0:V:0 -frames:v 1 -vf scale=640:480:force_original_aspect_ratio=decrease -q:v 5 \""+temp+"\"",20000);
                        if(!File.Exists(temp) || new FileInfo(temp).Length==0) throw new IOException();
                        lock(decoders) {
                            if(File.Exists(cover)) File.Replace(temp,cover,null);
                            else File.Move(temp,cover);
                        }
                    } finally { if(File.Exists(temp)) File.Delete(temp); }
                }
                return Convert.ToBase64String(File.ReadAllBytes(cover));
            });
        } finally { decoders.Release(); }
    }
    public string Excerpt(string account,string key,long size,long start,long end) {
        if(start<0 || end<=start || end-start>3600000) throw new ArgumentException();
        string source=Resolve(account,key,size), token=Guid.NewGuid().ToString();
        var path=Path.Combine(Grants,token+".m4a");
        Tool("ffmpeg",String.Format(CultureInfo.InvariantCulture,
            "-nostdin -v error -protocol_whitelist file -ss {0:F3} -i \"{1}\" -t {2:F3} -vn -ac 1 -ar 16000 -c:a aac -b:a 64k \"{3}\"",
            start/1000.0,source,(end-start)/1000.0,path),180000);
        return Grant(account,path,token);
    }
    public void Release(string account,string url) {
        if(!url.StartsWith(Endpoint,StringComparison.Ordinal)) return;
        string token=Guid.ParseExact(url.Substring(Endpoint.Length),"D").ToString();
        var path=Path.Combine(Grants,token+".m4a");
        if(!File.Exists(path)) return;
        File.Delete(Path.Combine(Grants,"play-"+Id(account,token)));
        File.Delete(path);
    }
    public void Dispose() {
        try { Directory.Delete(Grants,true); } catch (IOException) {} catch (UnauthorizedAccessException) {}
    }
}
