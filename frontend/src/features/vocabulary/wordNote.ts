import type { Word } from '../../types/model'

export function wordNote(word: Word) {
  return [...new Set([word.customDefinition, word.note].filter(Boolean))].join('\n\n')
}
