type WordTag = { code: string; name: string }

const schoolLevels = ['PRIMARY', 'JUNIOR', 'SENIOR']

export function wordTags<T extends WordTag>(categories: readonly T[], preferred: readonly string[] = [], limit = 3) {
  const unique = new Map(categories.map(category => [category.code, category]))
  const tags = [...unique.values()]
  const specificTopic = tags.find(tag => tag.code.startsWith('TOPIC_') && tag.code !== 'TOPIC_DAILY')
  const level = tags.find(tag => tag.code.startsWith('CEFR_'))
    ?? schoolLevels.map(code => unique.get(code)).find(tag => tag !== undefined)
  const candidates = [
    ...preferred.map(code => unique.get(code)),
    tags.find(tag => tag.code.startsWith('PHRASE_') && tag.code !== 'PHRASE_ALL'),
    level,
    tags.find(tag => tag.code.startsWith('DOMAIN_')),
    specificTopic ?? unique.get('TOPIC_DAILY'),
  ]
  const highlights = [...new Set(candidates.filter(tag => tag !== undefined))].slice(0, limit)
  return { highlights, other: tags.filter(tag => !highlights.includes(tag)) }
}

export function wordTagName(tag: WordTag) {
  const cefr = /^CEFR_([ABC][12])$/.exec(tag.code)
  return cefr ? `CEFR ${cefr[1]}` : tag.name
}
