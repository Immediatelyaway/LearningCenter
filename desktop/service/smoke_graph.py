"""Full Windows integration. Scripted provider, real Spring + sidecar + SQL + tools."""
import sys, time, json, os, threading, tempfile, uuid, subprocess
from unittest.mock import patch
from pathlib import Path

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from smoke import run, completed

native_calls=[]
requests=[]
answers=[]
class Model(BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass

    def do_POST(self):
        body=json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        prompt=body["messages"][1]["content"]
        requests.append(prompt)
        assert "工具清单" in body["messages"][0]["content"]
        answer=answers.pop(0)
        data=json.dumps(dict(choices=[dict(message=dict(role="assistant",content=answer if isinstance(answer,str)
            else json.dumps(answer,ensure_ascii=False)),finish_reason="stop")])).encode()
        if body.get("tools"):
            native_calls.append(body)
            if isinstance(answer,dict):
                fn=dict(name=answer["tool"],arguments=json.dumps(answer["args"]))
                data=json.dumps(dict(choices=[dict(message=dict(role="assistant",content=None,
                    tool_calls=[dict(type="function",id="test",function=fn)]),finish_reason="tool_calls")])).encode()
        self.send_response(200)
        self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)

def action(name,finish=False,**args):
    return dict(tool=name,args=args,finish=finish)

