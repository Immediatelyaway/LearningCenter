import { expect, test } from 'vitest'
import { splitResources, uploadIssue } from '../../src/features/library/resourceFiles'

test('mixed intake keeps original files and preserves order within each queue', () => {
  const files = ['demo.MP4','a.markdown','b.PDF','notes.DOCX','clip.mkv','unknown.zip','info.md','x.txt'].map(name => ({ name }))
  const { documents, media } = splitResources(files)
  expect(documents).toEqual([files[1], files[2], files[3], files[6], files[7]])
  expect(media).toEqual([files[0], files[4], files[5]])
  expect(media[0]).toBe(files[0])
})

test('media limits do not apply to local document conversion, invalid files are explained', () => {
  expect(uploadIssue({ name: 'book.pdf', size: 20 }, 10)).toBe('')
  expect(uploadIssue({ name: 'clip.mkv', size: 10 }, 10)).toBe('')
  expect(uploadIssue({ name: 'clip.mkv', size: 11 }, 10)).toBe('超出单文件上限')
  expect(uploadIssue({ name: 'a.txt', size: 0 })).toBe('空文件')
  expect(uploadIssue({ name: 'a.mp3', size: 0 })).toBe('空文件')
  expect(uploadIssue({ name: 'a.zip', size: 1 })).toBe('格式不支持')
})
