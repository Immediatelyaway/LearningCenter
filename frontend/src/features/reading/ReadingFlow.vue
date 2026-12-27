<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ChevronDown, ChevronLeft, ChevronRight } from 'lucide-vue-next'
import { passageFor, renderSource, wordAt, type PageBlock } from './passages'
import TranslatedBlock from './TranslatedBlock'
import { chapterAction } from './chapters'
import type { Passage, PlacedSelectionTranslation, ReadingNote, Translation, TranslationMode } from './tools/types'

const props=defineProps<{
  rows:PageBlock[];notes:ReadingNote[];translations:Translation[];selectedTranslations:PlacedSelectionTranslation[];translationMode:TranslationMode
  branches:ReadonlySet<number>;collapsedChapters:ReadonlySet<number>
  layout:'scroll'|'single'|'spread';initialPos:number;spoken?:number;typography:string
}>()
const emit=defineEmits<{
  select:[passage:Passage|null,rect?:DOMRect];position:[pos:number];lookup:[passage:Passage];note:[id:string];formula:[pos:number,latex:string]
  toggleChapter:[pos:number]
}>()
const stage=ref<HTMLElement>()
const windowEl=ref<HTMLElement>()
const paper=ref<HTMLElement>()
const page=ref(1)
const count=ref(1)
const width=ref(0)
const paged=computed(()=>props.layout!=='scroll')
const spread=computed(()=>props.layout==='spread' && width.value>=660)
const perView=computed(()=>spread.value?2:1)
// Use a full line for each language if a column would be too narrow to read.
const parallel=computed(()=>props.translationMode==='parallel' && width.value/perView.value>=560)
const step=ref(0)
const where=ref(props.initialPos)
const labels=computed(()=>spread.value && page.value<count.value?page.value+' – '+(page.value+1):String(page.value))
const translationIndex=computed(()=>new Map(props.translations.filter(item=>!item.selection).map(item=>[item.pos,item])))
const selectionIndex=computed(()=>{
  const placed=new Map<number,PlacedSelectionTranslation[]>()
  if(props.translationMode==='off')return placed
  for(const item of props.selectedTranslations){
    const list=placed.get(item.endPos)
    if(list)list.push(item)
    else placed.set(item.endPos,[item])
  }
  return placed
})
function translated(row:PageBlock){
  const cached=translationIndex.value.get(row.pos)
  return props.translationMode!=='off' && cached?.source===row.text?cached.text:''
}
const sections=new Map<number,HTMLElement>()
const seen=new Set<number>()
let observer:IntersectionObserver|undefined, resize:ResizeObserver|undefined
let measuring=0,tracking=0,mouseX=0,mouseY=0
let mounted=false
function bind(el:unknown,pos:number){
  if(el instanceof HTMLElement)sections.set(pos,el)
  else {
    const previous=sections.get(pos)
    if(previous)observer?.unobserve(previous)
    sections.delete(pos)
    seen.delete(pos)
  }
}
const byPosition=computed(()=>new Map(props.rows.map(row=>[row.pos,row])))
function paint(pos:number,force=false){
  const block=byPosition.value.get(pos)
  const el=sections.get(pos)
  const slot=el?.firstElementChild as HTMLElement|null
  if(!block || !slot || (seen.has(pos) && !force))return
  slot.replaceChildren(renderSource(block,props.notes))
  slot.style.minHeight=''
  seen.add(pos)
  if(el) observer?.unobserve(el)
}
function prepare(){
  observer?.disconnect()
  if(!mounted) return
  if(!paged.value && 'IntersectionObserver' in window){
    observer=new IntersectionObserver(entries=>{
      for(const entry of entries)if(entry.isIntersecting) paint(Number((entry.target as HTMLElement).dataset.pos))
    },{root:stage.value,rootMargin:'900px 0px'})
  } else observer=undefined
  for(const [pos,el] of sections){
    if(!observer || seen.size<12 || pos===where.value)paint(pos)
    else if(!seen.has(pos)){
      const row=byPosition.value.get(pos)
      const slot=el.firstElementChild as HTMLElement
      slot.style.minHeight=(row?.level?3:Math.min(120,Math.ceil((row?.text.length||1)/65)*1.85))+'em'
      observer.observe(el)
    }
  }
}
function position(pos:number){
  where.value=pos
  emit('position',pos)
}
const progress=ref(0)
const scrollable=ref(false)
function seek(event:Event){
  const el=stage.value
  if(el)el.scrollTop=(el.scrollHeight-el.clientHeight)*(event.target as HTMLInputElement).valueAsNumber/100
}
function track(){
  cancelAnimationFrame(tracking)
  tracking=requestAnimationFrame(()=>{
    if(!windowEl.value || !paper.value || !stage.value)return
    const box=(paged.value?windowEl.value:stage.value).getBoundingClientRect()
    if(!paged.value){
      const range=stage.value.scrollHeight-stage.value.clientHeight
      scrollable.value=range>1
      progress.value=range>0?Math.max(0,Math.min(100,Math.round(100*stage.value.scrollTop/range))):0
      let low=0,high=props.rows.length-1
      while(low<high){
        const mid=(low+high)>>1
        if((sections.get(props.rows[mid].pos)?.getBoundingClientRect().bottom || 0)<box.top+12)low=mid+1
        else high=mid
      }
      position(props.rows[low]?.pos||0)
    }else {
      const el=document.elementFromPoint(box.left+8,box.top+12)?.closest<HTMLElement>('[data-pos]')
      if(el && paper.value.contains(el))return position(Number(el.dataset.pos))
      for(const {pos} of props.rows){
        const block=sections.get(pos)
        if(!block)continue
        const r=block.getBoundingClientRect()
        if(r.right>box.left+1 && r.left<box.right-1){position(pos);break}
      }
    }
  })
}
function closePop(){emit('select',null);window.getSelection()?.removeAllRanges()}
function turn(target:number){
  closePop()
  page.value=Math.max(1,Math.min(count.value,Math.round(target)||1))
  if(spread.value && page.value%2===0)page.value--
  void nextTick(track)
}
function jump(pos:number,quote?:string,from?:number,translationKey?:string,layoutChanged=false){
  if(layoutChanged){cancelAnimationFrame(measuring);recalculate()}
  const closest=byPosition.value.has(pos)?pos:props.rows.filter(row=>row.pos<=pos).at(-1)?.pos || 0
  const box=sections.get(closest)
  if(!box || !stage.value || !windowEl.value)return
  paint(closest)
  let target:HTMLElement=box
  if(translationKey){
    target=Array.from(box.querySelectorAll<HTMLElement>('[data-translation-id]')).find(el=>el.dataset.translationId===translationKey) || box
  }else if(quote || from!=null){
    const spans=Array.from(box.querySelectorAll<HTMLElement>('[data-char]'))
    target=spans.find(el=>from!=null && Number(el.dataset.char)<=from && Number(el.dataset.char)+(el.textContent?.length||0)>from)
      || spans.find(el=>quote && el.textContent?.includes(quote)) || box
  }
  if(paged.value){
    const left=target.getClientRects()[0]?.left
    if(left!=null && step.value>0){
      const number=Math.floor((left-windowEl.value.getBoundingClientRect().left+1)/step.value)+page.value
      page.value=Math.min(count.value,Math.max(1,spread.value && number%2===0?number-1:number))
    }
  } else {
    stage.value.scrollTop+=target.getBoundingClientRect().top-stage.value.getBoundingClientRect().top-30
  }
  position(closest)
  if(translationKey && target!==box)target.focus({preventScroll:true})
  if(quote || translationKey) target.animate?.([{backgroundColor:'rgba(223,179,69,.32)'},{backgroundColor:'transparent'}],{duration:1400})
}
function recalculate(){
  if(!paper.value||!windowEl.value||!stage.value)return
  if(paged.value){
    stage.value.scrollTop=0
    const gap=parseFloat(getComputedStyle(paper.value).columnGap)||0
    step.value=(paper.value.getBoundingClientRect().width+gap)/perView.value
    const end=paper.value.lastElementChild?.getClientRects()
    const last=end?.length?end[end.length-1]:undefined
    const used=last?last.left-paper.value.getBoundingClientRect().left:0
    // WebKit can report a fragment's unshifted left edge in multi-column layout.
    // scrollWidth includes at least the full spread, even when only page one has content.
    const overflow=paper.value.scrollWidth>paper.value.clientWidth+1
    const columns=overflow?Math.round((paper.value.scrollWidth+gap)/step.value):0
    count.value=step.value>0?Math.max(1,columns,Math.round(used/step.value)+1):1
    page.value=Math.min(count.value,page.value)
  }else {step.value=0;page.value=1}
}
function measure(restore=false){
  cancelAnimationFrame(measuring)
  const applyMeasurement=()=>{
    recalculate()
    if(!paged.value)track()
    if(restore)void nextTick(()=>jump(where.value))
  }
  // WebKit suspends animation frames while a desktop window is in the background.
  if(document.hidden)applyMeasurement()
  else measuring=requestAnimationFrame(applyMeasurement)
}
function updateSize(){
  width.value=stage.value?.clientWidth || 0
  void nextTick(()=>measure(true))
}
function key(e:KeyboardEvent){
  if(!paged.value || e.altKey || e.metaKey || e.ctrlKey || e.shiftKey || e.defaultPrevented || document.querySelector('[role="dialog"]') ||
    (e.target instanceof Element && e.target.closest('input,select,textarea,[contenteditable],.reader-aside')))return
  if(['ArrowRight','PageDown','ArrowLeft','PageUp','Home','End'].includes(e.key)){
    e.preventDefault()
    const back=['ArrowLeft','PageUp'].includes(e.key)
    turn(e.key==='Home'?1:e.key==='End'?count.value:page.value+(back?-1:1)*perView.value)
  }
}
function inspect(range?:Range){
  const current=window.getSelection()
  const found=range || (current?.rangeCount?current.getRangeAt(0):null)
  const selected=found && paper.value?passageFor(found,paper.value):null
  emit('select',selected,selected?found?.getBoundingClientRect():undefined)
  return selected
}
function up(e:PointerEvent){
  const el=e.target as HTMLElement
  if(!paper.value || e.button!==0)return
  const dx=e.clientX-mouseX
  if(e.pointerType==='touch' && paged.value && Math.abs(dx)>60 && Math.abs(dx)>Math.abs(e.clientY-mouseY)*1.4 && window.getSelection()?.isCollapsed){
    turn(page.value+(dx<0?1:-1)*perView.value)
    return
  }
  if(el.closest('a,button'))return
  const block=el.closest<HTMLElement>('[data-pos]')
  const math=el.closest<HTMLElement>('[data-latex]')
  if(math && block){
    const row=byPosition.value.get(Number(block.dataset.pos))
    const at=Array.from(block.querySelectorAll('[data-latex]')).indexOf(math)
    let idx=-1
    row?.node.descendants((n,p)=>{if(n.type.name==='formula' && ++idx===at)emit('formula',row.pos+1+p,n.attrs.latex)})
    return
  }
  const annotation=el.closest<HTMLElement>('[data-annotation]')?.dataset.annotation
  if(annotation && window.getSelection()?.isCollapsed){emit('note',annotation);return}
  if(inspect())return
  if(Math.abs(dx)+Math.abs(e.clientY-mouseY)>6)return
  const range=wordAt(e.clientX,e.clientY,paper.value)
  if(range){
    const word=inspect(range)
    if(word) emit('lookup',word)
  }
}
function restore(){
  prepare()
  measure(true)
}
watch(()=>props.rows,(rows,old)=>{
  const before=new Map(old.map(b=>[b.pos,b.node]))
  for(const row of rows) if(seen.has(row.pos) && before.get(row.pos)!==row.node)paint(row.pos,true)
  prepare()
  if(paged.value || !byPosition.value.has(where.value))measure(true)
  else track()
},{flush:'post'})
watch(()=>props.layout,restore,{flush:'post'})
watch([()=>props.typography,()=>props.translations,()=>props.translationMode],()=>measure(true),{flush:'post'})
watch(()=>props.notes,()=>{for(const pos of seen) paint(pos,true);measure()},{flush:'post'})
function selectEnd(){if(window.getSelection()?.isCollapsed===false)inspect()}
onMounted(()=>{
  mounted=true
  if (stage.value){resize=new ResizeObserver(updateSize);resize.observe(stage.value)}
  updateSize()
  prepare()
  window.addEventListener('keydown',key)
  document.addEventListener('selectionchange',selectEnd)
  void document.fonts.ready.then(()=>{if(mounted)measure(true)})
})
onUnmounted(()=>{
  mounted=false
  observer?.disconnect();resize?.disconnect()
  cancelAnimationFrame(measuring);cancelAnimationFrame(tracking)
  window.removeEventListener('keydown',key)
  document.removeEventListener('selectionchange',selectEnd)
})
function editingAnchor(){
  const stageBox=stage.value?.getBoundingClientRect()
  if(!stageBox)return
  for(const [pos,element] of sections){
    const rect=Array.from(element.getClientRects()).find(r=>r.bottom>stageBox.top+12 && r.top<stageBox.bottom && r.right>stageBox.left+8 && r.left<stageBox.right-8)
    if(rect)return {pos,offset:paged.value?0:Math.min(0,rect.top-stageBox.top)}
  }
}
defineExpose({jump,editingAnchor})
</script>