svc=Path(sys.argv[1]).resolve()
assert (svc/"agent/python/python.exe").is_file()
with tempfile.TemporaryDirectory(prefix="LinguaGraph ") as home, ThreadingHTTPServer(("127.0.0.1",11434),Model) as server:
    threading.Thread(target=server.serve_forever,daemon=True).start()
    try:
        goal="帮我生成两套题（分别是第一课、第二课中收藏的词汇和台词）"
        if len(sys.argv)>2:
            # Optional upgrade check with a disposable database created by 0.12.0.
            with run(Path(sys.argv[2]).resolve(),"windows-x64",home) as old:
                provider=old("/ai/providers",dict(name="Prior",baseUrl="http://127.0.0.1:11434/v1",apiKey="test-only"))
                prior=old("/ai/providers/"+provider["id"]+"/models",dict(modelIdentifier="old"))
                legacy="/agent/chats/"+old("/agent/chats",dict(title="legacy",approval="CHANGES",modelId=prior["id"]))["id"]
                def old_turn(text,*rows):
                    answers.extend(rows)
                    completed(old,old(legacy+"/turns",dict(text=text,attachments=[]))["activeTaskId"])
                    assert not answers
                    return old(legacy)["messages"][-1]["text"]
                for prompt in (goal,"重试"):
                    response=old_turn(prompt,*[action("CREATE_PRACTICE",business=dict(title=str(i))) for i in range(3)])
                    assert "当前请求未明确授权" in response,response
                response=old_turn("为什么会这样，我要授权","重新查看词汇。\n"+json.dumps(action("VIDEO_VOCABULARY",resourceId="1")))
                assert '"tool"' in response
            print("Reproduced legacy denial, failed retry and exposed envelope")
        with patch.dict(os.environ,LINGUA_MEDIA_GRANTS=home),run(svc,"windows-x64",home) as call:
            p=call("/ai/providers",dict(name="Mock",baseUrl="http://127.0.0.1:11434/v1",apiKey="test-only"))
            model=call("/ai/providers/"+p["id"]+"/models",dict(modelIdentifier="mock"))
            path="/agent/chats/"+call("/agent/chats",dict(title="graph",approval="CHANGES",strength="BALANCED",modelId=model["id"]))["id"]
            def turn(text,*responses,**extra):
                assert not answers
                answers.extend(responses)
                task=call(path+"/turns",dict(text=text,attachments=[],**extra))
                completed(call,task["activeTaskId"])
                result=call(path)
                print(text,result["messages"][-1]["text"][:120],result.get("pending",{}).get("title") if result.get("pending") else "-",flush=True)
                assert not answers
                return result
            row=turn("abandon","放弃")["messages"][-1]
            assert row["details"]["agentRun"]["calls"]==1 and row["text"]=="放弃"
            # A prose prefix used to make the JSON envelope appear in the chat.
            mixed="我先查一下。\n"+json.dumps(action("LOOKUP_WORD",True,query="go"))
            shown=turn("查词 go",mixed)["messages"][-1]["text"]
            assert "go" in shown and '"tool"' not in shown
            draft=action("CREATE_PRACTICE",business=dict(sources=["VIDEO_WORDS"],videos=["第一课"]))
            denied=turn("不要生成两套题，只解释题型",draft)
            assert not denied.get("pending") and call("/practice/rounds")["total"]==0
            absent=turn(goal,draft)
            assert "没有找到" in absent["messages"][-1]["text"],absent["messages"][-1]
            ids=[]
            for i,(term,meaning) in enumerate([("apple","苹果"),("banana","香蕉")]):
                title=["01. 第一课 (One).mp4","02. 第二课 (Two).mp4"][i]
                vid=call("/library/local-files",dict(key=str(uuid.uuid4()),filename=title,sizeBytes=1200+i,durationMs=3000))
                ids.append(vid["id"])
                track=call("/videos/"+vid["id"]+"/subtitle-tracks",dict(title="Script",learningLanguage="en",nativeLanguage="zh-CN"))
                url="/subtitle-tracks/"+track["id"]+"/segments"
                call(url,dict(startMs=100,endMs=1250,learningText="I like "+term+".",nativeText="我喜欢"+meaning+"。"))
                call(url,dict(startMs=1300,endMs=2300,learningText="Not saved.",nativeText="没有收藏。"))
                segment=call(url)["items"][0]
                if i==0:
                    call("/favorite-lines/segments/"+segment["resourceId"],dict(revision=segment["revision"]),"PUT")
                    call("/wordbook",dict(lemma=term,language="en",customDefinition=meaning,
                         context=dict(videoId=vid["id"],startMs=100,learningText=segment["learningText"])))
            if len(sys.argv)>2:
                current=path
                path=legacy
                assert '"tool"' not in call(path)["messages"][-1]["text"]
                restored=turn("重试",draft)["pending"]
                assert json.loads(requests[-1])["goal"]==goal and "2 套" in restored["title"]
                completed(call,call(path+"/resolve",dict(pendingId=restored["id"],decision="decline"))["activeTaskId"])
                path=current
                print("PASS restored a failed prior-version request without auto-approval")
            preview=turn("重试",draft)["pending"]
            assert json.loads(requests[-1])["goal"]==goal
            assert "2 套" in preview["title"] and "收藏单词、收藏台词" in preview["description"]
            def resolve_practice(preview,decision):
                completed(call,call(path+"/resolve",dict(pendingId=preview["id"],decision=decision))["activeTaskId"])
                return call(path)["messages"][-1]
            failed=resolve_practice(preview,"approve")
            assert "本批没有创建" in failed["text"] and call("/practice/rounds")["total"]==0,failed
            call("/favorite-lines/segments/"+segment["resourceId"],dict(revision=segment["revision"]),"PUT")
            call("/wordbook",dict(lemma=term,language="en",customDefinition=meaning,
                 context=dict(videoId=vid["id"],startMs=100,learningText=segment["learningText"])))
            preview=turn("重试",draft)["pending"]
            assert json.loads(requests[-1])["goal"]==goal
            resolve_practice(preview,"decline")
            assert call("/practice/rounds")["total"]==0
            preview=turn(goal,action("CREATE_PRACTICE",business=dict(separate=True,
                sources=["FAVORITE_WORDS","FAVORITE_LINES"],videos=["第一课","第二课"])))["pending"]
            assert call("/practice/rounds")["total"]==0
            saved=resolve_practice(preview,"approve")
            assert len(saved["details"]["practices"])==2,saved
            for i,ref in enumerate(saved["details"]["practices"]):
                deck=call("/practice/rounds/"+ref["practiceRoundId"])
                assert deck["settings"]["videoIds"]==[ids[i]]
                assert {q["item"]["kind"] for q in deck["questions"]}=={"word","sentence"}
                assert all(q["item"]["origin"]["videoId"]==ids[i] and q["item"]["id"].startswith("favorite-") for q in deck["questions"])
            assert call("/practice/rounds")["total"]==2
            turn("重试",draft)
            assert json.loads(requests[-1])["goal"]=="重试" and call("/practice/rounds")["total"]==2
            print("PASS scoped favorite practice, rollback, decline, retry and two distinct decks")
            online=call('/library/online-videos',dict(title='示例视频',link='https://vimeo.com/59282/abcdef1234#t=10s'))['video']
            for finish in (False,True):
                before=len(requests)
                handoff=turn("从第10秒开始，极高档生成英文字幕",
                    action("RECOGNIZE_VIDEO",finish,language="en",strength="ULTRA",startMs=10000),
                    contextVideoId=online["id"],scene={"time":"00:10"})["messages"][-1]
                assert len(requests)==before+1 and "abcdef1234" not in str(requests[-1])
                assert "授权分享" in handoff["text"] and "taskId" not in handoff["details"]
                link=handoff["details"]["videos"][0]
                assert link["id"]==online["id"] and link["recognizeOnline"] and link["positionMs"]==10000
                assert link["strength"]=="ULTRA" and link["language"]=="en"
            print("PASS online audio handoff with and without explicit finish")
            video=call("/library/local-files",dict(key=str(uuid.uuid4()),filename="example.mp4",sizeBytes=800,durationMs=9000))
            scene=dict(time="00:03",caption="Would you help?",before="Hey",selection="Would",player=True)
            turn("这句为什么用 would",action("SCENE"),"委婉请求",contextVideoId=video["id"],scene=scene)
            assert "Would you help?" not in requests[-2] and "Would you help?" in requests[-1]
            turn("查词",action("LOOKUP_WORD",query="go"),action("LIST_WORDS",query="go"),"已查过")
            assert "LOOKUP_WORD" in requests[-1] and "LIST_WORDS" in requests[-1]
            turn("复核错误",action("READ_SUBTITLES",resourceId="98765"),action("LOOKUP_WORD",True,query="go"))
            assert "未经核验" in requests[-1]
            turn("查找资料",action("ASK",question="需要哪个视频？"))
            prompt=call(path)["pending"]
            assert prompt["kind"]=="QUESTION"
            answers.append("已收到")
            completed(call,call(path+"/resolve",dict(pendingId=prompt["id"],decision="第一课"))["activeTaskId"])
            assert "第一课" in requests[-1]
            turn("查我的学习偏好",action("PREFERENCES"),"已读取偏好",options=dict(nativeTools=True,temperature=0.2))
            assert len(native_calls)==2 and native_calls[0]["temperature"]==0.2 and "学习语言" in requests[-1]
            player=turn("太快了",action("PLAYER",True,action="speed",value=0.75),contextVideoId=video["id"],scene=scene)["pending"]
            assert player["data"]["value"]==0.75
            completed(call,call(path+"/resolve",dict(pendingId=player["id"],decision="played"))["activeTaskId"])
            assert "播放器已执行" in call(path)["messages"][-1]["text"]
            track=call('/videos/'+video['id']+'/subtitle-tracks',dict(title='Test',learningLanguage='en',nativeLanguage='zh-CN'))
            segments='/subtitle-tracks/'+track['id']+'/segments'
            call(segments,dict(startMs=500,endMs=1200,learningText='Helo.',nativeText='你好。'))
            original=call(segments)["items"][0]
            operation=action("CORRECT_CUE",True,resourceId=video["id"],segmentId=original["resourceId"],
                             revision=original["revision"],text="Hello.")
            prompt=turn("核对并修正字幕",action("REVIEW_CUES"),operation,contextVideoId=video["id"],scene=scene)["pending"]
            assert "Helo." in requests[-1] and prompt["kind"]=="APPROVAL"
            assert call(segments)["items"][0]["learningText"]=="Helo."
            completed(call,call(path+"/resolve",dict(pendingId=prompt["id"],decision="approve"))["activeTaskId"])
            line=call(segments)["items"][0]
            assert line["learningText"]=="Hello." and line["nativeText"]=="你好。" and line["startMs"]==500,line
            media=Path(home)/'test.wav'
            subprocess.run(['powershell.exe','-NoProfile','-Command',
                "Add-Type -AssemblyName System.Speech; $voice=New-Object System.Speech.Synthesis.SpeechSynthesizer; $voice.SetOutputToWaveFile('test.wav'); $voice.Speak('Please open the window. Today is a beautiful day.'); $voice.Dispose()"],cwd=home,check=True)
            key=str(uuid.uuid4())
            voice=call('/library/local-files',dict(key=key,filename=media.name,sizeBytes=media.stat().st_size,durationMs=3000))
            (Path(home)/('1-'+key)).write_text(str(media),encoding='utf8')
            pending=turn("生成英文字幕，再检查识别结果",action("RECOGNIZE_VIDEO",language="en"),
                         contextVideoId=voice["id"],scene={"time":"00:01"})["pending"]
            assert pending["tool"]=="RECOGNIZE_VIDEO",pending
            answers.extend([action("WAIT_RECOGNITION"),action("REVIEW_CUES",True,resourceId=voice["id"])])
            completed(call,call(path+"/resolve",dict(pendingId=pending["id"],decision="approve"))["activeTaskId"])
            status=call(path)["messages"][-1]
            assert "参考分" in status["text"] and "segmentId=" not in status["text"],status
            print("Whisper",status["text"][:200])
            low=turn("找出分数较低的台词",action("REVIEW_CUES",True,threshold=1.0),contextVideoId=voice["id"],scene={"time":"00:01"})
            assert "低于 1.0" in low["messages"][-1]["text"]
            path="/agent/chats/"+call("/agent/chats",dict(title="resume",approval="CHANGES",strength="BALANCED",modelId=model["id"]))["id"]
            again=turn("上次的识别完成了吗",action("LAST_RECOGNITION",True))
            assert "SUCCEEDED" in again["messages"][-1]["text"]
            save=turn("把 abandon 加入生词本",action("SAVE_WORD",True,word="abandon"))
            assert save["pending"]["kind"]=="APPROVAL" and "abandon" not in call("/wordbook/highlights").get("en",[])
        time.sleep(1)
        with run(svc,"windows-x64",home) as call:
            reply=call(path+"/resolve",dict(pendingId=save["pending"]["id"],decision="approve"))
            completed(call,reply["activeTaskId"])
            result=call(path)
            print(result["messages"][-1]["text"])
            assert "abandon" in call("/wordbook/highlights")["en"]
            assert "agentRun" in result["messages"][-1]["details"]
            assert not answers
        print("PASS graph integration: direct, context, two reads, recovery, clarification, restart and approval")
    finally:
        server.shutdown()
