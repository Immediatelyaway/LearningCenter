import { describe, expect, it } from 'vitest'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { createMemoryHistory, createRouter } from 'vue-router'
import AgentMarkdown from '../../src/features/agent/AgentMarkdown.vue'

async function render(text: string) {
  const app=createSSRApp({ render:()=>h(AgentMarkdown,{text}) })
  app.use(createRouter({
    history:createMemoryHistory(),
    routes:[{ path:'/practice', component:{ render:()=>null } }],
  }))
  return renderToString(app)
}

describe('agent Markdown',()=>{
  it('renders separators, emphasis and navigation inside the same report table',async()=>{
    const html=await render([
      '以上完成度基于播放位置。',
      '---',
      '## 建议下一步优先级',
      '',
      '| **优先级** | 行动 |',
      '| :---: | --- |',
      '| 🥇 **最高** | 继续观看 ** 「6. 拿货」 **，已过半 |',
      '| 📝 | 去 [**自我检测**](/practice) 抽题练习 |',
      '',
      '---',
    ].join('\n'))
    expect([...html.matchAll(/<hr/g)]).toHaveLength(2)
    expect(html).toContain('text-align:center;')
    expect(html).toContain('<strong>优先级</strong>')
    expect(html).toContain('<strong>最高</strong>')
    expect(html).toContain('<strong>「6. 拿货」</strong>，已过半')
    expect(html).toMatch(/<a href="\/practice"[^>]*><strong[^>]*>自我检测<\/strong><\/a>/)
  })

  it('keeps nested formatting, escaped pipes and inline code readable',async()=>{
    const html=await render([
      '3. **词组 *例句* 和 `关键字`**',
      '4. ***学习提示***',
      '',
      '| 形式 | 例子 |',
      '| --- | ---: |',
      '| A\\|B | `a|b` |',
    ].join('\n'))
    expect(html).toContain('start="3"')
    expect(html).toContain('<strong>词组 <em>例句</em> 和 <code>关键字</code></strong>')
    expect(html).toContain('<em><strong>学习提示</strong></em>')
    expect(html).toContain('A|B')
    expect(html).toContain('<code>a|b</code>')
    expect(html).toContain('text-align:right;')
  })

  it('keeps partial output readable until the final Markdown arrives',async()=>{
    expect(await render('准备 **复盘这段课程')).toContain('准备 **复盘这段课程')
    expect(await render('准备 **复盘这段课程**')).toContain('准备 <strong>复盘这段课程</strong>')
    const linkText='[自我检测](/pract'
    expect(await render(linkText)).toContain(linkText)
    const html=await render(['```text','**字面内容**','---'].join('\n'))
    expect(html).toMatch(/<code[^>]*>\*\*字面内容\*\*\n---<\/code>/)
  })

  it('keeps raw HTML as text and activates only safe destinations',async()=>{
    const html=await render([
      '<img src=x onerror="alert(1)">',
      '[不安全](javascript:alert(1)) [外部地址](//example.com) [越过页面路径](/practice/..//example.com)',
      '[资料](https://example.com/material) [内部](/practice?round=1)',
    ].join('\n'))
    expect(html).not.toContain('<img')
    expect(html).toContain('&lt;img src=x')
    expect(html).not.toContain('href="javascript:')
    expect(html).not.toContain('href="//')
    expect(html).toMatch(/href="https:\/\/example.com\/material" target="_blank" rel="noopener noreferrer"/)
    expect(html).toContain('href="/practice?round=1"')
  })
})
