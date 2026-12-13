export const subtitleLanguages = [
  ['en', 'English'], ['zh-CN', '简体中文'], ['zh-TW', '繁體中文'], ['ja', '日本語'],
  ['ko', '한국어'], ['es', 'Español'], ['fr', 'Français'], ['de', 'Deutsch'],
  ['pt', 'Português'], ['it', 'Italiano'], ['ru', 'Русский'], ['ar', 'العربية'],
  ['hi', 'हिन्दी'], ['vi', 'Tiếng Việt'], ['th', 'ไทย'], ['id', 'Bahasa Indonesia'],
] as const

export function subtitleLanguage(tag: string, fallback: string) {
  if (subtitleLanguages.some(([code]) => code === tag)) return tag
  return subtitleLanguages.find(([code]) => code.split('-')[0] === tag.toLowerCase().split('-')[0])?.[0] ?? fallback
}
