export const ollamaDownloads = 'https://ollama.com/download'
export const ollamaImportGuide = 'https://docs.ollama.com/import'

export const localModelRecommendations = [
  { id: 'qwen3:4b', size: '2.5 GB', description: '文本对话、词汇讲解和翻译', capabilities: ['TEXT'] },
  { id: 'qwen3-vl:2b-instruct', size: '1.9 GB', description: '轻量图文模型，可测试图片识别', capabilities: ['TEXT', 'VISION'] },
  { id: 'qwen3-vl:4b-instruct', size: '3.3 GB', description: '图文理解与画面辅助字幕识别', capabilities: ['TEXT', 'VISION'] },
  { id: 'qwen3-vl:8b-instruct', size: '6.2 GB', description: '适合内存充足的图文任务', capabilities: ['TEXT', 'VISION'] },
].map(model => ({ ...model, url: 'https://ollama.com/library/' + model.id }))

export type LocalModelRecommendation = typeof localModelRecommendations[number]
