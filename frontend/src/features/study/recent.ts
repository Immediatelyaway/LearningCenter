// Count local calendar boundaries, including days with 23 or 25 hours.
function ordinal(date: Date) {
  return Date.UTC(date.getFullYear(),date.getMonth(),date.getDate()) / 86400000
}
export function recentGroup(when: string | undefined, now: Date) {
  if (!when) return '更早'
  const age = ordinal(now) - ordinal(new Date(when))
  if (age <= 0) return '今天'
  if (age === 1) return '昨天'
  if (age < 3) return '三天内'
  if (age < 7) return '七天内'
  if (age < 30) return '30 天内'
  return '更早'
}
export function viewPreference(key: string) {
  try { return localStorage.getItem(key) === 'list' ? 'list' : 'grid' } catch { return 'grid' }
}
export function rememberView(key: string, value: string) {
  try { localStorage.setItem(key,value) } catch { /* private browsing */ }
}
