// This script runs in the two supported embeds, without native privileges.
// Only relay media state after a handshake with our own top-level page.
(() => {
  if (window === top || parent !== top || location.protocol !== 'https:') return
  if (!(location.host === 'player.bilibili.com' && location.pathname === '/player.html') &&
      !(location.host === 'open.douyin.com' && location.pathname === '/player/video')) return
  const workspace = '__WORKSPACE_ORIGIN__'
  let active, observer, connected = false
  const events = ['loadedmetadata', 'timeupdate', 'playing', 'pause', 'seeked', 'ended', 'ratechange', 'durationchange', 'volumechange']
  function report() {
    if (!connected || !active?.isConnected || active.readyState < 1 ||
        !Number.isFinite(active.duration) || active.duration <= 0) return
    parent.postMessage({linguaPlayer:'v1',state:{
      ready:true, durationMs:Math.round(active.duration*1000),
      positionMs:Math.round(active.currentTime*1000), rate:active.playbackRate,
      volume: active.muted ? 0 : active.volume,
      playing: !active.paused && !active.ended, ended:active.ended
    }},workspace)
  }
  function bind() {
    if (active?.isConnected) return
    if (active) for (const name of events) active.removeEventListener(name, report)
    active = document.querySelector('video')
    if (active) {
      for (const name of events) active.addEventListener(name, report)
      report()
    }
  }
  window.addEventListener('message', event => {
    const data = event.data
    if (event.origin !== workspace || event.source !== parent || data?.linguaPlayer !== 'v1') return
    if (data.cmd === 'hello') {
      if (!connected) {
        connected = true
        bind()
        observer = new MutationObserver(bind)
        observer.observe(document, {childList:true, subtree:true})
      } else report()
      return
    }
    if (!connected || !active?.isConnected || active.readyState < 1) return
    const value = data.value
    try {
      switch (data.cmd) {
        case 'play': active.play().catch(report); break
        case 'pause': active.pause(); break
        case 'seek':
          if (Number.isFinite(value) && value >= 0 && value <= 604800000)
            active.currentTime = Math.min(active.duration, value/1000)
          break
        case 'volume':
          if (Number.isFinite(value) && value >= 0 && value <= 1) {
            active.volume = value
            if (value > 0) active.muted = false
          }
          break
        case 'rate':
          if (Number.isFinite(value) && value >= 0.5 && value <= 2) active.playbackRate = value
          break
      }
    } catch { report() }
  })
})()
