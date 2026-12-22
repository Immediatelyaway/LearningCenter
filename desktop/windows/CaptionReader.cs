using System;
using System.IO;
using System.Text;
using System.Linq;
using System.Threading;
using System.Collections;
using System.Text.RegularExpressions;

// Optional, offline Windows OCR for bilingual dialogue with cyan captions and a red speaker.
// Raw RGB frames arrive over stdin. This process never receives a path or a network address.
// Resolve WinRT at runtime so the Windows distribution can still be built with Mono.
class CaptionReader {
    static Type Win(string name) {
        return Type.GetType("Windows."+name+", Windows, ContentType=WindowsRuntime",true);
    }
    static readonly Type Engine=Win("Media.Ocr.OcrEngine"), Bitmap=Win("Graphics.Imaging.SoftwareBitmap"),
        Writer=Win("Storage.Streams.DataWriter"), Result=Win("Media.Ocr.OcrResult");
    static object Language(string tag) {
        var language=Activator.CreateInstance(Win("Globalization.Language"),tag);
        return Engine.GetMethod("TryCreateFromLanguage").Invoke(null,new[]{language});
    }
    static object Read(object engine,byte[] pixels) {
        var data=Activator.CreateInstance(Writer);
        var gray=Enum.Parse(Win("Graphics.Imaging.BitmapPixelFormat"),"Gray8");
        var bmp=Activator.CreateInstance(Bitmap,gray,W,H);
        try {
            Writer.GetMethod("WriteBytes").Invoke(data,new object[]{pixels});
            Bitmap.GetMethod("CopyFromBuffer").Invoke(bmp,new[]{Writer.GetMethod("DetachBuffer").Invoke(data,null)});
            var method=Engine.GetMethod("RecognizeAsync");
            var job=method.Invoke(engine,new[]{bmp});
            var status=Win("Foundation.IAsyncInfo").GetProperty("Status");
            while(Convert.ToInt32(status.GetValue(job,null))==0) Thread.Sleep(1);
            return method.ReturnType.GetMethod("GetResults").Invoke(job,null);
        } finally {
            ((IDisposable)bmp).Dispose();
            ((IDisposable)data).Dispose();
        }
    }

    // Chinese occupies a variable number of lines. Never feed the first language or the
    // dialogue-choice menu above the speaker to the English decoder.
    static int ChineseBottom(object value) {
        double edge=0;
        var line=Win("Media.Ocr.OcrLine");
        var bounds=Win("Media.Ocr.OcrWord").GetProperty("BoundingRect");
        foreach(var row in (IEnumerable)Result.GetProperty("Lines").GetValue(value,null)){
            string text=(string)line.GetProperty("Text").GetValue(row,null);
            if(text.Count(ch=>ch>=0x4e00 && ch<=0x9fff)*4<text.Length)continue;
            foreach(var word in (IEnumerable)line.GetProperty("Words").GetValue(row,null)){
                var rect=bounds.GetValue(word,null);
                var t=rect.GetType();
                double y=Convert.ToDouble(t.GetProperty("Y").GetValue(rect,null));
                double h=Convert.ToDouble(t.GetProperty("Height").GetValue(rect,null));
                edge=Math.Max(edge,y+h);
            }
        }
        return (int)Math.Round(edge);
    }
    static object english,chinese;
    static int passes;

