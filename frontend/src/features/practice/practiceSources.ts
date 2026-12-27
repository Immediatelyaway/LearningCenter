import { api, ApiError, query } from '../../api/http'
import type { Category, Page, Video, Word } from '../../types/model'
import type { FavoriteLine } from '../favorites/sentenceFavorites'
import type { PracticeItem } from './practiceQuestions'

export type PracticeSource = 'VIDEO_WORDS' | 'FAVORITE_WORDS' | 'FAVORITE_LINES' | 'DICTIONARY' | 'VIDEO_LINES'

export interface PracticeScope {
  sources: PracticeSource[]
  videoIds: string[]
  topicCodes: string[]
  levelCodes: string[]
  favoritesOnly: boolean
}

type PracticeVideo = Pick<Video, 'id' | 'title' | 'mediaKind'> & { subtitleStatus?: string }

export interface PracticeOptions {
  videos: PracticeVideo[]
  topics: Category[]
  levels: Category[]
}

export interface PracticeCard extends PracticeItem {
  audioUs?: string | null
  audioUk?: string | null
  origin?: PracticeItem['origin'] & { trackId?: string }
}

interface VideoPracticeWords {
  trackId: string | null
  words: { lemma: string; startMs: number; tagCodes: string[]; definitionNative: string }[]
}

const pageSize = 100
const videoBatchSize = 4
const hasChinese = (text?: string | null): text is string => !!text && /\p{Script=Han}/u.test(text)
const isEnglish = (language: string) => /^en(?:-|$)/i.test(language)
const isTopic = (code: string) => code.startsWith('TOPIC_') || code.startsWith('DOMAIN_') || code.startsWith('PHRASE_')
const normalizeWord = (word: string) => word.normalize('NFKC').replace(/’/g, "'").trim().replace(/\s+/g, ' ').toLowerCase()

async function allPages<T>(read: (page: number) => Promise<Page<T>>, signal: AbortSignal) {
  const items: T[] = []
  for (let page = 1; ; page++) {
    signal.throwIfAborted()
    const { items: next, total } = await read(page)
    for (const item of next) items.push(item)
    if (!next.length || page * pageSize >= total) return items
  }
}

export async function loadPracticeOptions(signal: AbortSignal): Promise<PracticeOptions> {
  const [videos, categories] = await Promise.all([
    allPages<PracticeVideo>(page => api('/library/search', {
      method: 'POST', body: { sort:'name_asc', page, size:pageSize }, signal,
    }), signal),
    api<Category[]>('/dictionary/categories', { signal }),
  ])
  return {
    videos: [...new Map(videos.map(video => [video.id, video])).values()],
    topics: categories.filter(category => isTopic(category.code)),
    levels: categories.filter(category => !isTopic(category.code)),
  }
}

