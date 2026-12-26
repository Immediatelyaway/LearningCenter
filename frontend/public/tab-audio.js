// Shared by the website (same-origin frame) and the one-time desktop browser window.
(() => {
  const inline = window.parent !== window && location.hash === '#inline'
  const token = location.hash.slice(1)
  const at = Number(new URLSearchParams(location.search).get('at'))
  const el = id => document.getElementById(id)
  const start = el('start'), stop = el('stop'), send = el('send'), reset = el('reset')
  const status = text => { el('status').textContent = text }
  const limit = 15 * 1024 * 1024
  let stream, recorder, context, timer, heartbeat, pending, closed = false
  const request = (path, options = {}) => fetch(path, {
    method:'POST', credentials:'omit', cache:'no-store', referrerPolicy:'same-origin',
    signal:AbortSignal.timeout(15000), body:options.body,
    headers:{'X-Lingua-Share':token, ...options.headers},
  })
  function release() {
    clearInterval(timer)
    el('level').hidden = true
    stream?.getTracks().forEach(track => track.stop())
    stream = undefined
    if (context) void context.close()
    context = undefined
  }
  function end() {
    closed = true
    clearTimeout(heartbeat)
    if (recorder?.state === 'recording') recorder.stop()
    release()
    pending = undefined
    for (const button of [start,stop,send,reset]) button.hidden = true
  }
  function again(message) {
    pending = undefined
    stop.hidden = send.hidden = reset.hidden = true
    start.hidden = start.disabled = false
    el('timer').textContent = ''
    status(message)
  }
  async function prepare() {
    if (inline) {
      document.documentElement.classList.add('inline')
      if (document.referrer && new URL(document.referrer).origin !== location.origin) return
    } else {
      if (window !== window.parent || !/^[a-f0-9-]{36}$/.test(token) || location.hostname !== '127.0.0.1') {
        status('请从映语的视频详情页打开在线识别。'); return
      }
      history.replaceState(null,'','/')
      let failures = 0
      async function check() {
        if (closed) return
        if (send.disabled) { heartbeat = setTimeout(check, 5000); return }
        try {
          const response = await request('/source')
          if (!response.ok) { failures = 3; throw Error() }
          const url = new URL(await response.text())
          if (url.protocol !== 'https:') throw Error()
          if (Number.isSafeInteger(at) && at > 0 && at <= 604800) {
            if (['www.youtube.com','www.bilibili.com'].includes(url.hostname)) url.searchParams.set('t',String(at))
            else if (url.hostname === 'vimeo.com') url.hash = 't=' + at + 's'
          }
          el('source').href = url.href
          el('source').hidden = false
          failures = 0
        } catch {
          if (!closed && !send.disabled && ++failures >= 3) {
            end()
            status('与映语的连接已关闭。请返回视频详情重新开始。')
          }
        } finally {
          if (!closed) heartbeat = setTimeout(check,failures ? 2000 : 5000)
        }
      }
      await check()
      if (closed) return
    }
    if (!navigator.mediaDevices?.getDisplayMedia || !window.MediaRecorder?.isTypeSupported('audio/webm;codecs=opus')) {
      status('当前环境不支持分享标签页声音，请使用桌面版 Edge 或 Chrome，并通过 HTTPS 或本机地址访问。')
      return
    }
    start.disabled = false
    status('只采集你选择的标签页声音。')
  }
  function finish() {
    if (recorder?.state === 'recording') recorder.stop()
    release()
  }
  start.onclick = async () => {
    start.disabled = true
    status('请选择视频标签页，并勾选分享音频。')
    try {
      const selection = await navigator.mediaDevices.getDisplayMedia({
        video:{displaySurface:'browser'}, audio:{suppressLocalAudioPlayback:false},
        selfBrowserSurface:'exclude', systemAudio:'exclude', surfaceSwitching:'exclude',
      })
      stream = selection
      if (closed) { release(); return }
      const tab = selection.getVideoTracks()[0]?.getSettings().displaySurface === 'browser'
      // The browser requires a video track to show the picker. Drop it before recording.
      selection.getVideoTracks().forEach(track => track.stop())
      const audio = selection.getAudioTracks()[0]
      if (!tab || !audio || audio.readyState !== 'live') {
        release()
        again('没有收到标签页声音。请选择浏览器标签页并勾选分享音频，不支持整个屏幕或窗口。')
        return
      }
      const source = new MediaStream([audio])
      const recording = new MediaRecorder(source,{mimeType:'audio/webm;codecs=opus',audioBitsPerSecond:24000})
      recorder = recording
      context = new AudioContext()
      if (context.state === 'suspended') void context.resume()
      const analyser = context.createAnalyser()
      // A longer window also catches short words when background timers are throttled.
      analyser.fftSize = 32768
      context.createMediaStreamSource(source).connect(analyser)
      const samples = new Float32Array(analyser.fftSize)
      const chunks = []
      let size = 0, heard = false, failed = false, stopAt = 0
      const began = performance.now()
      const elapsed = () => Math.round(performance.now()-began)
      function halt() {
        if (stopAt) return
        stopAt = elapsed()
        stop.hidden = true
        finish()
      }
      recording.ondataavailable = e => {
        if (!e.data.size || closed) return
        size += e.data.size
        chunks.push(e.data)
        if (size >= limit - 65536 || elapsed() >= 3599000) halt()
      }
      recording.onerror = () => { failed = true; halt() }
      recording.onstop = () => {
        release()
        if (closed) return
        stop.hidden = true
        const ms = stopAt || elapsed()
        if (failed || size > limit || ms > 3601000) return again('采集失败或片段过长，请缩短时段重新采集。')
        if (ms < 1000 || size < 64) return again('声音片段太短，请至少播放几秒再停止。')
        if (!heard) return again('未检测到声音。请检查播放和共享设置。如平台限制音频分享，请导入已有字幕。')
        pending = {audio:new Blob(chunks,{type:'audio/webm'}),ms:Math.min(ms,3600000)}
        send.hidden = reset.hidden = false
        status('采集已停止，确认后交给映语。')
      }
      audio.onended = halt
      stop.onclick = halt
      recording.start(1000)
      start.hidden = true
      stop.hidden = false
      el('level').hidden = false
      el('level').value = 0
      status('正在采集，请切回所选视频并播放。')
      timer = setInterval(() => {
        analyser.getFloatTimeDomainData(samples)
        let peak = 0
        for (const sample of samples) peak = Math.max(peak,Math.abs(sample))
        const sound = peak > 0.0005
        el('level').value = Math.min(1, Math.sqrt(peak) * 1.4)
        heard ||= sound
        const seconds = Math.floor(elapsed()/1000)
        el('timer').textContent = Math.floor(seconds/60) + ':' + String(seconds%60).padStart(2,'0')
        status(sound ? '正在采集标签页声音' : heard ? '采集中，当前为静音片段。' : '正在采集，当前没有检测到声音。请在视频标签页播放。')
        if (seconds >= 3599) halt()
      },250)
    } catch (error) {
      release()
      if (!closed) again(error.name === 'NotAllowedError' ? '已取消或未获授权，可以重新选择。' : '无法采集此标签页，请检查浏览器权限和音频分享设置。')
    }
  }
  reset.onclick = () => again('已丢弃。')
  send.onclick = async () => {
    if (!pending) return
    send.disabled = reset.disabled = true
    status('正在将音频交给映语…')
    try {
      if (inline) {
        window.parent.postMessage({type:'lingua-tab-audio',...pending},location.origin)
      } else {
        const response = await request('/audio',{body:pending.audio,headers:{'X-Duration-Ms':String(pending.ms)}})
        if (!response.ok) throw Error()
      }
      end()
      status('已交给映语。请返回映语核对开始时间，点击「开始识别」。可关闭此页。')
    } catch {
      send.disabled = reset.disabled = false
      status('发送失败，请确认映语的识别窗口仍然开启并重试。')
    }
  }
  window.addEventListener('pagehide', end, {once:true})
  void prepare()
})()
