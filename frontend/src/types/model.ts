export type Id = string
export interface Page<T> { items: T[]; total: number; page?: number; size?: number }
export interface User { id: Id; username: string; email: string; nickname: string; avatarUrl: string | null }
export interface Preferences {
  theme: 'light' | 'dark' | 'system'
  accentColor: string
  density: 'compact' | 'standard' | 'comfortable'
  locale: string
  preferences: Record<string, unknown>
  layout: Record<string, unknown>
  layoutVersion: number
}
export interface Tag { id: Id; name: string; color: string }
export interface Folder { id: Id; type: 'folder'; name: string; parentId: Id | null; hasChildren: boolean; icon?: string | null; color?: string | null }
export interface OnlineVideo {
  platform: string; url: string; embedUrl?: string | null; startSeconds: number
}
export interface Video {
  online?: OnlineVideo | null
  id: Id; type: 'video'; mediaKind?: 'VIDEO' | 'AUDIO'; name: string; title: string; folderId: Id; originalFilename: string
  durationMs: number; sizeBytes: number; width: number; height: number; mediaStatus: string
  subtitleStatus: string; note: string; tags: Tag[]; createdAt: string; updatedAt: string
  positionMs: number; completed: boolean; lastStudiedAt?: string; coverUrl?: string | null
  localFileKey?: string | null
  audioSampleRate?: number | null; audioChannels?: number | null
  favorited: boolean
}
export interface LibraryDocument {
  id: Id; type: 'document'; name: string; format: 'PDF' | 'DOCX' | 'MD' | 'TXT' | 'BLANK'
  folderId: Id | null; createdAt: string; updatedAt: string
}
export type LibraryItem = Folder | Video | LibraryDocument
export interface Tree { rootId: Id; items: Folder[] }
export interface SubtitleHit {
  videoId: Id; title: string; folderId: Id; folderPath?: string; trackId: Id; segmentId: Id; startMs: number; endMs: number
  learningText: string; nativeText: string; matches: { field: string; start: number; end: number }[]
}
export interface StudyProgress {
  practiceCount?: number
  videoId: Id; mediaKind?: 'VIDEO' | 'AUDIO'; positionMs: number; playbackRate: number; volume: number; activeTrackId: Id | null
  completed: boolean; lastStudiedAt?: string; title?: string; durationMs?: number; coverUrl?: string | null
  localFileKey?: string | null; sizeBytes?: number
}
export interface Track {
  id: Id; videoId: Id; title: string; nativeLanguage: string; learningLanguage: string
  source: string; status: string; taskId?: Id; revision: number
}
export interface Segment {
  id: Id; resourceId: Id; startMs: number; endMs: number; learningText: string; nativeText: string
  status: string; revision: number; speaker?: string | null
  metadata?: { agent?: AgentSubtitleDetails }
  evidenceRefs?: { kind: 'ASR' | 'OCR' | 'FRAME'; atMs: number; endMs?: number }[]
}
export interface AgentSubtitleDetails {
  profile?: 'FAST' | 'BALANCED' | 'PRECISE' | 'ULTRA'
  needsReview?: boolean
  explanation?: string
  terms?: { term: string; explanation: string }[]
}
export interface Note { id: Id; videoId: Id; segmentId?: Id | null; positionMs: number; content: string }
export interface Task {
  id: Id; taskId: Id; resourceId?: Id; videoId?: Id; name: string; type: string; status: string
  stage: string; progress: number | null; segmentCount: number; attempt: number
  errorCode?: string; errorMessage?: string; createdAt: string; updatedAt: string; processedDurationMs?: number
  totalDurationMs?: number; input?: Record<string, unknown>; result?: Record<string, unknown>
}
export interface TaskEvent {
  eventId: string; taskId: Id; trackId?: Id; sequence: number; type: string; stage: string
  progress: number | null; segmentCount: number; payload?: Record<string, unknown>; attempt?: number; status?: string
}
export interface Category { code: string; name: string; description?: string | null; groupName?: string | null }
export interface DictionarySource { name: string; version: string; license: string; url?: string | null }
export interface Entry {
  id: Id; lemma: string; language: string; phoneticUk?: string; phoneticUs?: string; phoneticUnspecified?: string | null
  entryType?: string | null; spellings?: string[]
  audioUk?: string; audioUs?: string; senses: { partOfSpeech: string; definitionNative: string; definitionLearning: string; source?: DictionarySource | null }[]
  forms?: { form: string; type: string }[]; examples?: { learningText: string; nativeText: string }[]
  categories: Category[]; source?: DictionarySource
}
export interface Context {
  id?: Id; videoId?: Id | null; videoTitle?: string | null; mediaKind?: 'AUDIO' | 'VIDEO' | null; coverUrl?: string | null; trackId?: Id; segmentId?: Id; startMs: number
  learningText: string; nativeText: string
}
export interface Word {
  id: Id; entryId?: Id; lemma: string; language: string; masteryStatus: string; customDefinition?: string
  note?: string; createdAt: string; lastReviewedAt?: string; tagIds?: Id[]; contexts: Context[]; entry?: Entry
}
