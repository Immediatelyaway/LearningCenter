import { BookOpen, BriefcaseBusiness, Clapperboard, Code, Gamepad2, Globe2, Music, Star } from 'lucide-vue-next'

export const folderIcons = {
  book: { label:'书本', glyph:BookOpen },
  film: { label:'影片', glyph:Clapperboard },
  star: { label:'星标', glyph:Star },
  globe: { label:'环球', glyph:Globe2 },
  music: { label:'音乐', glyph:Music },
  game: { label:'游戏', glyph:Gamepad2 },
  code: { label:'代码', glyph:Code },
  briefcase: { label:'工作', glyph:BriefcaseBusiness },
} as const
