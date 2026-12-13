import { expect, test } from 'vitest'
import { defaultLayout, layoutPreferences, normalizeLayout, storedLayout } from '../../src/features/study/studyLayout'

test('empty and malformed saved sizes fall back to the same defaults as the dialog', () => {
  expect(storedLayout({})).toEqual(defaultLayout)
  expect(storedLayout({ studyCaptionSide: 'unknown', studyCaptionDock: 'unknown', studyRatio: 'bad', studyHeight: null })).toEqual(defaultLayout)
})

test('drag, keyboard and persisted values use the same bounds', () => {
  expect(storedLayout({ studyRatio: '95', studyHeight: -1 })).toEqual({ position: 'right', playerRatio: 77, sidebarHeight: 175 })
  expect(normalizeLayout({ position: 'left', playerRatio: 12, sidebarHeight: 800 })).toEqual({ position: 'left', playerRatio: 46, sidebarHeight: 620 })
})

test('all four positions round trip through existing account preferences', () => {
  for (const position of ['left','right','top','bottom'] as const) {
    const layout = { position, playerRatio: 62, sidebarHeight: 410 }
    expect(storedLayout(layoutPreferences(layout))).toEqual(layout)
  }
  expect(storedLayout({ studyCaptionSide: 'left', studyCaptionDock: 'top' }).position).toBe('top')
})
