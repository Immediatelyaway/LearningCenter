<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { api, ApiError, errorText, query, resetCsrf } from '../api/http'
import { Users, ScrollText, Megaphone, LogOut, Search, ShieldCheck, ChevronLeft, ChevronRight } from 'lucide-vue-next'

type User = { id:string; username:string; email:string; nickname:string; role:string; status:string; epoch:number }
type Notice = { id:number; version:string; message:string; created:string; withdrawn:boolean }
type Audit = { id:number; actor:string; action:string; target:number; detail:string; created:string }
const tabs = [{name:'账号管理',icon:Users},{name:'版本公告',icon:Megaphone},{name:'操作审计',icon:ScrollText}]
const actions:Record<string,string> = {LOGIN:'登录',ROLE:'修改角色',STATUS:'修改状态',PUBLISH:'发布公告',WITHDRAW:'撤回公告',BOOTSTRAP:'首次授权'}
const identifier=ref(''), password=ref(''), actor=ref(''), error=ref(''), busy=ref(false)
const users=ref<User[]>([]), notices=ref<Notice[]>([]), audit=ref<Audit[]>([])
const tab=ref(0), page=ref(0), more=ref(false), search=ref(''), version=ref(''), message=ref('')
const time=(stamp:string)=>new Date(stamp).toLocaleString('zh-CN')
function clearSession(){
  actor.value=''; users.value=[]; notices.value=[]; audit.value=[]; search.value=''
  version.value=''; message.value=''; identifier.value=''; password.value=''; resetCsrf()
}
async function run(work:()=>Promise<void>,initial=false){
  if (busy.value) return
  busy.value=true; error.value=''
  try { await work() }
  catch(e){
    const unauthorized=e instanceof ApiError && [401,403].includes(e.status)
    if(unauthorized) clearSession()
    if(!initial || !unauthorized) error.value=errorText(e)
  } finally { busy.value=false }
}
async function load(next=tab.value,offset=0){
  if(next===0){
    const data=await api<{actor:string;users:User[];more:boolean}>('/admin/accounts'+query({q:search.value,page:offset}))
    actor.value=data.actor; users.value=data.users; more.value=data.more
  }else if(next===1){
    notices.value=await api<Notice[]>('/admin/notices'); more.value=false
  }else{
    audit.value=await api<Audit[]>('/admin/audit'+query({page:offset})); more.value=audit.value.length===25
  }
  page.value=offset; tab.value=next
}
onMounted(()=>run(()=>load(0),true))
function login(){
  run(async()=>{
    try { await api('/auth/admin-login',{method:'POST',body:{identifier:identifier.value,password:password.value}}) }
    finally { password.value='' }
    resetCsrf(); await load(0)
  })
}
function logout(){
  run(async()=>{ await api('/auth/logout',{method:'POST'}); clearSession() })
}
function change(user:User,field:'role'|'status'){
  const value=field==='role' ? (user.role==='SUPER_ADMIN'?'USER':'SUPER_ADMIN') : (user.status==='ACTIVE'?'DISABLED':'ACTIVE')
  const label={USER:'改为普通用户',SUPER_ADMIN:'授予超级管理员权限',ACTIVE:'启用账号',DISABLED:'停用账号'}[value]
  if(!confirm(user.email+'\n确认'+label+'？该账号的现有会话将失效。')) return
  run(async()=>{
    await api('/admin/accounts/'+user.id,{method:'PATCH',body:{field,value,epoch:user.epoch}})
    await load(0,page.value)
  })
}
function publish(){
  if(!confirm('向所有客户端发布 '+version.value+' 版本公告？')) return
  run(async()=>{
    await api('/admin/notices',{method:'POST',body:{version:version.value,message:message.value}})
    version.value=message.value=''; await load(1)
  })
}
function withdraw(n:Notice){
  if(confirm('确认撤回 '+n.version+' 公告？')) run(async()=>{await api('/admin/notices/'+n.id,{method:'DELETE'}); await load(1)})
}
</script>

<template>
<header><img src="/mark.svg" width="32" alt=""><strong>映语</strong><span>管理控制台</span>
<button v-if="actor" :disabled="busy" @click="logout"><LogOut/>退出登录</button></header>
<main :aria-busy="busy">
<p v-if="error" role="alert">{{error}}</p>
<form v-if="!actor" class="login card" @submit.prevent="login">
  <ShieldCheck :size="32"/><h1>超级管理员登录</h1>
  <label>用户名或邮箱<input v-model.trim="identifier" autocomplete="username" required></label>
  <label>密码<input v-model="password" type="password" autocomplete="current-password" required></label>
  <button class="primary" :disabled="busy">登录控制台</button>
