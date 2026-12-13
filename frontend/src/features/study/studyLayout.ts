export type StudyLayout = {
  position: 'left' | 'right' | 'top' | 'bottom'
  playerRatio: number
  sidebarHeight: number
}

export const defaultLayout: StudyLayout = { position:'right', playerRatio:64, sidebarHeight:300 }
export const ratioLimits = { min:46, max:77 }
export const heightLimits = { min:175, max:620 }

export function clamp(value: number, fallback: number, limits: { min: number; max: number }) {
  return Number.isFinite(value) ? Math.min(limits.max, Math.max(limits.min, Math.round(value))) : fallback
}

export function normalizeLayout(layout: StudyLayout): StudyLayout {
  return {
    position: layout.position,
    playerRatio: clamp(layout.playerRatio, defaultLayout.playerRatio, ratioLimits),
    sidebarHeight: clamp(layout.sidebarHeight, defaultLayout.sidebarHeight, heightLimits),
  }
}

export function storedLayout(saved: Record<string, unknown>): StudyLayout {
  const dock = saved.studyCaptionDock
  const side = saved.studyCaptionSide === 'left' ? 'left' : 'right'
  return normalizeLayout({
    position: dock === 'top' || dock === 'bottom' ? dock : side,
    playerRatio: Number(saved.studyRatio ?? defaultLayout.playerRatio),
    sidebarHeight: Number(saved.studyHeight ?? defaultLayout.sidebarHeight),
  })
}

export function layoutPreferences({ position, playerRatio, sidebarHeight }: StudyLayout) {
  return {
    studyCaptionDock: position === 'top' || position === 'bottom' ? position : 'side',
    studyCaptionSide: position === 'left' ? 'left' : 'right',
    studyRatio: playerRatio,
    studyHeight: sidebarHeight,
  }
}
