const labels = new Map<string, string>()
const forms = {
  'n.': ['名词', '名詞', 'noun', 'n'],
  'v.': ['动词', '動詞', 'verb', 'v'],
  'vt.': ['及物动词', '及物動詞', 'transitive verb', 'verb transitive', 'vt', 'v t', 'v tr'],
  'vi.': ['不及物动词', '不及物動詞', 'intransitive verb', 'verb intransitive', 'vi', 'v i', 'v intr'],
  'adj.': ['形容词', '形容詞', 'adjective', 'adj', 'a'],
  'adv.': ['副词', '副詞', 'adverb', 'adv'],
  'pron.': ['代词', '代詞', 'pronoun', 'pron'],
  'prep.': ['介词', '介詞', '前置词', '前置詞', 'preposition', 'prep'],
  'conj.': ['连词', '連詞', 'conjunction', 'conj'],
  'art.': ['冠词', '冠詞', 'article', 'art'],
  'det.': ['限定词', '限定詞', 'determiner', 'det'],
  'aux.': ['助动词', '助動詞', 'auxiliary', 'auxiliary verb', 'aux', 'aux v'],
  'num.': ['数词', '數詞', 'numeral', 'num'],
  'int.': ['感叹词', '感嘆詞', '叹词', '嘆詞', 'interjection', 'int', 'interj'],
  'part.': ['小品词', '小品詞', 'particle', 'part'],
  'phr.': ['短语', '短語', 'phrase', 'phr'],
  'prep. phr.': ['介词短语', '介詞短語', 'prepositional phrase', 'prep phr'],
  'prop. n.': ['专有名词', '專有名詞', 'proper noun', 'prop n'],
  'postp.': ['后置词', '後置詞', 'postposition', 'postp'],
  'abbr.': ['缩写', '縮寫', 'abbreviation', 'abbr'],
  'contr.': ['缩约形式', '縮約形式', 'contraction', 'contr'],
  'pl.': ['复数', '複數', 'plural', 'pl'],
  'pref.': ['前缀', '前綴', 'prefix', 'pref'],
  'suff.': ['后缀', '後綴', 'suffix', 'suff'],
  'infix': ['中缀', '中綴', 'infix'],
  'interfix': ['连接词缀', '連接詞綴', 'interfix'],
  'char.': ['字符', 'character', 'char'],
  'sym.': ['符号', '符號', 'symbol', 'sym'],
  'prov.': ['谚语', '諺語', 'proverb', 'prov'],
}
for (const [label, aliases] of Object.entries(forms)) {
  for (const alias of aliases) labels.set(alias, label)
}
const unspecified = new Set(['', '—', '–', '-', '?', 'unknown', '词性未标明', '詞性未標明', '未标明', '未標明'])

export function formatPartOfSpeech(value: string | null | undefined): string {
  if (!value) return ''
  const result = new Set<string>()
  for (const segment of value.normalize('NFKC').split(/[\/、,;|&兼]+|\s+and\s+/i)) {
    const name = segment.trim()
    const key = name.toLowerCase().replace(/[._\s]+/g, ' ').trim()
    if (!unspecified.has(key)) result.add(labels.get(key) ?? name)
  }
  return [...result].join(' / ')
}
