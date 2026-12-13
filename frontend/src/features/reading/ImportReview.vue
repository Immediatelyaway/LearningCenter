<script setup lang="ts">
import { computed, ref, watch, watchEffect } from 'vue'
import { DOMSerializer, Fragment } from '@tiptap/pm/model'
import { AlertCircle, CheckCircle2, ChevronLeft, ChevronRight } from 'lucide-vue-next'
import { readingSchema } from './editing'
import { blockText, type Suggestion } from './import/organize'
import { reviewedDoc, risky, riskyWarning, type ImportItem } from './import/review'
import { errorText } from '../../api/http'
import './reading.css'

const props=defineProps<{item:ImportItem}>()
const review=computed(()=>props.item.review)
const source=computed(()=>review.value?.original)
const changes=computed(()=>review.value?.suggestions || [])
const current=ref(0)
const scan=computed(()=>!review.value?props.item.pages?.[current.value]:undefined)
const image=ref('')
const failure=ref('')
const compare=ref(false)
const section=ref(0)
const proof=ref(false)
const zoom=ref(false)
const originalPage=ref(1)
const pageSizes=computed(()=>{
  const sizes=source.value?.pageBlocks
  if(!sizes || !review.value || compare.value || !changes.value.length)return sizes
  const accepted=new Set(review.value.accepted)
  const joined=new Set(changes.value.filter(c=>c.action==='join' && accepted.has(c.index)).map(c=>c.index))
  let index=0
  return sizes.map(size=>{
    let kept=size
    for(let i=0;i<size;i++)if(joined.has(index++))kept--
    return kept
  })
})
function showOriginal(){
  proof.value=!proof.value
  if(proof.value)originalPage.value=1
}
function goToPage(event:Event){
  const input=event.target as HTMLInputElement
  originalPage.value=Math.max(1,Math.min(pageSizes.value?.length||1,Math.trunc(input.valueAsNumber)||1))
  input.value=String(originalPage.value)
}
const paper=ref<HTMLElement>()
const content=computed(()=>review.value?(compare.value?review.value.original.doc:reviewedDoc(review.value)):undefined)
const pageSize=25
const pages=computed(()=>Math.ceil((content.value?.content?.length||1)/pageSize))
watch(pages,n=>{section.value=Math.min(section.value,Math.max(0,n-1))})
const serializer=DOMSerializer.fromSchema(readingSchema)
watchEffect(()=>{
  const root=paper.value
  if(!root || !content.value?.content)return
  const sizes=proof.value?pageSizes.value:undefined
  const offset=sizes?sizes.slice(0,originalPage.value-1).reduce((a,b)=>a+b,0):section.value*pageSize
  const count=sizes?sizes[originalPage.value-1]:pageSize
  const chunk=content.value.content.slice(offset,offset+count)
  const nodes=chunk.map(item=>readingSchema.nodeFromJSON(item))
  root.replaceChildren(serializer.serializeFragment(Fragment.fromArray(nodes)))
  if(!count)root.textContent='此页没有可单独显示的文字，请对照原页核对。'
  root.scrollTop=0
},{flush:'post'})
watch(()=>scan.value?.page || (proof.value && review.value?originalPage.value:0),async (n,_,cleanup)=>{
  zoom.value=false
  if(!n)return
  let canceled=false
  cleanup(()=>{canceled=true})
  image.value=''
  failure.value=''
  try{
    const {previewPage}=await import('./import/vision')
    const data=await previewPage(props.item.file,n)
    if(!canceled)image.value=data
  }catch(e){if(!canceled)failure.value=errorText(e)}
},{immediate:true})
function label(change:Suggestion){
  return change.action==='heading'?'设为 '+change.level+' 级标题':change.action==='join'?'接续上段':'恢复正文'
}
function excerpt(change:Suggestion){
  const row=source.value!.doc.content!
  const text=blockText(row[change.index])
  return change.action==='join'?blockText(row[change.index-1]).slice(-28)+' ↵ '+text.slice(0,52):text.slice(0,90)
}
function confirmScan(){
  if(!scan.value || !props.item.pages || !image.value)return
  scan.value.confirmed=true
  const next=props.item.pages.findIndex(p=>!p.confirmed)
  if(next>=0)current.value=next
}
</script>
<template>
  <section class="import-check">
    <div class="review-title">
      <strong :title="item.file.name">{{item.file.name}}</strong>
      <small v-if="scan && item.pages">已核对 {{item.pages.filter(p=>p.confirmed).length}} / {{item.pages.length}} 页</small>
      <span v-else-if="source && risky(source)" class="error-text"><AlertCircle :size="15"/>有内容需核对</span>
      <span v-else-if="item.pages"><CheckCircle2 :size="15"/>已完成逐页校对</span>
      <span v-else><CheckCircle2 :size="15"/>转换校验通过</span>
    </div>
    <template v-if="scan && item.pages">
      <p>对照原稿第 {{scan.page}} 页，可直接修正文稿。{{item.repair?'置空会保留这一页原有的文字。':'空白页确认后将略过。'}}</p>
      <div class="scan-check">
        <div><button v-if="image" class="original-image" :class="{zoom}" @click="zoom=!zoom" :aria-pressed="zoom" aria-label="缩放原页"><img :src="image" :alt="'原稿第 '+scan.page+' 页'"/></button><span v-else>{{failure || '正在载入原页…'}}</span></div>
        <textarea v-model="scan.text" aria-label="本页识别文字" @input="scan.confirmed=false" placeholder="本页没有识别到文字，可手动填写。"/>
      </div>
      <div class="switcher">
        <button class="icon-button" aria-label="上一原稿页" :disabled="!current" @click="current--"><ChevronLeft :size="16"/></button>
        {{current+1}} / {{item.pages.length}}
        <button class="icon-button" aria-label="下一原稿页" :disabled="current+1===item.pages.length" @click="current++"><ChevronRight :size="16"/></button>
        <button class="bare-link" :disabled="!image || scan.confirmed" @click="confirmScan">{{scan.confirmed?'本页已核对':scan.text.trim()?'确认本页':'确认空白页'}}</button>
      </div>
    </template>
    <template v-else-if="review && source">
      <div class="check-stats"><div v-for="c in source.checks" :key="c.label"><small>{{c.label}}</small><strong>{{c.value}}</strong></div></div>
      <p>对比提取文字与转换结果，忽略排版空白。请对照原稿核对版面、图片和公式。</p>
      <p v-for="check in source.checks.filter(c=>c.issue)" :key="check.label" class="error-text">{{check.issue}}</p>
      <p v-for="w in source.warnings" :key="w" :class="{'error-text':riskyWarning(w)}">{{w}}</p>
      <p v-if="review.message" class="error-text">{{review.message}}</p>
      <template v-if="changes.length">
        <div class="review-title"><strong>整理建议 · 已选 {{review.accepted.length}} / {{changes.length}}</strong>
          <button class="bare-link" @click="review.accepted=review.accepted.length?[]:changes.map(c=>c.index)">{{review.accepted.length?'全部取消':'全部采用'}}</button>
        </div>
        <div class="suggestions">
          <label v-for="change in changes" :key="change.index">
            <input type="checkbox" :value="change.index" v-model="review.accepted" />
            <div><b>{{label(change)}}</b> {{excerpt(change)}}<small>{{change.reason}}</small></div>
          </label>
        </div>
      </template>
      <p v-else-if="review.agent && !review.message">没有需要调整的段落，沿用本机解析结果。</p>
      <div class="review-title">
        <strong>{{compare?'解析原文':'导入预览'}}</strong>
        <button v-if="pageSizes?.length" class="bare-link" :aria-pressed="proof" @click="showOriginal">{{proof?'退出对照':'对照 PDF 原页'}}</button>
        <button v-if="changes.length" class="bare-link" @click="compare=!compare;section=0">{{compare?'查看整理效果':'查看解析原文'}}</button>
      </div>
      <div v-if="proof && pageSizes" class="switcher">
        <button class="icon-button" aria-label="上一原稿页" :disabled="originalPage<=1" @click="originalPage--"><ChevronLeft :size="16"/></button>
        第 <input type="number" min="1" :max="pageSizes.length" :value="originalPage" class="page-number" aria-label="原稿页码" @change="goToPage" @keydown.enter.prevent="goToPage"/> / {{pageSizes.length}} 页
        <button class="icon-button" aria-label="下一原稿页" :disabled="originalPage>=pageSizes.length" @click="originalPage++"><ChevronRight :size="16"/></button>
      </div>
      <div :class="{'scan-check':proof}">
        <div v-if="proof">
          <button v-if="image" class="original-image" :class="{zoom}" @click="zoom=!zoom" :aria-pressed="zoom" aria-label="缩放原页"><img :src="image" :alt="'原稿第 '+originalPage+' 页'"/></button>
          <span v-else>{{failure || '正在载入原页…'}}</span>
        </div>
        <article ref="paper" class="reading-prose check-paper" aria-label="文稿预览" @click.prevent />
      </div>
      <div v-if="!proof && pages>1" class="switcher">
        <button class="icon-button" aria-label="上一组" @click="section--" :disabled="section<=0"><ChevronLeft :size="16"/></button>
        第 {{section+1}} / {{pages}} 组
        <button class="icon-button" aria-label="下一组" @click="section++" :disabled="section+1>=pages"><ChevronRight :size="16"/></button>
      </div>
    </template>
  </section>
