<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { Editor, EditorContent } from '@tiptap/vue-3'
import type { Node as PMNode } from '@tiptap/pm/model'
import type { Transaction } from '@tiptap/pm/state'
import { NodeSelection } from '@tiptap/pm/state'
import { BubbleMenu } from '@tiptap/vue-3/menus'
import EditorBlockMenu from './EditorBlockMenu.vue'
import type { EditorView } from '@tiptap/pm/view'
import EditorFind from './EditorFind.vue'
import { ChevronsDown, ChevronsUp, Replace, Bold, Code2, Highlighter, Italic, Keyboard, List, ListOrdered, Quote, Redo2, Sigma, Strikethrough, Subscript, Superscript, Underline, Undo2, RemoveFormatting, Link2, AlignLeft, AlignCenter, AlignRight, ImagePlus, RotateCcw, Trash2, Table2, Merge } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiSelect from '../../components/UiSelect.vue'
import { cleanHTML, extensions, resizeImage, typeset } from './editing'
import { useNotices } from '../../stores/notices'
import type { Passage } from './tools/types'
const props=defineProps<{doc:PMNode;initialPos:number;initialOffset?:number;mathPos?:number}>()
const emit=defineEmits<{changed:[tr:Transaction];select:[passage:Passage|null];position:[pos:number];save:[]}>()
const editor=shallowRef<Editor>()
const revision=ref(0)
const notices=useNotices()
const blockMenu=ref<InstanceType<typeof EditorBlockMenu>>()
const picker=ref<HTMLInputElement>()
const insertingImage=ref(false)
const selectedImage=computed(()=>{
  void revision.value
  const current=editor.value?.state.selection
  return current instanceof NodeSelection && current.node.type.name==='image'?current.from:undefined
})
// Keep the first paragraph under the pointer when the image controls disappear on mousedown.
const toolbar=ref<HTMLElement>()
const expanded=ref(false)
const toolbarHeight=ref(0)
watch(selectedImage,(image,old)=>{
  if(image!=null && old==null)toolbarHeight.value=toolbar.value?.offsetHeight||0
})
const width=ref(0),available=ref(0),widthDraft=ref<string>()
watch(selectedImage,(pos,_,cleanup)=>{
  widthDraft.value=undefined
  if(pos==null)return
  const holder=editor.value?.view.nodeDOM(pos)
  const img=holder instanceof HTMLElement && holder.querySelector('img')
  if(!img || !holder.parentElement)return
  const parent=holder.parentElement
  const readWidth=()=>{
    width.value=Math.round(img.getBoundingClientRect().width)
    available.value=parent.clientWidth
  }
  readWidth()
  const observer=new ResizeObserver(readWidth)
  observer.observe(img)
  observer.observe(parent)
  cleanup(()=>observer.disconnect())
},{flush:'post'})
function setWidth(value:number|null) {
  if(!editor.value || selectedImage.value==null)return
  const next=value==null ? null : Math.round(Math.min(available.value,Math.max(24,value)))
  resizeImage(editor.value,selectedImage.value,next)
}
function applyWidth(event:Event) {
  const field=event.target as HTMLInputElement
  if(Number.isFinite(field.valueAsNumber))setWidth(field.valueAsNumber)
  widthDraft.value=undefined
  if(!Number.isFinite(field.valueAsNumber))field.value=String(width.value)
}
function selectImage(_view:EditorView,_pos:number,node:PMNode,pos:number){
  return node.type.name==='image' && !!editor.value?.commands.setNodeSelection(pos)
}
async function insertImage(){
  const file=picker.value?.files?.[0]
  if(picker.value)picker.value.value=''
  const ed=editor.value
  if(!file || !ed || insertingImage.value)return
  if(!/^image\/(?:png|jpeg|gif|webp)$/i.test(file.type))return notices.show('请选择 PNG、JPEG、GIF 或 WebP 图片。',true)
  if(!file.size || file.size>12*1024*1024)return notices.show('图片为空或超过文档大小限制，请压缩后重试。',true)
  insertingImage.value=true
  try{
    const src=await new Promise<string>((resolve,reject)=>{
      const reader=new FileReader()
      reader.onload=()=>resolve(String(reader.result))
      reader.onerror=reject
      reader.readAsDataURL(file)
    })
    const preview=new Image()
    preview.src=src
    await preview.decode()
    if(ed.isDestroyed)return
    if(new Blob([JSON.stringify(ed.getJSON()),src]).size>=16*1024*1024){
      notices.show('插入后文档将超过 16 MiB，请压缩图片后重试。',true)
      return
    }
    const ok=ed.chain().focus().setImage({src,alt:file.name}).run()
    if(!ok)notices.show('无法在当前位置插入图片。',true)
  }catch{notices.show('无法读取这张图片，请确认图片文件可用。',true)}
  finally{insertingImage.value=false}
}
const fontSize=computed({
  get(){
    void revision.value
    return editor.value?.getAttributes('textStyle').fontSize || ''
  },
  set(value:string){
    const chain=editor.value?.chain().focus()
    if(value)chain?.setFontSize(value).run()
    else chain?.unsetFontSize().run()
  },
})
const tableActions=[
  ['addRowBefore','在上方插入行'],['addRowAfter','在下方插入行'],['addColumnBefore','在左侧插入列'],['addColumnAfter','在右侧插入列'],
  ['toggleHeaderRow','切换表头'],['mergeCells','合并所选单元格'],['splitCell','拆分单元格'],
  ['deleteRow','删除当前行'],['deleteColumn','删除当前列'],['deleteTable','删除表格'],
] as const
function editTable(action:string){
  const found=tableActions.find(([command])=>command===action)
  if(found && editor.value)editor.value.chain().focus()[found[0]]().run()
}
const math=ref(false),help=ref(false),link=ref(false)
const latex=ref(''),display=ref(false),invalid=ref(false),href=ref('')
const preview=ref<HTMLDivElement>(),formulaInput=ref<HTMLTextAreaElement>()
const ink=ref('#ffeb95')
const palette=['#ffeb95','#bef0d7','#b7ddff','#ffc8d2','#e2d5fa']
const tools=[
  {name:'bold',icon:Bold,label:'加粗',key:'B'}, {name:'italic',icon:Italic,label:'斜体',key:'I'},
  {name:'underline',icon:Underline,label:'下划线',key:'U'},{name:'strike',icon:Strikethrough,label:'删除线'},
  {name:'superscript',icon:Superscript,label:'上标'}, {name:'subscript',icon:Subscript,label:'下标'},
  {name:'code',icon:Code2,label:'行内代码'},
]
const aligns=[{align:'left',icon:AlignLeft,name:'左对齐'},{align:'center',icon:AlignCenter,name:'居中'},{align:'right',icon:AlignRight,name:'右对齐'}]
const templates=[
  ['分数','\\frac{a}{b}'],['根号','\\sqrt{x}'],['指数','x^{n}'],['下标','x_{i}'],['求和','\\sum_{i=1}^{n} x_i'],
  ['积分','\\int_{a}^{b} f(x)\\,dx'],['矩阵','\\begin{pmatrix}a&b\\\\c&d\\end{pmatrix}'],['希腊字母','\\alpha'],
]
type HeadingLevel=1|2|3|4|5|6
const headingLevels=[1,2,3,4,5,6] as const
const level=computed<HeadingLevel|0>({
  get(){
    void revision.value
    return editor.value?.isActive('heading') ? editor.value.getAttributes('heading').level : 0
  },
  set(next){
    const chain=editor.value?.chain().focus()
    if(next)chain?.setHeading({level:next}).run()
    else chain?.setParagraph().run()
  },
})
let replacing:number|undefined
function openEquation(pos?:number){
  const ed=editor.value
  if(!ed)return
  const current=pos!=null?ed.state.doc.nodeAt(pos):undefined
  replacing=current?.type.name==='formula'?pos:undefined
  latex.value=current?.attrs.latex || ed.state.doc.textBetween(ed.state.selection.from,ed.state.selection.to).slice(0,4096)
  display.value=!!current?.attrs.display
  math.value=true
  void nextTick(()=>formulaInput.value?.focus())
}
function insertTemplate(code:string){
  const field=formulaInput.value
  if(!field)return
  const start=field.selectionStart
  field.setRangeText(code,start,field.selectionEnd,'end')
  latex.value=field.value
  field.focus()
  const at=code.search(/\{[a-z]\}/)
  if(at>=0)field.setSelectionRange(start+at+1,start+at+2)
}
function renderPreview(){
  if(!preview.value)return
  if(!latex.value.trim()){preview.value.textContent='公式预览';invalid.value=false;return}
  invalid.value=!typeset(preview.value,latex.value.trim(),display.value)
}
watch([preview,latex,display],renderPreview,{flush:'post'})
function saveMath(){
  if(!editor.value || !latex.value.trim() || invalid.value)return
  const chain=editor.value.chain().focus()
  const node={type:'formula',attrs:{latex:latex.value.trim(),display:display.value}}
  if(replacing!=null)chain.insertContentAt({from:replacing,to:replacing+1},node).run()
  else chain.insertContent(node).run()
  math.value=false
}
function openLink(){href.value=editor.value?.getAttributes('link').href||'';link.value=true}
function saveLink(){
  const chain=editor.value?.chain().focus().extendMarkRange('link')
  if(!href.value.trim())chain?.unsetLink().run()
  else if(/^(https?:\/\/|mailto:)/i.test(href.value.trim()))chain?.setLink({href:href.value.trim()}).run()
  else return
  link.value=false
}
function jump(pos:number,quote?:string,from?:number){
  const ed=editor.value
  if(!ed)return
  const {doc}=ed.state
  const start=Math.min(doc.content.size,Math.max(1,from??pos+1))
  ed.commands.setTextSelection({from:start,to:Math.min(doc.content.size,start+(quote?.length || 0))})
  const el=ed.view.nodeDOM(pos)
  if(el instanceof HTMLElement)el.scrollIntoView({block:'center'})
  if(from!=null)ed.commands.focus(undefined,{scrollIntoView:false})
}
const searchOpen=ref(false)
const finder=ref<InstanceType<typeof EditorFind>>()
function openFind(){
  searchOpen.value=true
  void nextTick(()=>finder.value?.focus())
}
defineExpose({jump,openEquation,openFind})
onMounted(()=>{
  const entry=props.initialPos
  editor.value=new Editor({
    extensions:extensions(),content:props.doc.toJSON(),injectCSS:false,
    editorProps:{
      attributes:{'aria-label':'编辑文档正文',class:'reading-prose',spellcheck:'false',role:'textbox','aria-multiline':'true'},
      transformPastedHTML:cleanHTML,
      handleDoubleClickOn:selectImage,
      handleTripleClickOn:selectImage,
      handleClickOn(_view,_pos,node,pos){
        if(selectImage(_view,_pos,node,pos))return true
        if(node.type.name!=='formula')return false
        openEquation(pos)
        return true
      },
      handleKeyDown(_view,event){
        if(blockMenu.value?.keydown(event))return true
        if((event.ctrlKey||event.metaKey) && !event.isComposing){
          const key=event.key.toLowerCase()
          if(key==='s')emit('save')
          else if(key==='k')openLink()
          else if(event.shiftKey && (key==='m' || key==='e'))openEquation()
          else return false
          event.preventDefault()
          return true
        }
        return false
      },
    },
    onTransaction({transaction}){revision.value++;if(transaction.docChanged)emit('changed',transaction)},
    onSelectionUpdate({editor:ed}){
      const {from,to,$from}=ed.state.selection
      const pos=$from.depth?$from.before(1):from
      emit('position',pos)
      const text=ed.state.doc.textBetween(from,to,'\n').trim()
      emit('select',text?{from,to,pos,text}:null)
    },
  })
  void nextTick(()=>{
    if(props.mathPos!=null){jump(props.mathPos);openEquation(props.mathPos)}
    else if(entry || props.initialOffset)requestAnimationFrame(()=>{
      if(!editor.value || editor.value.isDestroyed)return
      jump(entry)
      const node=editor.value?.view.nodeDOM(entry)
      const area=node instanceof HTMLElement && node.closest('.reading-edit-area')
      if(area && node instanceof HTMLElement)area.scrollTop+=node.getBoundingClientRect().top-area.getBoundingClientRect().top-Math.max(props.initialOffset??0,-node.offsetHeight+18)
    })
    else if(!props.doc.textContent)editor.value?.commands.focus('start')
  })
})
onBeforeUnmount(()=>editor.value?.destroy())
</script>
<template>
  <div class="reading-editor" v-if="editor" :data-revision="revision">
    <div ref="toolbar" class="writing-bar" :class="{expanded}" :style="selectedImage!=null && toolbarHeight?{minHeight:'min('+toolbarHeight+'px,25dvh)'}:{}" role="toolbar" aria-label="编辑工具" @mousedown="($event.target as HTMLElement).closest('button:not([role=combobox])') && $event.preventDefault()">
      <button class="toggle-bar" :aria-expanded="expanded" :aria-label="expanded?'收起编辑工具':'展开编辑工具'" :title="expanded?'收起编辑工具':'展开编辑工具'" @click="expanded=!expanded;toolbar?.scrollTo(0,0)"><ChevronsUp v-if="expanded"/><ChevronsDown v-else/></button>
      <button title="撤销" aria-label="撤销" :disabled="!editor.can().undo()" @click="editor.chain().focus().undo().run()"><Undo2/></button>
      <button title="重做" aria-label="重做" :disabled="!editor.can().redo()" @click="editor.chain().focus().redo().run()"><Redo2/></button>
      <button title="查找和替换 · Ctrl + H" aria-label="查找和替换" :aria-pressed="searchOpen" @click="searchOpen?searchOpen=false:openFind()"><Replace/></button>
      <i/>
      <template v-if="selectedImage!=null">
        <label class="picture-width">图片宽度
          <input aria-label="图片宽度" type="number" min="24" :max="available" :value="widthDraft ?? width" @input="widthDraft=($event.target as HTMLInputElement).value"
            @change="applyWidth" @keydown.enter.prevent="applyWidth($event);($event.target as HTMLInputElement).blur()"/>
          px
        </label>
        <button v-for="factor in [.5, .75, 1]" :key="factor" :title="'正文宽度的 '+factor*100+'%'" @click="setWidth(available*factor)">{{factor*100}}%</button>
        <button title="恢复图片原始大小" aria-label="恢复图片原始大小" @click="setWidth(null)"><RotateCcw/>原始大小</button>
        <i/>
        <button v-for="a in aligns" :key="a.align" :title="a.name" :aria-label="a.name" :aria-pressed="editor.isActive({textAlign:a.align})" @click="editor.chain().focus().setTextAlign(a.align).run()"><component :is="a.icon"/></button>
        <button title="删除图片" aria-label="删除图片" @click="editor.chain().focus().deleteSelection().run()"><Trash2/></button>
      </template>
      <template v-else>
      <UiSelect v-model="level" aria-label="段落样式"><option :value="0">正文</option><option v-for="l in headingLevels" :key="l" :value="l">标题 {{l}}</option></UiSelect>
      <UiSelect v-model="fontSize" aria-label="文字字号" title="文字字号"><option value="">默认字号</option><option v-for="size in [12,14,16,18,20,22,24,28,32,36,48,60,72]" :key="size" :value="size+'px'">{{size}} px</option></UiSelect>
      <button v-for="t in tools" :key="t.name" :aria-label="t.label" :title="t.label+(t.key?' · ⌘ / Ctrl + '+t.key:'')" :aria-pressed="editor.isActive(t.name)" @click="editor.chain().focus().toggleMark(t.name).run()"><component :is="t.icon"/></button>
      <button title="高亮" aria-label="高亮" :aria-pressed="editor.isActive('highlight')" @click="editor.chain().focus().toggleHighlight({color:ink}).run()"><Highlighter :style="{borderBottom:'3px solid '+ink}"/></button>
      <UiSelect class="ink" title="高亮颜色" aria-label="高亮颜色" :style="{'--highlight-swatch':ink}" v-model="ink" @change="editor.chain().focus().setHighlight({color:ink}).run()">
        <option v-for="(c,i) in palette" :key="c" :value="c">{{['黄色','绿色','蓝色','粉色','紫色'][i]}}</option>
      </UiSelect>
      <i/>
      <button title="无序列表" aria-label="无序列表" :aria-pressed="editor.isActive('bulletList')" @click="editor.chain().focus().toggleBulletList().run()"><List/></button>
      <button title="有序列表" aria-label="有序列表" :aria-pressed="editor.isActive('orderedList')" @click="editor.chain().focus().toggleOrderedList().run()"><ListOrdered/></button>
      <button title="引用" aria-label="引用" :aria-pressed="editor.isActive('blockquote')" @click="editor.chain().focus().toggleBlockquote().run()"><Quote/></button>
      <button v-for="a in aligns" :key="a.align" :title="a.name" :aria-label="a.name" :aria-pressed="editor.isActive({textAlign:a.align})" @click="editor.chain().focus().setTextAlign(a.align).run()"><component :is="a.icon"/></button>
      <i/>
      <button title="添加链接 · ⌘ / Ctrl + K" aria-label="编辑链接" :aria-pressed="editor.isActive('link')" @click="openLink"><Link2/></button>
      <button title="插入图片" aria-label="插入图片" :disabled="insertingImage" @click="picker?.click()"><ImagePlus/></button>
      <button v-if="!editor.isActive('table')" title="插入 3 × 3 表格" aria-label="插入表格" @click="editor.chain().focus().insertTable({rows:3,cols:3,withHeaderRow:true}).run()"><Table2/></button>
      <UiSelect v-else model-value="" aria-label="表格操作" @update:model-value="action=>action && editTable(action)">
        <option value="" disabled>表格操作</option>
        <option v-for="[action,label] in tableActions" :key="action" :value="action" :disabled="!editor.can()[action]()">{{label}}</option>
      </UiSelect>
      <button title="插入公式 · ⌘ / Ctrl + Shift + M" aria-label="插入公式" @click="openEquation()"><Sigma/>公式</button>
      <button title="清除样式" aria-label="清除样式" @click="editor.chain().focus().unsetAllMarks().clearNodes().run()"><RemoveFormatting/></button>
      <button title="快捷键与 Markdown" aria-label="快捷键与 Markdown" @click="help=true"><Keyboard/></button>
      </template>
    </div>
    <input ref="picker" type="file" hidden accept="image/png,image/jpeg,image/webp,image/gif" @change="insertImage">
    <EditorFind v-if="searchOpen" ref="finder" :editor="editor" :doc="editor.state.doc" @close="searchOpen=false;editor.commands.focus()"/>
    <div class="reading-edit-area">
      <div class="editor-container">
        <EditorContent :editor="editor"/>
        <EditorBlockMenu ref="blockMenu" :editor="editor" :revision="revision"/>
      </div>
    </div>
    <BubbleMenu :editor="editor" :options="{placement:'top',offset:6}" :update-delay="70"
      :should-show="({state,view})=>view.hasFocus() && !state.selection.empty && !(state.selection instanceof NodeSelection) && !!state.doc.textBetween(state.selection.from,state.selection.to).trim()">
      <div class="selection-tools" role="toolbar" aria-label="选中文字格式" @mousedown.prevent>
        <button v-for="t in tools.slice(0,3)" :key="t.name" :title="t.label" :aria-label="'选区'+t.label" :aria-pressed="editor.isActive(t.name)" @click="editor.chain().focus().toggleMark(t.name).run()"><component :is="t.icon"/></button>
        <button title="高亮" aria-label="选区高亮" :aria-pressed="editor.isActive('highlight')" @click="editor.chain().focus().toggleHighlight({color:ink}).run()"><Highlighter/></button>
        <button v-if="blockMenu?.selectedBreaks.length" title="合并所选段落" aria-label="合并所选段落" @click="blockMenu.mergeSelected()"><Merge/></button>
        <button title="链接" aria-label="选区链接" @click="openLink"><Link2/></button>
      </div>
    </BubbleMenu>
    <UiDialog v-model="math" :title="replacing==null?'插入公式':'编辑公式'" wide>
      <div class="equation-body">
        <div class="equation-options"><button v-for="[name,code] in templates" :key="name" @click="insertTemplate(code)">{{name}}</button></div>
        <textarea ref="formulaInput" rows="3" v-model="latex" spellcheck="false" aria-label="LaTeX 公式" placeholder="输入 LaTeX，或选择上方模板" maxlength="4096" @keydown.meta.enter.prevent="saveMath" @keydown.ctrl.enter.prevent="saveMath"/>
        <div class="equation-result" ref="preview"/>
        <div v-if="invalid" class="error-text" role="alert">暂时无法排版，请检查命令和括号。</div>
        <label><input type="checkbox" v-model="display"/> 独立一行显示</label>
      </div>
      <template #footer><UiButton @click="math=false">取消</UiButton><UiButton variant="primary" :disabled="!latex.trim() || invalid" @click="saveMath">{{replacing==null?'插入':'更新公式'}}</UiButton></template>
    </UiDialog>
    <UiDialog v-model="link" title="编辑链接"><input style="width:100%" v-model="href" aria-label="链接地址" placeholder="https:// 或 mailto:，留空移除链接" @keydown.enter.prevent="saveLink" />
      <template #footer><UiButton @click="link=false">取消</UiButton><UiButton variant="primary" :disabled="!!href.trim() && !/^(https?:\/\/|mailto:)/i.test(href.trim())" @click="saveLink">应用</UiButton></template>
    </UiDialog>
    <UiDialog v-model="help" title="快捷键与 Markdown" size="lg">
      <dl class="reading-tips">
        <dt>插入内容块</dt><dd>在空段输入 <kbd>/</kbd>，用方向键选择，回车插入，<kbd>Esc</kbd> 关闭</dd>
        <dt>段落操作</dt><dd>点击正文左侧的六点按钮，可移动、插入或合并段落</dd>
        <dt>标题</dt><dd><code>#</code> 到 <code>######</code> 后加空格</dd>
        <dt>列表与引用</dt><dd><code>-</code>、<code>1.</code> 或 <code>&gt;</code> 后加空格</dd>
        <dt>文字样式</dt><dd><code>**粗体**</code>　<code>*斜体*</code>　<code>==高亮==</code></dd>
        <dt>行内公式</dt><dd><code>$x^2$</code>　点击公式可继续编辑</dd>
        <dt class="shortcut-group">加粗、斜体、下划线</dt><dd><kbd>⌘ / Ctrl</kbd> + <kbd>B</kbd>、<kbd>I</kbd>、<kbd>U</kbd></dd>
        <dt>公式编辑器</dt><dd><kbd>⌘ / Ctrl</kbd> + <kbd>Shift</kbd> + <kbd>M</kbd></dd>
        <dt>查找和替换</dt><dd><kbd>⌘ / Ctrl</kbd> + <kbd>H</kbd></dd>
        <dt>保存</dt><dd><kbd>⌘ / Ctrl</kbd> + <kbd>S</kbd></dd>
      </dl>
    </UiDialog>
  </div>
