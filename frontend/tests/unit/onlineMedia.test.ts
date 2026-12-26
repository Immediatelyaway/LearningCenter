import { describe, expect, it } from 'vitest'
import { originalAt, recognitionWindow } from '../../src/features/study/onlineMedia'

describe('在线音频时间校准', () => {
  const clip = { audio:new Blob(), ms:12000, skipStart:'1.25', skipEnd:'00:00.750' }
  it('开头校准只移动音频选区，不推迟视频字幕', () => {
    expect(recognitionWindow(clip,'00:45')).toEqual({ start:45000, end:55000, skip:1250 })
    expect(recognitionWindow(clip,'0')).toEqual({ start:0, end:10000, skip:1250 })
  })
  it('支持跨小时和临界时长', () => {
    expect(recognitionWindow({...clip,ms:3600000,skipStart:'0',skipEnd:'0'},'1:03:00')?.end).toBe(7380000)
    expect(recognitionWindow({...clip,ms:3000},'00:00')?.end).toBe(1000)
  })
  it('阻止错误时间、超过视频上限或截去过多', () => {
    for (const start of ['','-1','Infinity','00:60','168:00:00']) expect(recognitionWindow(clip,start)).toBeUndefined()
    for (const skipEnd of ['10','12','-2','1:60']) expect(recognitionWindow({...clip,skipEnd},'2')).toBeUndefined()
  })
  it('链接跳转保留分集和分享码', () => {
    const bili='https://www.bilibili.com/video/av1234/?p=2'
    expect(originalAt(bili, 45678)).toBe(bili+'&t=45')
    expect(originalAt('https://vimeo.com/2345/abcd123456',13000)).toBe('https://vimeo.com/2345/abcd123456#t=13s')
    expect(originalAt('https://www.youtube.com/watch?v=abcdef01234',63000)).toMatch(/&t=63$/)
  })
  it('短链接与不支持跳转的平台保持原样', () => {
    for (const url of ['https://b23.tv/abc','https://www.douyin.com/video/7355012345678901256']) {
      expect(originalAt(url,15000)).toBe(url)
      expect(originalAt(url,NaN)).toBe(url)
    }
  })
})
