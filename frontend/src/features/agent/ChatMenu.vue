<script setup lang="ts">
import { Star, Trash2, Pencil, MessageSquare } from 'lucide-vue-next'
import { useRouter } from 'vue-router'
import { chatPage, type AgentChat } from './agentChat'
import ActionMenu from '../../components/ActionMenu.vue'

defineProps<{chat:AgentChat}>()
const emit=defineEmits<{action:[chat:AgentChat,kind:'open'|'edit'|'favorite'|'delete']}>()
const router=useRouter()
</script>
<template>
  <ActionMenu :label="chat.title" :href="router.resolve(chatPage(chat.id)).href" :actions="[
    {label:'打开聊天',icon:MessageSquare,run:()=>emit('action',chat,'open')},
    {label:chat.favorited?'取消收藏':'收藏聊天',icon:Star,run:()=>emit('action',chat,'favorite')},
    {label:'重命名',icon:Pencil,run:()=>emit('action',chat,'edit'),disabled:chat.busy},
    {label:'永久删除聊天',icon:Trash2,run:()=>emit('action',chat,'delete'),disabled:chat.busy,danger:true},
  ]"><slot/></ActionMenu>
</template>
