export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string, readonly requestId?: string, readonly retryAfterMs = 0) {
    super(message)
  }
}

const prefix = '/api/v1'
export const apiPath = (path: string) => path.startsWith('/') ? prefix + path : prefix + '/' + path

let csrf: { token: string; headerName: string } | null = null
let csrfRequest: Promise<typeof csrf> | null = null
export function resetCsrf() {
  csrf = null
  csrfRequest = null
}

export async function csrfHeaders() {
  if (!csrf) {
    csrfRequest ??= fetch(apiPath('/auth/csrf'), { credentials: 'same-origin' })
      .then(async response => {
        if (!response.ok) throw new Error('获取安全令牌失败，请刷新后重试。')
        return (await response.json()).data
      })
      .finally(() => { csrfRequest = null })
    csrf = await csrfRequest
  }
  return csrf ? { [csrf.headerName]: csrf.token } : {}
}

type Options = Omit<RequestInit, 'body'> & { body?: unknown; announceUnauthorized?: boolean }
type LocalTransport = (path:string, options:Options) => Promise<unknown>
let localTransport:LocalTransport | undefined
export function installLocalTransport(transport:LocalTransport) { localTransport=transport }

export async function api<T = void>(path: string, options: Options = {}, recover = true): Promise<T> {
  if (localTransport) {
    options.signal?.throwIfAborted()
    const result=await localTransport(path,options)
    options.signal?.throwIfAborted()
    return result as T
  }
  const { body, method = 'GET', announceUnauthorized = true, ...init } = options
  const headers = new Headers(init.headers)
  if (!['GET', 'HEAD', 'OPTIONS'].includes(method)) {
    Object.entries(await csrfHeaders()).forEach(([key, value]) => headers.set(key, value))
  }
  const raw = body instanceof Blob || body instanceof FormData || typeof body === 'string'
  if (body != null && !raw) headers.set('Content-Type', 'application/json')
  const response = await fetch(apiPath(path), { ...init, credentials: 'same-origin', method, headers,
    body: body == null ? undefined : raw ? body : JSON.stringify(body) })
  if (response.status === 204) return undefined as T
  const isJson = response.headers.get('content-type')?.includes('json')
  const result = isJson ? await response.json() : null
  if (!response.ok) {
    if (recover && response.status === 403 && ['CSRF_INVALID', 'ACCESS_DENIED'].includes(result?.code)) {
      resetCsrf()
      return api<T>(path, options, false)
    }
    if (announceUnauthorized && response.status === 401 && !path.startsWith('/auth/')) window.dispatchEvent(new Event('session-expired'))
    const hint = response.headers.get('Retry-After')?.trim()
    const delay = hint ? (/^\d+$/.test(hint) ? Number(hint)*1000 : Date.parse(hint)-Date.now()) : 0
    throw new ApiError(response.status, result?.code ?? 'NETWORK_ERROR', result?.message ?? '操作未完成，请重试。', result?.requestId, delay > 0 ? delay : 0)
  }
  return (isJson ? (result?.data ?? (result && 'data' in result ? null : result)) : await response.text()) as T
}

export function query(values: Record<string, string | number | boolean | null | undefined>) {
  const search = new URLSearchParams()
  Object.entries(values).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') search.append(key, String(value))
  })
  return search.size ? '?' + search.toString() : ''
}

export const errorText = (error: unknown) => error instanceof Error ? error.message : '操作未完成，请重试。'