</template>
<style scoped>
.import-check{display:grid;gap:10px;min-width:0;grid-template-columns:minmax(0,1fr)}
.review-title,.review-title span,.switcher{display:flex;align-items:center;gap:7px}
.review-title{justify-content:space-between;flex-wrap:wrap}
.review-title strong{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.import-check p,.import-check small,.review-title span,.switcher{font-size:.85rem;color:var(--muted);line-height:1.55;overflow-wrap:anywhere}
.import-check .error-text{color:var(--danger)}
.check-stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(95px,1fr));gap:6px;padding:10px 12px;background:var(--soft);border-radius:9px}
.check-stats strong,.suggestions small{display:block}
.check-stats strong{font-size:.91rem;margin-top:3px}
.suggestions{max-height:19dvh;overflow:auto}
.suggestions label{display:flex;gap:10px;align-items:baseline;padding:7px 2px;cursor:pointer;font-size:.91rem;overflow-wrap:anywhere}
.suggestions label+label{border-top:1px solid var(--border)}
.suggestions b{color:var(--accent-ink);margin-right:5px}
.check-paper{--ui-font:inherit;--reading-size:16px;--reading-leading:1.72;--reading-font:Georgia,"Songti SC",serif;--ink:var(--text);--ink-secondary:var(--muted);--voice-wash:var(--hover);--line:var(--border);--reading-link:var(--accent-ink);background:var(--soft);border-radius:9px;max-height:35dvh;padding:15px 20px;overflow:auto;overflow-wrap:anywhere}
.check-paper :deep(> * + *){margin-top:.6em}
.switcher{justify-content:center}
.scan-check{display:grid;grid-template-columns:1fr 1fr;gap:10px;height:min(52dvh,525px)}
.scan-check>div{overflow:auto;border:1px solid var(--border);background:var(--soft)}
.original-image{width:100%;display:block;cursor:zoom-in;padding:0}
.original-image img{width:100%;max-width:none;display:block}
.original-image.zoom{width:190%;cursor:zoom-out}
.scan-check .check-paper{max-height:none;min-width:0}
.switcher .page-number{width:64px;min-height:28px;text-align:center;padding:2px 4px}
:global(.dialog-card.wide:has(.import-check .scan-check)){width:min(1120px,calc(100vw - 32px))}
.scan-check textarea{min-width:0;resize:none;line-height:1.65;font-size:.97rem}
@media(max-width:620px){.scan-check{grid-template-columns:100%;grid-template-rows:1fr 1fr}}
</style>