export async function loadPracticeCards(
  options: PracticeOptions,
  scope: PracticeScope,
  signal: AbortSignal,
  onProgress?: (completed: number, total: number) => void,
): Promise<PracticeCard[]> {
  const selected = new Set(scope.videoIds)
  const titles = new Map(options.videos.map(video => [video.id, video.title]))
  const inScope = (videoId?: string | null) => !selected.size || (!!videoId && selected.has(videoId))
  const matchesWordFilters = (tags: string[]) =>
    (!scope.topicCodes.length || scope.topicCodes.some(code => tags.includes(code))) &&
    (!scope.levelCodes.length || scope.levelCodes.some(code => tags.includes(code)))

  const [videoWords, favoriteWords, favoriteLines] = await Promise.all([
    scope.sources.includes('VIDEO_WORDS')
      ? loadVideoWords(options.videos.filter(video => inScope(video.id) && (!video.subtitleStatus || video.subtitleStatus === 'READY')))
      : [],
    scope.sources.includes('FAVORITE_WORDS') ? loadFavoriteWords() : [],
    scope.sources.includes('FAVORITE_LINES') ? loadFavoriteLines() : [],
  ])
  signal.throwIfAborted()

  // A word can be drawn from several videos and also be in the wordbook. Keep one card with a video reference when available.
  const cards = new Map<string, PracticeCard>()
  for (const card of [...videoWords, ...favoriteWords, ...favoriteLines]) {
    const existing = cards.get(card.id)
    cards.set(card.id, existing ? {
      ...existing, origin:existing.origin ?? card.origin, alternateEnglish:existing.alternateEnglish ?? card.alternateEnglish,
    } : card)
  }
  return [...cards.values()]

  async function loadVideoWords(videos: PracticeVideo[]) {
    if (!videos.length) return []
    const highlights = scope.favoritesOnly ? await api<Record<string, string[]>>('/wordbook/highlights', { signal }) : {}
    const saved = new Set(Object.entries(highlights)
      .filter(([language]) => isEnglish(language))
      .flatMap(([, words]) => words.map(normalizeWord)))
    if (scope.favoritesOnly && !saved.size) return []

    const cards: PracticeCard[] = []
    let completed = 0
    onProgress?.(completed, videos.length)
    for (let start = 0; start < videos.length; start += videoBatchSize) {
      signal.throwIfAborted()
      const batch = await Promise.all(videos.slice(start, start + videoBatchSize).map(async video => {
        try {
          const { words, trackId } = await api<VideoPracticeWords>(
            '/videos/' + encodeURIComponent(video.id) + '/practice-words', { signal })
          return words.filter(word => matchesWordFilters(word.tagCodes)
            && (!scope.favoritesOnly || saved.has(normalizeWord(word.lemma))))
            .map(word => ({
              id: 'word:' + normalizeWord(word.lemma), kind: 'word' as const,
              english: word.lemma, chinese: word.definitionNative,
              origin: { videoId: video.id, videoTitle: video.title, startMs: word.startMs, trackId: trackId ?? undefined },
            }))
        } catch (failure) {
          // A video may be removed while the setup screen is open.
          if (failure instanceof ApiError && failure.status === 404) return []
          throw failure
        } finally {
          if (!signal.aborted) onProgress?.(++completed, videos.length)
        }
      }))
      for (const next of batch) {
        for (const card of next) cards.push(card)
      }
    }
    return cards
  }

  async function loadFavoriteWords() {
    const words = await allPages<Word>(page => api('/wordbook' + query({
      page, size:pageSize, videoId: selected.size === 1 ? scope.videoIds[0] : undefined,
    }), { signal }), signal)
    const cards: PracticeCard[] = []
    for (const word of words) {
      if (!isEnglish(word.language) || !matchesWordFilters(word.entry?.categories.map(category => category.code) ?? [])) continue
      const context = word.contexts.find(item => item.videoId && inScope(item.videoId))
      if (selected.size && !context) continue
      const chinese = word.entry?.senses.map(sense => sense.definitionNative).find(hasChinese) ?? word.customDefinition
      if (!hasChinese(chinese)) continue
      cards.push({
        id: 'word:' + normalizeWord(word.lemma), kind:'word', english:word.lemma, chinese:chinese.trim(),
        alternateEnglish:word.entry?.spellings,
        origin: context?.videoId ? {
          videoId:context.videoId, videoTitle:context.videoTitle || titles.get(context.videoId) || '来源视频',
          startMs:context.startMs, trackId:context.trackId ?? undefined, learningText:context.learningText, nativeText:context.nativeText,
        } : undefined,
      })
    }
    return cards
  }

  async function loadFavoriteLines() {
    const lines = await allPages<FavoriteLine>(
      page => api('/favorite-lines' + query({ page, size:pageSize }), { signal }), signal)
    const cards: PracticeCard[] = []
    for (const line of lines) {
      const { language, learningText, nativeText, videoId, videoTitle, startMs, trackId } = line.snapshot
      if (!isEnglish(language) || !learningText.trim() || !hasChinese(nativeText) || !inScope(videoId)) continue
      cards.push({
        id:'line:' + line.id, kind:'sentence', english:learningText.trim(), chinese:nativeText.trim(),
        origin: videoId && line.videoAvailable ? {
          videoId, videoTitle:videoTitle || titles.get(videoId) || '来源视频', startMs:startMs ?? undefined, trackId:trackId ?? undefined,
        } : undefined,
      })
    }
    return cards
  }
}