</template>
<style scoped>
.reading-editor{container:writing / inline-size;min-height:0;min-width:0;flex:1;display:flex;flex-direction:column}
.writing-bar{align-content:flex-start;display:flex;flex:none;flex-wrap:wrap;align-items:center;gap:2px;overflow:auto;scrollbar-width:thin;padding:6px 12px;min-height:44px;max-height:min(112px,25dvh);background:var(--surface);color:var(--text);border-bottom:1px solid var(--border)}
.picture-width{display:flex;align-items:center;gap:6px;font-size:13px;padding-inline:5px}
.picture-width input[type=number]{width:74px;min-height:30px;padding:3px 6px;font-variant-numeric:tabular-nums}
.writing-bar>*{flex:none}
.writing-bar button,.equation-options button{display:inline-flex;align-items:center;justify-content:center;gap:4px;font-size:13px;padding:0 7px;height:30px;border-radius:6px}
.writing-bar button:hover,.equation-options button:hover{background:var(--hover)}
.writing-bar button[aria-pressed=true]{background:var(--accent-wash);color:var(--accent-ink)}
.writing-bar button svg{width:16px;height:16px}
.writing-bar i{height:18px;width:1px;background:var(--border);margin:0 5px}
.writing-bar :deep(.select-trigger){justify-content:space-between;gap:5px;min-height:30px;padding-inline:7px}
.writing-bar :deep(.ink){box-shadow:inset 0 -2px var(--highlight-swatch)}
.reading-edit-area{min-height:0;flex:1;overflow:auto;padding:clamp(22px,4vh,48px) clamp(20px,4vw,72px)}
.selection-tools{display:flex;align-items:center;gap:2px;padding:3px;border:1px solid var(--border);border-radius:8px;background:var(--surface);color:var(--text);box-shadow:var(--shadow)}
.selection-tools button{display:grid;place-items:center;width:30px;height:30px;border-radius:5px}
.selection-tools button:hover,.selection-tools button[aria-pressed=true]{background:var(--accent-wash);color:var(--accent-ink)}
.selection-tools svg{width:15px;height:15px}
.editor-container{position:relative;max-width:var(--measure);margin:auto}
.editor-container :deep(.ProseMirror){min-height:60vh;outline:none;white-space:pre-wrap;word-wrap:break-word;overflow-wrap:anywhere;padding-bottom:18vh}
.editor-container :deep(.selectedCell){outline:2px solid var(--reading-link);outline-offset:-2px;background:var(--accent-wash)}
.editor-container :deep(.is-editor-empty:first-child:before){content:attr(data-placeholder);color:var(--ink-secondary);pointer-events:none;float:left;height:0}
.equation-body,.reading-tips{display:grid;grid-template-columns:minmax(0,1fr);gap:12px}
.equation-body textarea{font:15px/1.55 ui-monospace,monospace;min-width:0;resize:vertical}
.equation-options{display:flex;gap:5px;flex-wrap:wrap}
.equation-options button,.equation-result{background:var(--soft)}
.equation-result{padding:22px 14px;border-radius:10px;text-align:center;font-size:1.3rem;overflow:auto;min-height:80px;max-height:36dvh}
.equation-result :deep(.katex-display){min-width:max-content;margin-block:.35em}
.reading-tips{grid-template-columns:auto minmax(0,1fr);font-size:.92rem;line-height:1.65;column-gap:24px;margin:0}
.reading-tips dt{font-weight:600}
.reading-tips dd{margin:0;color:var(--muted);overflow-wrap:anywhere}
.reading-tips :is(kbd,code){display:inline-block;background:var(--soft);color:var(--text);padding:1px 6px;border-radius:5px;font-size:.91em}
.reading-tips kbd{font-family:inherit;border:1px solid var(--border)}
.reading-tips .shortcut-group,.reading-tips .shortcut-group + dd{padding-top:12px;border-top:1px solid var(--border)}
@media(max-width:540px){
  .reading-tips{grid-template-columns:minmax(0,1fr);gap:4px}
  .reading-tips dd{margin-bottom:8px}
  .reading-tips .shortcut-group + dd{padding-top:0;border:0}
}
@media(prefers-reduced-motion:no-preference){
  .writing-bar button,.selection-tools button,.equation-options button{transition:background-color 120ms ease,color 120ms ease}
  .writing-bar{animation:tools-in 120ms ease-out}
  @keyframes tools-in{from{opacity:0}}
}
.writing-bar .toggle-bar{display:none}
@container writing (max-width:690px){
  .writing-bar{padding:5px 7px;max-height:35dvh}
  .writing-bar:not(.expanded){flex-wrap:nowrap;min-height:49px!important;max-height:49px;overflow-y:hidden}
  .writing-bar .toggle-bar{display:flex;position:sticky;left:-7px;z-index:1;background:var(--surface);box-shadow:2px 0 0 var(--surface)}
  .writing-bar.expanded .toggle-bar{position:static}
  .writing-bar button{min-width:32px;height:34px}
  .reading-edit-area{padding-block:18px}
}
</style>
