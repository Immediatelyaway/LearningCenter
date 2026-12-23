import { api, query } from '../../../api/http'
import { timestamp } from '../../../app/format'
import type { Page, Word } from '../../../types/model'
import { formatPartOfSpeech } from '../../vocabulary/partOfSpeech'
import type { FavoriteLine } from '../sentenceFavorites'

export const materials = { word:'单词', phrase:'短语', line:'台词' }
export type Material = keyof typeof materials
export const formats = { pdf:'PDF', docx:'Word', xlsx:'Excel' }
export type Format = keyof typeof formats
export const templates = {
  list: { name:'双语清单', subtitle:'原文与释义并排', label:'REFERENCE', ink:'#264d82', tint:'#edf3fa' },
  cards: { name:'双栏词卡', subtitle:'对折或剪下随身读', label:'FLASH CARDS', ink:'#734e90', tint:'#f6f0fa' },
  review: { name:'间隔复习', subtitle:'第 1、3、7 天打卡', label:'REVIEW LOG', ink:'#146957', tint:'#eaf6f1' },
  recall: { name:'默写练习', subtitle:'留白作答，附答案', label:'RECALL', ink:'#974620', tint:'#fdf2e8' },
}
export type Template = keyof typeof templates
export interface Entry {
  kind: Material
  text: string
  meaning: string
  phonetic?: string
  note?: string
  source: string
}
export interface Options {
  title: string
  template: Template
  phonetic: boolean
  notes: boolean
  source: boolean
}
export interface Paragraph { text:string; role:'main'|'body'|'muted'|'number'|'check' }
export type Row = Paragraph[][]
export interface Sheet { name:string; labels:string[]; widths:number[]; rows:Row[]; exercise:boolean }
export interface Book { title:string; date:string; count:number; theme:typeof templates[Template]; sheets:Sheet[] }

function origin(source: {videoTitle?:string|null; startMs:number|null}) {
  return [source.videoTitle, source.startMs == null ? '' : timestamp(source.startMs)].filter(Boolean).join(' · ')
}

export function fromWord(word:Word):Entry {
  const {entry,lemma} = word
  const definitions = entry?.senses.map(s => {
    const meaning = s.definitionNative || s.definitionLearning
    const part = formatPartOfSpeech(s.partOfSpeech)
    return meaning && part && !meaning.startsWith(part) ? part+' '+meaning : meaning
  }).filter(Boolean) ?? []
  const meanings = new Set([word.customDefinition, ...definitions].filter(Boolean))
  return {
    kind: /\s/u.test(lemma.trim()) || entry?.entryType === 'PHRASE' ? 'phrase' : 'word',
    text:lemma, meaning:[...meanings].join('\n'), note:meanings.has(word.note) ? '' : word.note,
    phonetic:entry?.phoneticUs || entry?.phoneticUk || entry?.phoneticUnspecified || '',
    source:[...new Set(word.contexts.map(origin).filter(Boolean))].join('\n'),
  }
}

function fromLine({snapshot:s}:FavoriteLine):Entry {
  return {kind:'line', text:s.learningText || s.nativeText, meaning:s.learningText ? s.nativeText : '', source:origin(s)}
}

// Group pagination matches the visible search results, including adjacent lines in a matched group.
export async function readFavorites(words:boolean, q:string, signal:AbortSignal, progress:(count:number)=>void) {
  const rows:Entry[] = []
  const seen = new Set<string>()
  let expected:number|undefined, loaded = 0
  for (let page=1; ; page++) {
    const url = (words ? '/wordbook' : '/favorite-lines/groups') + query({q,page,size:100})
    const data = await api<Page<Word | FavoriteLine[]>>(url,{signal})
    signal.throwIfAborted()
    expected ??= data.total
    const changed = new Error('收藏内容有变化，请重新加载后再导出。')
    if (expected!==data.total || (!data.items.length && loaded<expected)) throw changed
    for (const item of data.items) {
      for (const row of Array.isArray(item) ? item : [item]) {
        if (seen.has(row.id)) throw changed
        seen.add(row.id)
        rows.push('snapshot' in row ? fromLine(row) : fromWord(row))
      }
    }
    loaded += data.items.length
    progress(rows.length)
    if (loaded===expected) return rows
    if (loaded>expected) throw changed
  }
}

const number = (n:number):Paragraph[] => [{text:String(n).padStart(2,'0'),role:'number'}]
const extra = (text?:string):Paragraph[] => text ? [{text,role:'muted'}] : []

export function makeBook(all:Entry[], options:Options, limit?:number):Book {
  const date = new Date()
  const entries = limit ? all.slice(0,limit) : all
  const {template,notes,source,phonetic} = options
  const theme = templates[template]
  const lines = all.some(e=>e.kind==='line')
  const mixed = lines && all.some(e=>e.kind!=='line')
  const term = lines ? '原文' : '词条'
  const meaning = mixed ? '释义 / 译文' : lines ? '译文' : '释义'
  function prompt(e:Entry, exercise=false):Paragraph[] {
    return [{text:e.text,role:'main'}, ...extra(!exercise && phonetic ? e.phonetic : ''),
      ...extra(source ? e.source : '')]
  }
  function answer(e:Entry):Paragraph[] {
    return [{text:e.meaning || '—',role:'body'}, ...extra(notes && e.note ? '备注 · '+e.note : '')]
  }
  function sheet(exercise:boolean):Sheet {
    const base:Sheet = {
      name:template==='recall' ? (exercise ? '练习' : '参考答案') : theme.name,
      labels:['序号',term, exercise ? '写出'+meaning : meaning], widths:lines ? [8,49,43] : [8,36,56],
      rows:[], exercise,
    }
    if (template==='cards') {
      base.labels = ['序号','原文与'+meaning,'序号','原文与'+meaning]
      base.widths = [8,42,8,42]
      const card = (e:Entry,i:number):Row => [number(i+1),[...prompt(e),...answer(e)]]
      for (let i=0;i<entries.length;i+=2) {
        base.rows.push([...card(entries[i],i), ...(entries[i+1] ? card(entries[i+1],i+1) : [[],[]])])
      }
    } else {
      if (template==='review') {
        base.labels.push('1 天','3 天','7 天')
        base.widths = lines ? [8,38,30,8,8,8] : [8,28,40,8,8,8]
      }
      entries.forEach((entry,i)=>{
        const row:Row = [number(i+1),prompt(entry,exercise),exercise ? [] : answer(entry)]
        if (template==='review') for(let j=0;j<3;j++) row.push([{role:'check',text:'□'}])
        base.rows.push(row)
      })
    }
    return base
  }
  return {title:options.title.trim(), date:[date.getFullYear(),date.getMonth()+1,date.getDate()].map(x=>String(x).padStart(2,'0')).join('.'),
    count:all.length,theme,sheets:template==='recall' ? [sheet(true),sheet(false)] : [sheet(false)]}
}

export function fileName(title:string, format:Format) {
  const clean = title.replace(/[<>:"/\\|?*\u0000-\u001f]/g,'_').replace(/[. ]+$/,'')
  return (clean || '我的收藏')+'-'+formats[format]+'.'+format
}
