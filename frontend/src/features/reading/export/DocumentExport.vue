<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { Check, Download, FileCode2, FileText, FileType2, Pilcrow } from 'lucide-vue-next'
import UiDialog from '../../../components/UiDialog.vue'
import UiButton from '../../../components/UiButton.vue'
import UiSelect from '../../../components/UiSelect.vue'
import { fileName, manuscript, type Options, type Source } from './content'
import { textFile } from './text'

const props=defineProps<{source:Source;selected:boolean;dirty:boolean;returnFocus?:HTMLElement}>()
const emit=defineEmits<{close:[]}>()
const formats=[
  {key:'pdf',name:'PDF',icon:FileText,mime:'application/pdf',hint:'适合阅读与打印，自动分页。公式以 LaTeX 源码显示。'},
  {key:'docx',name:'Word',icon:FileType2,mime:'application/vnd.openxmlformats-officedocument.wordprocessingml.document',hint:'保留可编辑的标题、列表、链接、表格和图片。公式以 LaTeX 源码显示。'},
  {key:'md',name:'Markdown',icon:FileCode2,mime:'text/markdown;charset=utf-8',hint:'保留标题、列表、代码和公式。图片嵌入文件，显示效果取决于阅读器。'},
  {key:'txt',name:'纯文本',icon:Pilcrow,mime:'text/plain;charset=utf-8',hint:'只保留文字，图片转为说明，表格以制表符分隔。'},
] as const
const format=ref<typeof formats[number]>(formats[0])
const options=reactive<Options>({scope:props.selected?'selection':'full',title:!props.selected,notes:false,words:false,translations:false,paper:'a4',size:12})
const filename=ref(props.source.title.replace(/\.(docx|pdf|md|markdown|txt)$/i,'')+(props.selected?' 选段':''))
const busy=ref(false),error=ref(''),status=ref('')
const print=computed(()=>['docx','pdf'].includes(format.value.key))
const extras=computed(()=>[
  {key:'translations',label:'译文',count:props.source.translations.length},
  {key:'notes',label:'批注',count:props.source.notes.length},
  {key:'words',label:'词汇表',count:props.source.words.length},
] as const)
let controller:AbortController|undefined
onBeforeUnmount(()=>controller?.abort())

async function download(){
  if(busy.value)return
  const {key,mime,name}=format.value
  const signal=(controller=new AbortController()).signal
  error.value=''
  status.value='正在生成 '+name+'…'
  busy.value=true
  try{
    const book=manuscript(props.source,options)
    let data:BlobPart
    if(key==='pdf'){
      const {createPdf}=await import('./pdf')
      data=new Uint8Array(await createPdf(book,signal,n=>{status.value='正在生成第 '+n+' 页…'}))
    }else if(key==='docx'){
      const {wordFile}=await import('./word')
      data=new Uint8Array(await wordFile(book,signal))
    }else data=textFile(book,key==='md')
    signal.throwIfAborted()
    const link=document.createElement('a')
    link.href=URL.createObjectURL(new Blob([data],{type:mime}))
    link.download=fileName(filename.value,key)
    document.body.appendChild(link)
    try{link.click()}finally{link.remove();setTimeout(()=>URL.revokeObjectURL(link.href),60000)}
    emit('close')
  }catch(e){
    if(!signal.aborted)error.value=e instanceof Error?e.message:'导出失败，请重试。'
  }finally{busy.value=false;status.value=''}
}
</script>