    const int W=1248,H=270;
    const int Size=W*H;
    class Frame {
        public int start,end,count,top,bottom;
        public byte[] mask;
        public byte[] alternate;
        public Frame(int index,byte[] rgb) {
            start=end=index;
            mask=new byte[Size];
            int[] rows=new int[H];
            for(int i=0;i<Size;i++){
                int r=rgb[3*i],g=rgb[3*i+1],b=rgb[3*i+2];
                int ink=Math.Min(g-r,b-r);
                if(ink>=30 && g>=95 && b>=110 && b+30>g){
                    mask[i]=(byte)Math.Min(ink,255);
                    if(ink>=55 && g>=130) rows[i/W]++;
                }
            }
            // Locate the first caption line by the contrasting speaker label immediately to its left.
            for(int y=0;y<H-40;y++){
                if(rows[y]<12 || rows[y+2]<12 || (y>1 && rows[y-1]>=12))continue;
                int left=W, red=0, mass=0;
                for(int i=y*W;i<(y+20)*W;i++)if(mask[i]>50){left=Math.Min(left,i%W); mass++;}
                if(left<35 || mass<120)continue;
                for(int k=y;k<y+20;k++)for(int x=Math.Max(0,left-110);x<left;x++){
                    int i=(k*W+x)*3;
                    if(rgb[i]>150 && rgb[i]-Math.Max(rgb[i+1],rgb[i+2])>65)red++;
                }
                if(red<40)continue;
                top=Math.Max(0,y-4);
                bottom=y;
                for(int k=y;k<H && k-bottom<24;k++)if(rows[k]>=6)bottom=k;
                bottom=Math.Min(H-1,bottom+3);
                break;
            }
            if(bottom<H/2 || bottom-top<47 || bottom-top>211)return;
            for(int i=top*W;i<(bottom+1)*W;i++) if(mask[i]>50)count++;
        }
        public bool Same(Frame other){
            if(other==null || Math.Abs(top-other.top)>6 || Math.Abs(bottom-other.bottom)>6)return false;
            int shared=0;
            for(int i=top*W;i<(bottom+1)*W;i++)if(mask[i]>50 && other.mask[i]>50)shared++;
            return 4*shared>=count+other.count;
        }
        public void Emit(){
            if(end==start)return;
            var pixels=new byte[Size];
            for(int i=0;i<Size;i++) pixels[i]=(byte)(i>=top*W && i<(bottom+1)*W && mask[i]>=42?0:255);
            int edge=ChineseBottom(Read(chinese,pixels));
            if(edge<top+10 || edge>bottom-12)return;
            for(int i=0;i<edge*W;i++)pixels[i]=255;
            var readings=new string[passes];
            for(int n=0;n<passes;n++){
                int cutoff=n==0?22:n==1?36:44;
                var ink=n==1 && alternate!=null ? alternate : mask;
                for(int i=edge*W;i<(bottom+1)*W;i++){
                    pixels[i]=(byte)Math.Max(0,Math.Min(255,128+(cutoff-ink[i])*5));
                }
                var value=Read(english,pixels);
                string text=(string)Result.GetProperty("Text").GetValue(value,null);
                text=Regex.Replace(text,@"\s+"," ").Trim();
                text=Regex.Replace(text,@"[•-]{3,}","...");
                text=Regex.Replace(text,@"\b[li]\b(?=['’]|\s|\.|$)","I");
                readings[n]=text.Replace('•','\'');
            }
            Console.WriteLine(start+"\t"+(end+1)+"\t"+string.Join("\t",readings));
        }
    }

    static int Main(string[] args){
        try {
            Console.OutputEncoding=new UTF8Encoding(false);
            english=Language("en-US")??Language("en-GB");
            chinese=Language("zh-Hans-CN");
            if(english==null || chinese==null)return 2;
            passes=args.Length==1 && args[0]=="ULTRA"?3:args.Length==1 && args[0]=="PRECISE"?2:1;
            using(var stream=Console.OpenStandardInput()){
                byte[] data=new byte[3*Size];
                Frame prev=null;
                for(int index=0;;index++){
                    for(int offset=0;offset<data.Length;){
                        int n=stream.Read(data,offset,data.Length-offset);
                        if(n==0){
                            if(offset!=0)return 3;
                            if(prev!=null)prev.Emit();
                            return 0;
                        }
                        offset+=n;
                    }
                    var f=new Frame(index,data);
                    if(f.count>150 && f.Same(prev)){
                        if(f.count>prev.count){
                            f.alternate=prev.mask;
                            f.start=prev.start;
                            prev=f;
                        } else if(prev.alternate==null || f.count*10>=prev.count*9)prev.alternate=f.mask;
                        prev.end=index;
                    } else {
                        if(prev!=null)prev.Emit();
                        prev=f.count>150?f:null;
                    }
                }
            }
        } catch(Exception) {
            // Unsupported OS builds or missing OCR features fall back to speech.
            return 1;
        }
    }
}