</form>
<template v-else>
<nav><button v-for="(item,i) in tabs" :key="i" :disabled="busy" :aria-pressed="tab===i" @click="run(()=>load(i))">
<component :is="item.icon"/>{{item.name}}</button></nav>
<section class="card">
<h1>{{tabs[tab].name}}</h1>
<template v-if="tab===0">
<form class="row" @submit.prevent="run(()=>load(0))"><input v-model.trim="search" placeholder="搜索用户名、昵称或邮箱" type="search" aria-label="搜索账号"><button :disabled="busy"><Search/>搜索</button></form>
<article v-for="u in users" :key="u.id">
<div><strong>{{u.nickname}} {{actor===u.id?'（当前账号）':''}}</strong><small>{{u.username}} · {{u.email}}</small></div>
<span>{{u.role==='SUPER_ADMIN'?'超级管理员':'普通用户'}}</span><span :class="{danger:u.status!=='ACTIVE'}">{{u.status==='ACTIVE'?'正常':'已停用'}}</span>
<div class="row" v-if="actor!==u.id">
<button :disabled="busy" @click="change(u,'role')">{{u.role==='SUPER_ADMIN'?'收回管理权限':'设为超级管理员'}}</button>
<button :disabled="busy" :class="{danger:u.status==='ACTIVE'}" @click="change(u,'status')">{{u.status==='ACTIVE'?'停用':'启用'}}</button>
</div></article>
<p v-if="!users.length">未找到账号</p>
</template>
<template v-else-if="tab===1">
<form @submit.prevent="publish">
<label>版本号<input v-model.trim="version" pattern="[0-9][0-9A-Za-z.\+\-]{0,31}" required placeholder="例如 0.5.0"></label>
<label>公告内容<textarea v-model.trim="message" rows="4" maxlength="1200" required></textarea></label>
<button class="primary" :disabled="busy">发布公告</button></form>
<article v-for="n in notices" :key="n.id"><div><strong>{{n.version}}</strong><small>{{time(n.created)}}</small><p>{{n.message}}</p></div>
<span v-if="n.withdrawn">已撤回</span><button v-else :disabled="busy" @click="withdraw(n)">撤回</button></article>
</template>
<template v-else><article v-for="a in audit" :key="a.id"><div><strong>{{actions[a.action] || a.action}} · #{{a.target}}</strong><small>{{a.actor || '系统'}} · {{time(a.created)}}</small></div>{{a.detail}}</article>
<p v-if="!audit.length">暂无记录</p></template>
<footer v-if="more || page"><button :disabled="busy||!page" @click="run(()=>load(tab,page-1))"><ChevronLeft/>上一页</button>{{page+1}}<button :disabled="busy||!more" @click="run(()=>load(tab,page+1))">下一页<ChevronRight/></button></footer>
</section></template>
</main>
</template>

<style>
*{box-sizing:border-box}body{margin:0;font:16px/1.5 system-ui;color:#202636;background:#f5f6fa}
header,nav,footer,article,.row,button{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
header{background:white;padding:16px 5%;border-bottom:1px solid #e6e8ef}header span,small{color:#616980}
header button{margin-left:auto}main{width:min(1080px,94%);margin:32px auto}
.card{background:white;border:1px solid #e2e5ee;border-radius:16px;padding:clamp(16px,3vw,34px)}
.login{max-width:410px;margin:10vh auto}.login button{width:100%;justify-content:center}
h1{font-size:22px;margin:0 0 20px}label,small{display:block}
label,nav,form{margin-bottom:20px}input,textarea,button{font:inherit;padding:9px 13px;border-radius:9px;background:white;border:1px solid #d9ddea;color:inherit}
input,textarea{min-width:0;width:100%;margin-top:6px}.row input{flex:1;margin:0}
button{font-size:14px;cursor:pointer;gap:6px}button svg{width:17px;height:17px}
button:hover{border-color:#5753cc}button[aria-pressed=true],.primary{background:#292943;color:white}button:disabled{opacity:.5}
article{padding:18px 0;border-top:1px solid #ecedf3;font-size:14px;gap:16px}article>div:first-child{flex:1;min-width:min(220px,100%);overflow-wrap:anywhere}
small{font-size:13px}p{white-space:pre-wrap}.danger,[role=alert]{color:#b01c32}footer{justify-content:end}
@media(max-width:540px){nav{gap:4px}nav button{padding:9px 7px}nav svg{display:none}main{margin-top:16px}}
</style>
