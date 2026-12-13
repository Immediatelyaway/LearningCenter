type RGB = [number, number, number]
export const defaultAccent = '#000000'
const black: RGB = [0, 0, 0]
const white: RGB = [255, 255, 255]
const rgb = (hex: string): RGB => {
  const value = Number.parseInt(hex.slice(1), 16)
  return [value >> 16 & 255, value >> 8 & 255, value & 255]
}
const luminance = (color: RGB) => color.reduce((sum, channel, index) => {
  const s = channel / 255
  return sum + [.2126, .7152, .0722][index] * (s <= .04045 ? s / 12.92 : ((s + .055) / 1.055) ** 2.4)
}, 0)
function contrast(a: RGB, b: RGB) {
  const first = luminance(a) + .05
  const second = luminance(b) + .05
  return Math.max(first, second) / Math.min(first, second)
}
function readable(color: RGB, canvas: RGB, end: RGB, ratio: number) {
  for (let strength = 0; strength <= 100; strength += 5) {
    const mixed = color.map((channel, index) => Math.round(channel + (end[index] - channel) * strength / 100)) as RGB
    if (contrast(mixed, canvas) >= ratio) return mixed
  }
  return end
}
const css = (value: RGB) => 'rgb(' + value.join(' ') + ')'
export function accentPalette(hex: string, dark: boolean) {
  const accent = rgb(hex)
  const target = dark ? white : black
  const fill = readable(accent, rgb(dark ? '#1a1a1a' : '#ffffff'), target, 3)
  const ink = readable(accent, rgb(dark ? '#292929' : '#f4f5f8'), target, 4.5)
  const useWhite = contrast(fill, white) >= contrast(fill, black)
  return { fill: css(fill), ink: css(ink), on: useWhite ? '#fff' : '#000', hoverToward: useWhite ? '#000' : '#fff' }
}
