import { describe, expect, it } from 'vitest'
import { strToU8, zipSync } from 'fflate'
import { importReadingFile } from '../../src/features/reading/import'
import { readMarkdown } from '../../src/features/reading/import/markdown'
import { escapeHtml, safeLink, styled } from '../../src/features/reading/import/format'

describe('reading document conversion', () => {
  it('keeps the complete heading hierarchy and inline emphasis in Markdown', async () => {
    const body = Array.from({length:6},(_,i)=>'#'.repeat(i+1)+' Level '+(i+1)).join('\n\n')
      + '\n\n**word** *text* <u>example</u> ++underline++ ==**highlight**== ~~out~~'
    const result = await importReadingFile(new File([body],'初学者.笔记.MARKDOWN'))
    expect(result.title).toBe('初学者.笔记')
    expect(result.format).toBe('MD')
    for (let i=1;i<=6;i++) expect(result.html).toContain('<h'+i+'>Level '+i+'</h'+i+'>')
    expect(result.html).toContain('<strong>word</strong> <em>text</em> <u>example</u> <u>underline</u>')
    expect(result.html).toContain('<mark data-color="#fff09a"><strong>highlight</strong></mark>')
    expect(result.html).toContain('<s>out</s>')
  })

  it('imports editable inline, display and fenced formulas without touching code or currency', () => {
    const html=readMarkdown([
      'The mean is $\\frac{a+b}{2}$ and \\(x < y\\).',
      '$$\n\\sqrt{xy}\n$$',
      '~~~math\nx^2 + y^2\n~~~',
      'The price is $2 or $3.50. '+String.fromCharCode(96)+'$raw$ ==literal=='+String.fromCharCode(96),
    ].join('\n\n'))
    expect(html).toContain('data-latex="\\frac{a+b}{2}"')
    expect(html).toContain('data-latex="x &lt; y"')
    expect(html).toContain('data-latex="\\sqrt{xy}" data-display="true"')
    expect(html).toContain('data-latex="x^2 + y^2" data-display="true"')
    expect(html).toContain('The price is $2 or $3.50.')
    expect(html).toContain('<code>$raw$ ==literal==</code>')
  })

  it('preserves lists, blockquotes, and tables, dropping external images and unsafe attributes', async () => {
    const result=await importReadingFile(new File([
      '> <script>alert(1)</script>\n\n- [safe](https://example.org/)\n- ![图示](https://example.invalid/track)\n\n',
      '|Word|Meaning|\n|---|---|\n|Light|光|\n\n<u onclick="doIt()">click</u>',
    ],'exercise.md'))
    expect(result.html).toContain('<blockquote>')
    expect(result.html).toContain('<ul>')
    expect(result.html).toContain('<td>光</td>')
    expect(result.html).toContain('<a href="https://example.org/">safe</a>')
    expect(result.html).toContain('图示')
    expect(result.html).not.toMatch(/<script|<u onclick|<img|example.invalid/)
    expect(result.warnings).toHaveLength(1)
  })

  it('treats text as plain text and supports UTF-16, line breaks, and Chinese', async () => {
    const bytes=Buffer.from('\uFEFF清晨\r\n\r\n<b>a&b</b>','utf16le')
    const result=await importReadingFile(new File([bytes],'正文.txt'))
    expect(result.format).toBe('TXT')
    expect(result.html).toBe('<p>清晨</p><p></p><p>&lt;b&gt;a&amp;b&lt;/b&gt;</p>')
  })

  it('rejects unsupported, empty, corrupted and unsafe document packages', async () => {
    await expect(importReadingFile(new File(['old'],'text.doc'))).rejects.toThrow(/docx/)
    await expect(importReadingFile(new File([],'empty.txt'))).rejects.toThrow(/为空/)
    await expect(importReadingFile(new File(['   \n'],'empty.md'))).rejects.toThrow(/正文/)
    await expect(importReadingFile(new File(['not a zip'],'bad.docx'))).rejects.toThrow(/Word/)
    const data=zipSync({'word/document.xml':strToU8('<!DOCTYPE doc SYSTEM "file:///secret"><doc/>')})
    await expect(importReadingFile(new File([data],'bad.docx'))).rejects.toThrow(/外部声明/)
  })

  it('escapes document text and restricts imported colors and links', () => {
    expect(styled(escapeHtml('<body>'),{bold:true,highlight:'#bada55',underline:true}))
      .toBe('<mark data-color="#bada55"><u><strong>&lt;body&gt;</strong></u></mark>')
    expect(styled('abc',{highlight:'red" onclick="alert(1)',color:'url(test)'})).toBe('abc')
    expect(safeLink('javascript:alert(1)')).toBe('')
    expect(safeLink('file:///tmp/a.txt')).toBe('')
  })
})