<template>
  <div class="reading-flow">
    <div ref="stage" class="reading-stage" :class="{paged,spread,parallel}" @scroll.passive="!paged && track()">
      <div class="paper-window" ref="windowEl">
        <article ref="paper" class="reading-prose" aria-label="文档正文"
          :style="{transform:paged?'translateX(-'+((page-1)*step)+'px)':'none'}"
          @pointerdown="mouseX=$event.clientX;mouseY=$event.clientY" @pointerup="up"
          @load.capture="paged?measure():track()" @keyup="inspect()">
          <section v-for="row in rows" :key="row.pos" :ref="el=>bind(el,row.pos)" :data-pos="row.pos"
            :class="{'read-heading':row.level,reading:true,
              'read-center':!row.level && row.node.attrs.textAlign==='center',
              'read-figure':row.node.firstChild?.type.name==='image',
              'read-caption':!row.level && /^(?:fig(?:ure)?\.?\s*|图\s*)\d+/i.test(row.text),
              'is-speaking':spoken===row.pos,paired:!!translated(row) || selectionIndex.has(row.pos)}">
            <div class="source-block" />
            <div v-if="translated(row) || selectionIndex.has(row.pos)" class="translation-block">
              <TranslatedBlock v-if="translated(row)" :node="row.node" :text="translated(row)"/>
              <div v-for="item in selectionIndex.get(row.pos)" :key="item.selection.id" class="selection-translation"
                :data-translation-id="item.selection.id" tabindex="-1" role="group" aria-label="选段译文">
                <span>选段译文</span>
                <p dir="auto">{{ item.text }}</p>
              </div>
            </div>
            <button v-if="branches.has(row.pos)" type="button" class="heading-fold"
              :aria-label="chapterAction(row.text,collapsedChapters.has(row.pos))" :title="chapterAction(row.text,collapsedChapters.has(row.pos))"
              :aria-expanded="!collapsedChapters.has(row.pos)" @click="emit('toggleChapter',row.pos)">
              <component :is="collapsedChapters.has(row.pos) ? ChevronRight : ChevronDown" :size="16"/>
            </button>
          </section>
        </article>
      </div>
    </div>
    <nav class="reading-pages" v-if="paged" aria-label="文档翻页">
      <button class="icon-button" aria-label="上一页" :disabled="page<=1" @click="turn(page-perView)"><ChevronLeft :size="17"/></button>
      <label><input type="number" min="1" :max="count" :value="page" aria-label="跳转页码" @change="turn(Number(($event.target as HTMLInputElement).value));($event.target as HTMLInputElement).value=String(page)" @keydown.enter="($event.target as HTMLInputElement).blur()"/>
        <span v-if="spread && page<count">– {{page+1}}</span> / {{count}} 页</label>
      <button class="icon-button" aria-label="下一页" :disabled="page+perView>count" @click="turn(page+perView)"><ChevronRight :size="17"/></button>
      <span class="sr-only" aria-live="polite">第 {{labels}} 页</span>
    </nav>
    <label v-else class="reader-progress" :class="{idle:!scrollable}">
      <input :style="{'--filled':progress+'%'}" aria-label="阅读进度" type="range" min="0" max="100" :value="progress" :disabled="!scrollable" @input="seek">
      <span>{{progress}}%</span>
    </label>
  </div>