<template>
  <UiDialog :model-value="true" title="导出文档" wide :busy="busy" :return-focus="returnFocus" @update:model-value="!$event && emit('close')">
    <fieldset class="export-fields" :disabled="busy">
      <div class="formats" aria-label="导出格式">
        <button v-for="item in formats" :key="item.key" :aria-pressed="format.key===item.key" @click="format=item;error=''">
          <component :is="item.icon" :size="21"/>{{item.name}}<Check v-if="format.key===item.key" class="tick" :size="15"/>
        </button>
      </div>
      <small>{{format.hint}}</small>
      <label class="filename">文件名<span><input v-model="filename" maxlength="100" aria-label="导出文件名" />.{{format.key}}</span></label>
      <div v-if="source.selection" class="options">
        <label><input v-model="options.scope" type="radio" value="full" />全文</label>
        <label><input v-model="options.scope" type="radio" value="selection" />仅选中内容</label>
      </div>
      <p v-if="options.scope==='selection'" class="excerpt">{{source.selection?.text}}</p>
      <div class="options">
        <label><input type="checkbox" v-model="options.title" />文档标题</label>
        <template v-if="options.scope==='full'">
          <label v-for="extra in extras" :key="extra.key" :class="{empty:!extra.count}">
            <input type="checkbox" v-model="options[extra.key]" :disabled="!extra.count" />{{extra.label}} ({{extra.count}})
          </label>
        </template>
      </div>
      <small v-if="options.scope==='full' && options.translations">仅导出与当前原文匹配的译文，置于对应段落下方。</small>
      <div v-if="print" class="paper">
        <label>纸张<UiSelect v-model="options.paper" aria-label="纸张大小"><option value="a4">A4</option><option value="letter">Letter</option></UiSelect></label>
        <label>正文字号<UiSelect v-model="options.size" aria-label="导出正文字号"><option v-for="n in [10,11,12,14,16]" :key="n" :value="n">{{n}} pt</option></UiSelect></label>
      </div>
      <small v-if="dirty">包含当前尚未保存的修改。导出不会覆盖资料库中的版本。</small>
      <p v-if="error" class="error-text" role="alert">{{error}}</p>
      <span v-if="busy" role="status">{{status}}</span>
    </fieldset>
    <template #footer>
      <UiButton @click="busy ? controller?.abort() : emit('close')">取消</UiButton>
      <UiButton variant="primary" :disabled="busy || !filename.trim()" @click="download"><Download :size="16"/>导出 {{format.name}}</UiButton>
    </template>
  </UiDialog>
</template>

<style scoped>
.export-fields{margin:0;padding:0;border:none;min-width:0;display:grid;grid-template-columns:minmax(0,1fr);gap:14px}
.formats,.paper{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:9px}
.formats button{position:relative;display:grid;justify-items:center;gap:7px;font-size:14px;font-weight:600;padding:15px 0;border-radius:10px;border:1px solid var(--border);min-width:0}
.formats button:hover{background:var(--hover)}
.formats button[aria-pressed=true]{color:var(--accent-ink);border-color:currentColor;background:var(--accent-wash)}
.tick{position:absolute;top:7px;right:7px}
small,.empty,.filename span{font-size:13px;color:var(--muted);line-height:1.6}
.filename,.paper label{display:grid;gap:6px;min-width:0;font-size:14px;font-weight:600}
.filename span,.options,.options label{display:flex;align-items:center;gap:7px}
.filename input{min-width:0;flex:1}
.options{flex-wrap:wrap;gap:10px 20px}
.options label{font-size:14px;min-height:26px}
.options label:not(.empty){cursor:pointer}
.options input{margin:0;accent-color:var(--text)}
.excerpt{overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden;background:var(--soft);border-radius:8px;padding:0 10px;font-size:14px}
.paper{grid-template-columns:repeat(2,minmax(0,1fr))}
@media(max-width:520px){
  .formats{grid-template-columns:repeat(2,minmax(0,1fr))}
  .formats button{padding:9px;display:flex;align-items:center}
  .options{gap:5px 16px}
  .options label{min-height:32px}
}
@media(max-width:395px){
  .formats button{display:grid;gap:4px}
  .export-fields{gap:10px}
}
@media(prefers-reduced-motion:no-preference){
  .formats button{transition:border-color 130ms ease,background-color 130ms ease,color 130ms ease}
  .tick{animation:tick-in 140ms ease-out}
  @keyframes tick-in{from{opacity:0;transform:scale(.75)}}
}
</style>
