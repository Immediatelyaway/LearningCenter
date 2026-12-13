import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../../src/api/http'
import { importModelRequest } from '../../src/features/reading/import/retry'

describe('document model requests',()=>{
  afterEach(()=>{vi.useRealTimers()})
  it('recovers from a dropped request, a transient provider failure and rate limiting',async()=>{
    vi.useFakeTimers()
    const request=vi.fn().mockRejectedValueOnce(new TypeError('fetch failed'))
      .mockRejectedValueOnce(new ApiError(502,'AI_REMOTE_ERROR','供应商返回 HTTP 503'))
      .mockRejectedValueOnce(new ApiError(502,'AI_RATE_LIMITED','稍后重试'))
      .mockResolvedValueOnce('ok')
    const progress=vi.fn()
    const result=importModelRequest(new AbortController().signal,'第 3 页',progress,request)
    await vi.runAllTimersAsync()
    expect(await result).toBe('ok')
    expect(request).toHaveBeenCalledTimes(4)
    expect(progress).toHaveBeenLastCalledWith('第 3 页 · 正在重试 3 / 3')
  })
  it('does not repeat invalid or denied requests',async()=>{
    for(const error of [new ApiError(502,'AI_REMOTE_ERROR','供应商返回 HTTP 404'),
      new ApiError(502,'AI_AUTH_FAILED','密钥'),new ApiError(502,'AI_QUOTA_EXHAUSTED','额度'),
      new ApiError(502,'AI_MODEL_FORMAT_INVALID','无效结构'),new ApiError(400,'DOCUMENT_MODEL_REQUIRED','模型')]){
      const request=vi.fn().mockRejectedValue(error)
      await expect(importModelRequest(new AbortController().signal,'整理',vi.fn(),request)).rejects.toBe(error)
      expect(request).toHaveBeenCalledOnce()
    }
  })
  it('cancels a pending retry immediately',async()=>{
    vi.useFakeTimers()
    const controller=new AbortController()
    const request=vi.fn().mockRejectedValue(new ApiError(504,'NETWORK_ERROR','超时'))
    const result=importModelRequest(controller.signal,'识别',vi.fn(),request)
    await vi.advanceTimersByTimeAsync(300)
    controller.abort()
    await expect(result).rejects.toMatchObject({name:'AbortError'})
    expect(vi.getTimerCount()).toBe(0)
    expect(request).toHaveBeenCalledOnce()
  })
})