</template>
<style scoped>
.reader-progress{display:flex;align-items:center;gap:12px;padding:0 4%;color:var(--ink-secondary);font-size:12px;font-variant-numeric:tabular-nums}
.reader-progress.idle{visibility:hidden}
.reader-progress input[type=range]{flex:1;height:24px;min-height:0;min-width:0;padding:0;accent-color:var(--ink-secondary);cursor:pointer;background:transparent;border:0}
.reader-progress input[type=range]{appearance:none}
.reader-progress input::-webkit-slider-runnable-track{height:3px;border-radius:4px;background:linear-gradient(to right,var(--ink-secondary) var(--filled),var(--line) var(--filled))}
.reader-progress input::-webkit-slider-thumb{appearance:none;height:10px;width:10px;border-radius:50%;margin-top:-3.5px;background:var(--ink-secondary)}
.reader-progress input::-moz-range-track{height:3px;background:var(--line)}
.reader-progress input::-moz-range-progress{height:3px;background:var(--ink-secondary)}
.reader-progress span{min-width:4ch;text-align:right}
.reading-flow{display:flex;flex-direction:column;min-height:0;flex:1}
.reading-stage{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain;position:relative;padding:clamp(20px,4vh,52px) clamp(28px,4vw,72px);scroll-padding:32px}
.paper-window{max-width:var(--measure,780px);margin:auto}
.parallel .paper-window{max-width:1250px}
.reading-stage:not(.paged) .paper-window{padding-bottom:18vh}
.paged{overflow:hidden;display:flex;align-items:stretch;touch-action:pan-y pinch-zoom}
.paged .paper-window{width:100%;height:100%;margin:0 auto;clip-path:inset(0 0 0 -27px);min-width:0;min-height:0}
.paged .reading-prose{height:100%;column-count:1;column-gap:clamp(54px,5vw,88px);column-fill:auto}
.spread .paper-window{max-width:1650px;position:relative}
.spread .paper-window::after{content:'';position:absolute;top:0;bottom:0;left:50%;width:1px;background:var(--line);pointer-events:none}
.spread .reading-prose{column-count:2}
.reading{padding-bottom:.9em;overflow-wrap:anywhere;position:relative}
.read-heading{break-after:avoid;padding-top:.6em;padding-bottom:.45em}
.read-heading:first-child{padding-top:0}
.source-block{min-width:0}
.read-center:has(+ .read-center){padding-bottom:.22em}
.read-figure{padding-bottom:.32em;break-after:avoid}
.read-figure + .read-caption .source-block{font-size:.93em;line-height:1.55}
.heading-fold{display:grid;place-items:center;position:absolute;inset-inline-start:-25px;top:.8em;width:25px;height:24px;border-radius:5px;color:var(--ink-secondary);opacity:0;pointer-events:none}
.read-heading:first-child .heading-fold{top:.2em}
.read-heading:hover .heading-fold,.heading-fold:focus-visible,.heading-fold[aria-expanded=false]{opacity:1;pointer-events:auto}
.heading-fold:hover,.heading-fold:focus-visible{color:var(--ink);background:var(--voice-wash)}
@media(hover:none){.heading-fold{opacity:1;pointer-events:auto}}
.translation-block{color:color-mix(in srgb,var(--ink) 78%,var(--sheet));white-space:pre-wrap;font:inherit;letter-spacing:inherit;padding-top:.35em;min-width:0}
.translation-block :deep(.reading-formula){cursor:default}
.selection-translation{border-inline-start:2px solid var(--line);padding-inline-start:.8em;margin:.25em 0}
.selection-translation span{display:block;font-size:.75em;font-weight:700;margin-bottom:.2em}
.selection-translation:focus-visible{outline:2px solid var(--reading-link);outline-offset:2px}
.parallel .paired{display:grid;gap:clamp(16px,2.5vw,42px);grid-template-columns:minmax(0,1fr) minmax(0,1fr)}
.parallel .translation-block{border-left:1px solid var(--line);padding-top:0;padding-left:1.15em}
.parallel .selection-translation{border:0;padding:0}
@media(prefers-reduced-motion:no-preference){
  .heading-fold{transition:opacity 120ms ease,background-color 120ms ease}
  .reader-progress,.reading-pages{animation:page-tools-in 140ms ease-out}
  @keyframes page-tools-in{from{opacity:0}}
}
.is-speaking{background:var(--voice-wash);border-radius:4px;box-shadow:0 0 0 4px var(--voice-wash)}
.reading-pages{display:flex;align-items:center;justify-content:center;gap:14px;flex:none;padding:5px 0 9px;border-top:1px solid var(--line);color:var(--ink-secondary);font-size:.89rem;font-variant-numeric:tabular-nums}
.reading-pages .icon-button{color:inherit}
.reading-pages label{display:flex;align-items:center;gap:6px}
.reading-flow .reading-pages input[type=number]{appearance:textfield;text-align:center;color:inherit;min-height:27px;height:27px;padding:2px 0;border-radius:6px;width:46px;background:transparent;border:1px solid var(--line)}
.reading-pages input::-webkit-inner-spin-button,.reading-pages input::-webkit-outer-spin-button{appearance:none}
</style>
