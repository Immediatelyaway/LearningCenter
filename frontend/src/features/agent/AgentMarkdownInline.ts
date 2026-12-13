import { defineComponent, h, type VNodeChild } from 'vue'
import { RouterLink } from 'vue-router'
import { parseMarkdownInline, type MarkdownInline } from './agentMarkdown'

function renderPart(part: MarkdownInline): VNodeChild {
  switch (part.kind) {
    case 'text': return part.text
    case 'code': return h('code',part.text)
    case 'strong':
    case 'em': return h(part.kind,part.children.map(renderPart))
    case 'link': {
      const children=part.children.map(renderPart)
      return part.href.startsWith('/')
        ? h(RouterLink,{to:part.href},()=>children)
        : h('a',{href:part.href,target:'_blank',rel:'noopener noreferrer'},children)
    }
  }
}

export default defineComponent({
  name:'AgentMarkdownInline',
  props:{text:{type:String,required:true}},
  setup(props) {
    return ()=>parseMarkdownInline(props.text).map(renderPart)
  },
})
