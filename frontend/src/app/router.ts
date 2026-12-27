import { lite, embedded } from './edition'
import { createRouter, createWebHistory } from 'vue-router'
import { initializeDesktopWorkspace, shouldOpenDesktopGuest } from './desktopGuest'
import { desktopLocalMedia } from './localMedia'
import { useSession } from '../stores/session'

const library = () => import('../features/library/LibraryPage.vue')
const settings = () => import('../features/settings/SettingsPage.vue')
const vocabulary = () => import('../features/vocabulary/VocabularyPage.vue')
export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/library' },
    { path: '/login', component: () => import('../features/auth/AuthPage.vue'), meta: { public: true } },
    { path: '/register', component: () => import('../features/auth/AuthPage.vue'), meta: { public: true } },
    { path: '/library/:folderId?', component: library },
    { path: '/trash', component: library },
    { path: '/documents', redirect: '/library' },
    { path: '/documents/:documentId(\\d+)', component: () => import('../features/reading/ReaderPage.vue') },
    { path: '/study/:videoId', component: () => import('../features/study/StudyPage.vue') },
    { path: '/recent', component: () => import('../features/study/RecentPage.vue') },
    { path: '/agent/lessons', component: () => import('../features/agent/SubtitleLessons.vue') },
    { path: '/agent/:chatId?', component: () => import('../features/agent/AgentPage.vue') },
    { path: '/tasks', component: () => import('../features/tasks/TasksPage.vue') },
    { path: '/corpus', redirect: to => ({ path:'/library',query:{ search:'subtitle',q:typeof to.query.q==='string' ? to.query.q : undefined } }) },
    { path: '/practice', component: () => import('../features/practice/PracticePage.vue') },
    { path: '/plans', component: () => import('../features/plans/LearningPlansPage.vue') },
    { path: '/favorites', component: () => import('../features/favorites/FavoritesPage.vue') },
    { path: '/review', redirect: '/recent' },
    { path: '/recent/:videoId/test', component: () => import('../features/practice/VideoPractice.vue'), beforeEnter: () => lite ? '/recent' : true },
    { path: '/vocabulary', redirect: to => ({ path:'/favorites',query:{ ...to.query,tab:'words' } }) },
    { path: '/dictionary', component: vocabulary },
    { path: '/settings', redirect: '/settings/profile' },
    { path: '/settings/:section(profile|appearance|general|ai)', component: settings },
    { path: '/:pathMatch(.*)*', redirect: '/library' },
  ],
})

router.beforeEach(async to => {
  if (lite && /^\/(agent|documents|practice)(\/|$)/.test(to.path)) return '/library'
  if (embedded && to.meta.public) return '/library'
  const session = useSession()
  try { await session.initialize() } catch {
    if (embedded) throw new Error('无法打开资料库，请重新启动映语。')
    if (!to.meta.public) return { path:'/login', query:{ next:to.fullPath } }
    return
  }
  if (session.user) initializeDesktopWorkspace(session.user.email)
  if (!session.user && !to.meta.public) return { path: '/login', query: { next: to.fullPath, guest:shouldOpenDesktopGuest() ? '1' : undefined } }
  if (session.user && to.meta.public) return '/library'
})

window.addEventListener('lingua-desktop-command', event => {
  if (!(event instanceof CustomEvent)) return
  const route = router.currentRoute.value
  switch (event.detail) {
    case 'model-settings':
      void router.push('/settings/ai')
      break
    case 'library':
      void router.push('/library')
      break
    case 'upload': {
      const inLibrary = route.matched.some(record => record.path === '/library/:folderId?')
      void router.push({
        path: inLibrary ? route.path : '/library',
        query: { ...(inLibrary ? route.query : {}), action: desktopLocalMedia ? 'link-local' : 'upload' },
      })
      break
    }
    case 'agent':
      if (route.matched.some(record => record.path === '/agent/:chatId?')) {
        document.querySelector<HTMLTextAreaElement>('textarea[aria-label="聊天消息"]')?.focus()
      } else {
        void router.push('/agent')
      }
      break
    case 'new-chat':
      void router.push('/agent')
      break
    default:
      return
  }
  event.preventDefault()
})
