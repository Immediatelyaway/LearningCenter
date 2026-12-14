<script setup lang="ts">
import { ref,onMounted } from 'vue'
import { AgentSidebar,useAgentSession,useNotices } from './index'
const session=useAgentSession(), notices=useNotices()
const drawer=ref(false), failed=ref(false)
onMounted(()=>session.load().catch(()=>failed.value=true))
</script>
<template>
  <p v-if="failed" role="alert">无法加载会话，请检查服务和登录状态后刷新。</p>
  <div v-else-if="session.user" class="kit">
    <header><button @click="drawer=!drawer" :aria-expanded="drawer">聊天列表</button>
      <RouterLink to="/agent" @click="drawer=false">智能体</RouterLink>
      <RouterLink to="/settings/ai?view=provider" @click="drawer=false">模型设置</RouterLink>
    </header>
    <aside :class="{open:drawer}"><AgentSidebar @navigate="drawer=false"/></aside>
    <main><RouterView /></main>
    <div class="alerts" role="status"><button v-for="msg in notices.items" :key="msg.id" @click="notices.close(msg.id)">{{msg.text}}</button></div>
  </div>
</template>
<style scoped>
.kit{height:100dvh;display:grid;grid-template:52px minmax(0,1fr)/260px minmax(0,1fr)}
header{grid-column:1/-1;display:flex;gap:20px;align-items:center;padding:0 20px;border-bottom:1px solid var(--border);color:var(--muted)}
header button{display:none}.router-link-active{color:var(--accent-ink);font-weight:650}
aside,main{min-width:0;min-height:0;overflow:auto}
aside{padding:14px;background:var(--sidebar);border-inline-end:1px solid var(--border)}
.alerts{position:fixed;bottom:24px;right:22px;display:grid;z-index:1000}
.alerts button{background:var(--surface);box-shadow:var(--shadow);padding:14px;border-radius:9px}
@media(max-width:760px){.kit{grid-template-columns:minmax(0,1fr)}header button{display:block}aside{display:none}aside.open{display:block;position:fixed;inset:52px 0 0;z-index:30}}
</style>
