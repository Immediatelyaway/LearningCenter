<script setup lang="ts">
import { copyText } from '../../app/copyText'
import { computed, onUnmounted, ref, watch } from 'vue'
import { Check, Copy, Ellipsis, GitBranch, Square, ThumbsUp, Link2, Volume2 } from 'lucide-vue-next'
import { DropdownMenuRoot, DropdownMenuContent, DropdownMenuItem, DropdownMenuPortal, DropdownMenuTrigger } from 'reka-ui'
import { api } from '../../api/http'
import { useNotices } from '../../stores/notices'
import { useRouter } from 'vue-router'
import { chatPage, chatUrl, type AgentChat, type ChatMessage } from './agentChat'

const props=defineProps<{chatId:string;message:ChatMessage;speaking:boolean}>()
const emit=defineEmits<{branch:[AgentChat];read:[]}>()
const router=useRouter()
const notices=useNotices()
const base=computed(()=>chatUrl(props.chatId)+'/messages/'+props.message.id)
const liked=ref(false)
watch(()=>!!(props.message.details as {liked?:boolean}|undefined)?.liked,value=>{liked.value=value},{immediate:true})
const saving=ref(false)
const branching=ref(false)
const copied=ref(false)
let timer:number|undefined
async function copyLink(){
  const path=router.resolve(chatPage(props.chatId)+'#reply-'+props.message.id).href
  try{
    await copyText(new URL(path,window.location.href).href)
    notices.show('已复制回复链接')
  }catch{notices.show('无法复制链接。',true)}
}
async function copy(){
  try {
    await copyText(props.message.text)
    copied.value=true
    window.clearTimeout(timer)
    timer=window.setTimeout(()=>{copied.value=false},1800)
  } catch {notices.show('无法复制，请选择回答文字复制。',true)}
}
async function vote(){
  if(saving.value)return
  saving.value=true
  try{
    const next=!liked.value
    await api(base.value+'/feedback',{method:'PATCH',body:{liked:next}})
    liked.value=next
  }catch(error){notices.failed(error)}
  finally{saving.value=false}
}
async function branch(){
  if(branching.value)return
  branching.value=true
  try{emit('branch',await api<AgentChat>(base.value+'/branch',{method:'POST'}))}
  catch(error){notices.failed(error)}
  finally{branching.value=false}
}
onUnmounted(()=>window.clearTimeout(timer))
</script>
<template>
  <footer class="reply-actions" aria-label="回复操作">
    <button :title="copied?'已复制':'复制回复'" :aria-label="copied?'已复制':'复制回复'" @click="copy"><component :is="copied?Check:Copy"/></button>
    <button :aria-pressed="liked" :disabled="saving" title="点赞" aria-label="点赞" @click="vote"><ThumbsUp/></button>
    <button :title="speaking?'停止朗读':'朗读回复'" :aria-label="speaking?'停止朗读':'朗读回复'" :aria-pressed="speaking" @click="emit('read')"><component :is="speaking?Square:Volume2"/></button>
    <button title="复制回复链接" aria-label="复制回复链接" @click="copyLink"><Link2/></button>
    <DropdownMenuRoot>
      <DropdownMenuTrigger :disabled="branching" title="更多操作" aria-label="更多操作"><Ellipsis/></DropdownMenuTrigger>
      <DropdownMenuPortal><DropdownMenuContent class="reply-menu" align="start" :side-offset="4">
        <DropdownMenuItem class="reply-menu-item" @select="branch"><GitBranch :size="15"/> 分支到新聊天</DropdownMenuItem>
      </DropdownMenuContent></DropdownMenuPortal>
    </DropdownMenuRoot>
    <time :datetime="message.createdAt" :title="new Date(message.createdAt).toLocaleString()">{{ new Date(message.createdAt).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'}) }}</time>
  </footer>
</template>
<style scoped>
.reply-actions { display:flex; align-items:center; gap:2px; color:var(--muted); }
.reply-actions button { display:grid; place-items:center; width:30px; height:30px; border-radius:7px; }
.reply-actions svg { width:15px; height:15px; }
.reply-actions button:hover,.reply-actions button[aria-pressed=true] { color:var(--accent-ink); background:var(--accent-wash); }
.reply-actions time { margin-inline-start:6px; font-size:.78rem; font-variant-numeric:tabular-nums; }
.reply-menu { z-index:80; padding:4px; background:var(--surface); color:var(--text); border:1px solid var(--border); border-radius:9px; box-shadow:var(--shadow); }
.reply-menu-item { display:flex; align-items:center; gap:8px; padding:6px 10px; border-radius:6px; cursor:pointer; }
.reply-menu-item[data-highlighted] { background:var(--hover); outline:none; }
</style>
