type GuestLogin = { identifier: string; password: string }
const bridge = (window as Window & { webkit?: { messageHandlers?: {
  linguaDesktopGuest?: { postMessage(input: {action:'guest'}): Promise<GuestLogin> }
} } }).webkit?.messageHandlers?.linguaDesktopGuest

export const desktopGuestAvailable = Boolean(bridge)
type DesktopWorkspace = 'guest' | 'account'
const workspaceKey = 'lingua.desktop.workspace'
let workspaceChoice: DesktopWorkspace | undefined

export const desktopGuestEmail = (identifier: string) => identifier + '@desktop.invalid'

function chosenWorkspace() {
  if (workspaceChoice) return workspaceChoice
  try { return localStorage.getItem(workspaceKey) } catch { return null }
}

export function rememberDesktopWorkspace(choice: DesktopWorkspace) {
  if (!desktopGuestAvailable) return
  workspaceChoice = choice
  try { localStorage.setItem(workspaceKey, choice) } catch {}
}

function guestAddress(email: string) {
  return /^desktop_[a-z0-9_]+@desktop\.invalid$/i.test(email)
}

export function initializeDesktopWorkspace(email: string) {
  if (desktopGuestAvailable && !chosenWorkspace()) rememberDesktopWorkspace(guestAddress(email) ? 'guest' : 'account')
}

export function shouldOpenDesktopGuest(currentEmail?: string) {
  return desktopGuestAvailable && chosenWorkspace() !== 'account' && (!currentEmail || guestAddress(currentEmail))
}

export async function desktopGuestCredentials() {
  if (!bridge) throw new Error('本机工作区仅在新版桌面端可用。')
  return bridge.postMessage({action:'guest'})
}
