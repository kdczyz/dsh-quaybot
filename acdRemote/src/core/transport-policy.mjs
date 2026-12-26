/**
 * 传输路径策略工具（LAN 直连不限速，仅中继连接受限）。
 *
 * 安全边界：
 *   - `x-dsh-via-relay: 1` 由 gateway-agent 在转发中继流量时强制写入，优先级最高，
 *     防止任何公网中继请求通过伪造 `x-dsh-via-lan: 1` 绕过限速；
 *   - `x-dsh-via-lan: 1` 仅由 lan-direct 在校验对端确为私网/回环地址后写入；
 *   - 本模块仅依赖 Node.js 内置能力，保持零外部依赖。
 */

export const LAN_HEADER = 'x-dsh-via-lan'
export const RELAY_HEADER = 'x-dsh-via-relay'

export const DEFAULT_RELAY_BITRATE_KBPS = 10_000
export const DEFAULT_RELAY_FPS = 30
export const DEFAULT_RELAY_FILE_MAX_BYTES = 32 * 1024 * 1024
export const DEFAULT_RELAY_FILE_MAX_BPS = 8 * 1024 * 1024

/**
 * 兼容旧版原生 dsh-hostscreen 二进制的“无上限码率/帧率”哨兵值：
 * 旧版原生程序会把 set_bitrate 的 kbps clamp 到 [500, 20000]、--fps clamp 到 [5, 60]，
 * 直接发 0 会误降到最小值；搭配 `unlimited: true` 时新版彻底移除上限，旧版则跑满最高档。
 */
export const LAN_UNLIMITED_BITRATE_SENTINEL_KBPS = 500_000
export const LAN_UNLIMITED_FPS_SENTINEL = 240

const LOOPBACK_IP_SET = new Set(['127.0.0.1', '::1'])

function normalizeRemoteIp(raw) {
  let ip = String(raw || '').trim().toLowerCase()
  if (ip.startsWith('::ffff:')) ip = ip.slice('::ffff:'.length)
  const zoneIdx = ip.indexOf('%')
  if (zoneIdx >= 0) ip = ip.slice(0, zoneIdx)
  return ip
}

export function isLoopbackIp(raw) {
  return LOOPBACK_IP_SET.has(normalizeRemoteIp(raw))
}

export function isPrivateLanAddress(raw) {
  const ip = normalizeRemoteIp(raw)
  const m = ip.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/)
  if (m) {
    const nums = m.slice(1).map(Number)
    if (nums.some((n) => n < 0 || n > 255)) return false
    const [a, b] = nums
    return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
  }
  return ip.includes(':') && (ip.startsWith('fc') || ip.startsWith('fd')) && /^[0-9a-f:]+$/.test(ip)
}

export function isAllowedLanPeer(remoteAddress) {
  return isLoopbackIp(remoteAddress) || isPrivateLanAddress(remoteAddress)
}

export function getHeaderValue(headers, name) {
  if (!headers || typeof headers !== 'object') return ''
  const target = String(name || '').toLowerCase()
  for (const [k, v] of Object.entries(headers)) {
    if (k.toLowerCase() !== target) continue
    if (Array.isArray(v)) return String(v[0] ?? '').trim()
    return String(v ?? '').trim()
  }
  return ''
}

export function deleteHeadersCaseInsensitive(headers, names) {
  if (!headers || typeof headers !== 'object') return headers
  const drop = new Set((names || []).map((n) => String(n || '').toLowerCase()))
  for (const k of Object.keys(headers)) {
    if (drop.has(k.toLowerCase())) delete headers[k]
  }
  return headers
}

/**
 * 判定请求所属传输通道：
 *   1. 若带 `x-dsh-via-relay: 1`，一律视为 `relay`（防伪造最高优先级）；
 *   2. 若带 `x-dsh-via-lan: 1`，视为 `lan`；
 *   3. 未打标但来自本地回环套接字（如本机直连代理端口），视为 `lan`；
 *   4. 其他未知来源保守视为 `relay`。
 */
export function resolveTransportMode(req) {
  const headers = req?.headers || {}
  if (getHeaderValue(headers, RELAY_HEADER) === '1') return 'relay'
  if (getHeaderValue(headers, LAN_HEADER) === '1') return 'lan'
  const remote = req?.socket?.remoteAddress || ''
  if (remote && isLoopbackIp(remote)) return 'lan'
  return 'relay'
}

export function isViaLanRequest(req) {
  return resolveTransportMode(req) === 'lan'
}

function normalizeNonNegativeInt(raw, fallback) {
  if (raw === undefined || raw === null || raw === '') return fallback
  const n = Number(raw)
  if (!Number.isFinite(n)) return fallback
  return Math.max(0, Math.round(n))
}

/**
 * 归一化传输限制策略（仅中继生效；0 表示不限制）。
 */
export function normalizeTransportPolicy(raw = {}) {
  const src = raw && typeof raw === 'object' ? raw : {}
  return {
    lanUnlimited: true,
    relayBitrateKbps: normalizeNonNegativeInt(
      src.relayBitrateKbps,
      DEFAULT_RELAY_BITRATE_KBPS,
    ),
    relayFps: normalizeNonNegativeInt(
      src.relayFps,
      DEFAULT_RELAY_FPS,
    ),
    relayFileMaxBytes: normalizeNonNegativeInt(
      src.relayFileMaxBytes,
      DEFAULT_RELAY_FILE_MAX_BYTES,
    ),
    relayFileMaxBps: normalizeNonNegativeInt(
      src.relayFileMaxBps,
      DEFAULT_RELAY_FILE_MAX_BPS,
    ),
  }
}

/**
 * 异步令牌桶字节限速器（仅用于中继文件传输）。
 * maxBytesPerSec <= 0 时零开销直接放行。
 */
export function createByteRateLimiter(maxBytesPerSec) {
  const rate = Number(maxBytesPerSec)
  if (!Number.isFinite(rate) || rate <= 0) {
    return {
      enabled: false,
      rateBps: 0,
      consume: () => Promise.resolve(),
    }
  }
  let nextAllowedAt = Date.now()
  return {
    enabled: true,
    rateBps: rate,
    async consume(byteCount, isAborted = () => false) {
      const bytes = Number(byteCount)
      if (!Number.isFinite(bytes) || bytes <= 0 || isAborted()) return
      const now = Date.now()
      const durationMs = (bytes / rate) * 1000
      const startAt = Math.max(now, nextAllowedAt)
      nextAllowedAt = startAt + durationMs
      const waitMs = Math.ceil(startAt - now)
      if (waitMs <= 1) return
      await new Promise((resolve) => {
        const timer = setTimeout(resolve, waitMs)
        timer.unref?.()
      })
    },
  }
}

export function isFileTransferResponse(reqPath, headers = {}) {
  const p = String(reqPath || '').split('?')[0].toLowerCase()
  if (
    p === '/__agent/fs/read'
    || p.startsWith('/botmode/api/home-files/download')
    || p.startsWith('/botmode/api/home-files/zip')
  ) {
    return true
  }
  const ct = String(getHeaderValue(headers, 'content-type')).toLowerCase()
  if (ct.includes('application/octet-stream')) return true
  const cd = String(getHeaderValue(headers, 'content-disposition')).toLowerCase()
  if (cd.includes('attachment')) return true
  return false
}
