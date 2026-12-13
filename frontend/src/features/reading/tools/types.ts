export type ReaderTab = 'outline' | 'notes' | 'words' | 'agent'
export interface ReadingBlock {
  pos: number
  text: string
  level?: number
}
export interface Passage extends ReadingBlock {
  from: number
  to: number
}
export interface ReadingNote {
  id: string
  quote: string
  pos: number
  body: string
  createdAt: string
  from?: number
  to?: number
}
export interface ReadingWord {
  id: string
  lemma: string
  language: string
  definition: string
  pos: number
  quote: string
}
export interface Translation {
  pos: number
  source: string
  text: string
  sourceLanguage?: string
  targetLanguage?: string
  selection?: { id:string; from:number; to:number }
}
export interface PlacedSelectionTranslation extends Translation {
  selection:NonNullable<Translation['selection']>
  endPos:number
}
export type TranslationMode = 'off' | 'below' | 'parallel'
