export interface TimeRange { startMs: number; endMs: number }
export interface TimelineClip extends TimeRange { id: string; text: string }

export const clampTime = (value: number, limit: number) => Math.round(Math.max(0, Math.min(limit, value)))

export function adjustRange(range: TimeRange, duration: number, handle: 'start' | 'end' | 'move', delta: number): TimeRange {
  const offset = Math.round(delta)
  if (handle === 'start') return { ...range, startMs: clampTime(range.startMs + offset, range.endMs - 1) }
  if (handle === 'end') return { ...range, endMs: Math.max(range.startMs + 1, clampTime(range.endMs + offset, duration)) }
  const length = range.endMs - range.startMs
  const startMs = clampTime(range.startMs + offset, duration - length)
  return { startMs, endMs: startMs + length }
}
