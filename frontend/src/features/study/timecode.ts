export function formatTimecode(ms: number) {
  const whole = Math.max(0, Math.round(ms))
  const seconds = Math.floor(whole / 1000)
  const hours = Math.floor(seconds / 3600)
  const part = (value: number) => String(value).padStart(2, '0')
  const fraction = whole % 1000 ? '.' + String(whole % 1000).padStart(3, '0').replace(/0+$/, '') : ''
  return (hours ? part(hours) + ':' : '') + part(Math.floor(seconds / 60) % 60) + ':' + part(seconds % 60) + fraction
}

export function parseTimecode(input: string) {
  const parts = input.trim().replaceAll('：', ':').split(':')
  if (parts.length > 3 || !/^\d+(\.\d{1,3})?$/.test(parts.at(-1) ?? '') ||
      parts.slice(0, -1).some(part => !/^\d+$/.test(part))) return undefined
  const numbers = parts.map(Number)
  if (numbers.slice(1).some(number => number >= 60)) return undefined
  const ms = Math.round(numbers.reduce((total, number) => total * 60 + number, 0) * 1000)
  return Number.isSafeInteger(ms) ? ms : undefined
}
