import { describe, expect, it } from 'vitest'
import { onlineShare } from '../../src/features/library/onlineShare'

describe('online video share text',()=>{
  it('extracts the caption, excluding the author and sharing instructions',()=>{
    expect(onlineShare('9.27 复制打开抖音，看看【老师的作品】日常英语  看病篇 #口语 https://v.douyin.com/ABcd/ 复制此链接'))
      .toEqual({title:'日常英语 看病篇',short:true,readTitle:false})
    expect(onlineShare('【口语 · 第二讲-哔哩哔哩】 https://b23.tv/sample'))
      .toEqual({title:'口语 · 第二讲',short:true,readTitle:true})
  })
  it('only offers title lookup for supported public links',()=>{
    expect(onlineShare('https://www.bilibili.com/video/av170001/?p=2')?.readTitle).toBe(true)
    expect(onlineShare('https://vimeo.com/1234/abcde12345')?.readTitle).toBe(false)
    expect(onlineShare('https://player.vimeo.com/video/1234?h=abcde12345')?.readTitle).toBe(false)
    expect(onlineShare('https://b23.tv.example.org/abc')).toBeUndefined()
    expect(onlineShare('https://youtu.be/abcdefghijk')?.readTitle).toBe(true)
  })
})
