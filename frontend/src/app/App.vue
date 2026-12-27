<script setup lang="ts">
import { lite, embedded } from './edition'
import { defineAsyncComponent, onMounted, onUnmounted, provide, ref } from 'vue'
import { useRoute, useRouter, RouterView } from 'vue-router'
import { CheckCircle2, CircleAlert, X } from 'lucide-vue-next'
import { shouldOpenDesktopGuest } from './desktopGuest'
import Workspace from './Workspace.vue'
import ReleaseUpdate from './ReleaseUpdate.vue'
import DocumentImport from '../features/reading/DocumentImport.vue'
import { documentIntake } from '../features/reading/documentIntake'
import { useSession } from '../stores/session'
import { useNotices } from '../stores/notices'

const route = useRoute()
const router = useRouter()
const session = useSession()
const notices = useNotices()
const importer = ref<InstanceType<typeof DocumentImport>>()
provide(documentIntake, (files,options) => importer.value?.open(files,options))
const QuickSetupDialog = defineAsyncComponent(() => import('../features/settings/QuickSetupDialog.vue'))
function expired() {
  const guest = shouldOpenDesktopGuest(session.user?.email)
  session.clear()
  if (!route.meta.public) void router.replace({ path: '/login', query: { next: route.fullPath, guest:guest ? '1' : undefined } })
}
onMounted(() => window.addEventListener('session-expired', expired))
onUnmounted(() => window.removeEventListener('session-expired', expired))
</script>

<template>
  <RouterView v-if="route.meta.public" />
  <Workspace v-else-if="session.user"><RouterView />
    <DocumentImport v-if="!lite" ref="importer" :key="session.user.id" />
    <QuickSetupDialog v-if="!embedded && session.preferencesReady && session.preferences.preferences.quickSetupPending === true" :key="session.user.id" />
  </Workspace>
  <div v-else class="loading-app" aria-label="正在打开工作空间"><img src="/mark.svg" alt="" width="36" /></div>
  <ReleaseUpdate v-if="!embedded" :importing="!!importer?.hasWork" />
  <TransitionGroup name="toast" tag="div" class="notice-stack" aria-live="polite">
    <div v-for="notice in notices.items" :key="notice.id" :class="['notice', { 'notice-error': notice.error }]">
      <component :is="notice.error ? CircleAlert : CheckCircle2" :size="18" />
      <span>{{ notice.text }}</span>
      <button class="icon-button" aria-label="关闭通知" @click="notices.close(notice.id)"><X :size="15" /></button>
    </div>
  </TransitionGroup>
</template>
