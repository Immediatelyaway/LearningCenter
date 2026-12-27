// iOS keeps the layout viewport at its original height while the keyboard
// covers the bottom of the visual viewport. Leave pinch zoom to the browser.
export function trackKeyboard() {
  const viewport = window.visualViewport
  if (!viewport || !navigator.maxTouchPoints) return
  const root = document.documentElement
  let frame = 0
  function sync() {
    cancelAnimationFrame(frame)
    frame = requestAnimationFrame(() => {
      const editing = document.activeElement?.matches('input,textarea,[contenteditable="true"]')
      const keyboard = !!editing && viewport!.scale === 1 && innerHeight - viewport!.height > 100
      root.classList.toggle('typing', keyboard)
      if (keyboard) {
        root.style.setProperty('--keyboard-height', viewport!.height + 'px')
        root.style.setProperty('--keyboard-top', viewport!.offsetTop + 'px')
      }
    })
  }
  viewport.addEventListener('resize', sync)
  viewport.addEventListener('scroll', sync)
  document.addEventListener('focusin', sync)
  document.addEventListener('focusout', sync)
  sync()
}
