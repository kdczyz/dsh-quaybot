import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import http from 'node:http'
import net from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import {
  classifyMediaPayload,
  createGatewayAgent,
  decodeBinFrame,
  dropStaleMediaFrames,
  encodeBinFrame,
  shedCongestedDshvVideo,
} from '../src/core/gateway-agent.mjs'
import { collectLanEndpoints, startLanDirectServer } from '../src/core/lan-direct.mjs'
import {
  LAN_HEADER,
  RELAY_HEADER,
  createByteRateLimiter,
  isAllowedLanPeer,
  resolveTransportMode,
} from '../src/core/transport-policy.mjs'
import { createAgentBridge } from '../src/core/agent-bridge.mjs'
import { createEdge } from '../src/core/proxy.mjs'
import { KeyRing, keyRingPath } from '../src/core/keys.mjs'
import { SessionStore } from '../src/core/sessions.mjs'
import { ConnectPassword } from '../src/core/password.mjs'
import { CredentialStore } from '../src/core/credentials.mjs'
import { DEFAULTS } from '../src/core/config.mjs'
import {
  FRAME_CLOSE,
  FRAME_CONTROL,
  FRAME_DATA,
  FrameDecoder,
  PROTO_VERSION_V2,
  encodeLengthPrefixed,
  frameAadExtra,
  newSessionId,
  openFrame,
  sealFrame,
} from '../src/core/crypto.mjs'
import { acceptUpgrade, connectWebSocket } from '../src/core/ws.mjs'
import { acceptUpgrade as acceptRelayUpgrade } from '../relay-server/src/ws.mjs'
import { HostScreenBridge } from '../modules/host-screen/host/bridge.js'
import { FallbackHostScreenDaemon, buildVideoFramePacket } from '../modules/host-screen/host/fallback-daemon.js'
import { MSG_TYPE, buildCtrlJsonPacket, buildDshvPacket, parseDshvPacket } from '../modules/host-screen/host/protocol.js'

const WS_BIN = 0x21

function makeTempDir(prefix) {
  return mkdtempSync(join(tmpdir(), prefix))
}

function dsh1({ full }) {
  const header = Buffer.from(JSON.stringify({ type: 'frame', full, tiles: [] }))
  const out = Buffer.alloc(8 + header.length)
  out.write('DSH1')
  out.writeUInt32LE(header.length, 4)
  header.copy(out, 8)
  return out
}

function mediaItem(bridgeId, payload) {
  return {
    bin: true,
    data: encodeBinFrame(WS_BIN, { id: bridgeId }, payload),
    bridgeId,
    keyframe: classifyMediaPayload(payload).keyframe,
  }
}

function decodeE2eFrames(rawBuf, session) {
  const decoder = new FrameDecoder({ maxFrameBytes: 64 * 1024 * 1024 })
  const frames = decoder.push(rawBuf)
  const aad = frameAadExtra('s2c', session.tunnelId)
  let meta = null
  const chunks = []
  let close = null
  for (const frame of frames) {
    const opened = openFrame({ key: session.keys.s2c, sid: session.sid, frame, aadExtra: aad })
    if (opened.type === FRAME_CONTROL) meta = JSON.parse(opened.plaintext.toString('utf8'))
    else if (opened.type === FRAME_DATA) chunks.push(opened.plaintext)
    else if (opened.type === FRAME_CLOSE) close = JSON.parse(opened.plaintext.toString('utf8'))
  }
  return { meta, body: Buffer.concat(chunks), close }
}

async function sendE2eRequest({ port, session, envelope, headers = {} }) {
  const aad = frameAadExtra('c2s', session.tunnelId)
  const frame = sealFrame({
    key: session.keys.c2s,
    sid: session.sid,
    seq: session.c2sSeq++,
    type: FRAME_DATA,
    plaintext: Buffer.from(JSON.stringify(envelope)),
    aadExtra: aad,
  })
  const wire = encodeLengthPrefixed(frame)
  const res = await fetch(`http://127.0.0.1:${port}/__dsh/e2e`, {
    method: 'POST',
    headers: {
      'content-type': 'application/octet-stream',
      cookie: `dshr_sid=${session.sidB64}`,
      ...headers,
    },
    body: wire,
  })
  const raw = Buffer.from(await res.arrayBuffer())
  assert.equal(res.status, 200)
  return decodeE2eFrames(raw, session)
}

test('media latency helpers distinguish DSH1/DSHV and shed only stale/congested frames', () => {
  assert.deepEqual(classifyMediaPayload(dsh1({ full: true })), { kind: 'dsh1', keyframe: true })
  assert.deepEqual(classifyMediaPayload(dsh1({ full: false })), { kind: 'dsh1', keyframe: false })
  const key = buildVideoFramePacket({ seq: 1, keyframe: true, hasConfig: true, data: Buffer.from([0, 0, 0, 1, 0x65]) })
  const delta = buildVideoFramePacket({ seq: 2, keyframe: false, data: Buffer.from([0, 0, 0, 1, 0x41]) })
  assert.deepEqual(classifyMediaPayload(key), { kind: 'dshv', keyframe: true })
  assert.deepEqual(classifyMediaPayload(delta), { kind: 'dshv', keyframe: false })
  assert.equal(classifyMediaPayload(Buffer.from('DSHK\0\0\0\0')).kind, 'keepalive')

  const q1 = [
    mediaItem('b1', dsh1({ full: true })),
    mediaItem('b1', dsh1({ full: false })),
    mediaItem('b1', buildVideoFramePacket({ seq: 1, keyframe: true, data: Buffer.from([1]) })),
    mediaItem('b1', buildVideoFramePacket({ seq: 2, keyframe: false, data: Buffer.from([2]) })),
    mediaItem('b2', dsh1({ full: true })),
  ]
  assert.equal(dropStaleMediaFrames(q1, 'b1', classifyMediaPayload(dsh1({ full: false }))).dropped, 0)
  assert.equal(dropStaleMediaFrames(q1, 'b1', classifyMediaPayload(dsh1({ full: true }))).dropped, 1)
  assert.equal(dropStaleMediaFrames(q1, 'b1', classifyMediaPayload(buildVideoFramePacket({ seq: 4, keyframe: true, data: Buffer.from([4]) }))).dropped, 2)
  assert.equal(q1.some((x) => x.bridgeId === 'b2'), true)

  const q2 = [
    mediaItem('b1', buildVideoFramePacket({ seq: 1, keyframe: false, data: Buffer.from([1]) })),
    mediaItem('b1', buildCtrlJsonPacket(2, { type: 'pong', t: 1 })),
    mediaItem('b1', buildVideoFramePacket({ seq: 3, keyframe: true, data: Buffer.from([3]) })),
    mediaItem('b1', buildVideoFramePacket({ seq: 4, keyframe: false, data: Buffer.from([4]) })),
    mediaItem('other', buildDshvPacket(MSG_TYPE.VIDEO_FRAME, 0, 1, Buffer.alloc(8))),
  ]
  const shed = shedCongestedDshvVideo(q2, 'b1')
  assert.equal(shed.keptKeyframe, true)
  assert.equal(shed.dropped, 2)
  assert.deepEqual(
    q2.filter((x) => x.bridgeId === 'b1').map((x) => classifyMediaPayload(decodeBinFrame(x.data).payload)),
    [{ kind: 'dshv-ctrl', keyframe: true }, { kind: 'dshv', keyframe: true }],
  )
})

test('lan-direct excludes bridge100, strips spoofed relay header, and stamps x-dsh-via-lan', async () => {
  const endpoints = collectLanEndpoints(50189, {
    interfaces: {
      en0: [{ address: '192.168.1.173', internal: false, cidr: '192.168.1.173/24' }],
      bridge100: [{ address: '192.168.64.1', internal: false, cidr: '192.168.64.1/24' }],
      utun5: [{ address: '198.18.0.1', internal: false, cidr: '198.18.0.1/15' }],
      lo0: [{ address: '127.0.0.1', internal: true, cidr: '127.0.0.1/8' }],
    },
  })
  assert.equal(endpoints.length, 1)
  assert.equal(endpoints[0].ip, '192.168.1.173')
  assert.equal(isAllowedLanPeer('127.0.0.1'), true)
  assert.equal(isAllowedLanPeer('::ffff:192.168.1.8'), true)
  assert.equal(isAllowedLanPeer('8.8.8.8'), false)

  assert.equal(resolveTransportMode({ headers: { [LAN_HEADER]: '1', [RELAY_HEADER]: '1' }, socket: { remoteAddress: '127.0.0.1' } }), 'relay')
  assert.equal(resolveTransportMode({ headers: { [LAN_HEADER]: '1' }, socket: { remoteAddress: '192.168.1.9' } }), 'lan')

  let seenHeaders = null
  const upstream = http.createServer((req, res) => {
    seenHeaders = { ...req.headers }
    if (req.url === '/__dsh/health') {
      res.writeHead(200, { 'content-type': 'application/json' })
      res.end(JSON.stringify({ ok: true }))
      return
    }
    res.writeHead(200, { 'content-type': 'application/json' })
    res.end(JSON.stringify({ mode: resolveTransportMode(req) }))
  })
  await new Promise((r) => upstream.listen(0, '127.0.0.1', r))
  const lan = await startLanDirectServer({ localPort: upstream.address().port, listenPort: 0, hostId: 'acct/remote1', logger: { log() {}, warn() {} } })
  try {
    const healthRes = await fetch(`http://127.0.0.1:${lan.port}/__dsh/health`)
    const healthJson = await healthRes.json()
    assert.equal(healthJson.viaLan, true)
    assert.equal(healthJson.lanUnlimited, true)
    assert.equal(healthJson.hostId, 'acct/remote1')

    const e2eRes = await fetch(`http://127.0.0.1:${lan.port}/__dsh/e2e`, {
      method: 'POST',
      headers: { [RELAY_HEADER]: '1' },
      body: '{}',
    })
    const e2eJson = await e2eRes.json()
    assert.equal(e2eJson.mode, 'lan')
    assert.equal(seenHeaders[LAN_HEADER], '1')
    assert.equal(seenHeaders[RELAY_HEADER], undefined)
  } finally {
    await lan.close()
    await new Promise((r) => upstream.close(r))
  }
})

test('gateway-agent persists bound lanPort to status file and tags relay traffic with x-dsh-via-relay', async () => {
  const dir = makeTempDir('acd-gw-lan-')
  const statusPath = join(dir, 'gateway-agent-status.json')
  let relayCapturedHeaders = null
  const localSrv = http.createServer((req, res) => {
    if (req.headers['x-forwarded-host'] === 'relay.test') {
      relayCapturedHeaders = { ...req.headers }
    }
    res.writeHead(200, { 'content-type': 'application/json' })
    res.end(JSON.stringify({ ok: true }))
  })
  await new Promise((r) => localSrv.listen(0, '127.0.0.1', r))

  const relaySrv = http.createServer((req, res) => {
    res.writeHead(200, { 'content-type': 'application/json' })
    res.end(JSON.stringify({ ok: true }))
  })
  let agentWs = null
  relaySrv.on('upgrade', (req, socket, head) => {
    const ws = acceptRelayUpgrade(req, socket, head)
    if (!ws) return
    if (req.headers['x-agent-lane'] === 'rt' && !agentWs) {
      agentWs = ws
      ws.sendBinary(encodeBinFrame(0x01, {
        id: 'r1',
        method: 'GET',
        path: '/__dsh/health',
        headers: { [LAN_HEADER]: '1', host: 'relay.test' },
      }, Buffer.alloc(0)))
    }
  })
  await new Promise((r) => relaySrv.listen(0, '127.0.0.1', r))

  const agent = createGatewayAgent({
    gatewayUrl: `http://127.0.0.1:${relaySrv.address().port}`,
    candidateUrls: [`http://127.0.0.1:${relaySrv.address().port}`],
    hostId: 'acct/remote1',
    secret: 'test-secret-0123456789abcdef',
    localPort: localSrv.address().port,
    lanDirect: true,
    lanPort: 0,
    statusPath,
    logger: { log() {}, warn() {}, error() {} },
  })
  try {
    agent.start()
    const deadline = Date.now() + 3000
    let st = null
    while (Date.now() < deadline) {
      try {
        const parsed = JSON.parse(readFileSync(statusPath, 'utf8'))
        if (parsed.lanPort > 0 && relayCapturedHeaders) {
          st = parsed
          break
        }
      } catch {}
      await new Promise((r) => setTimeout(r, 30))
    }
    assert.ok(st && st.lanPort > 0, 'expected bound lanPort in gateway-agent-status.json')
    assert.equal(st.lanDirect, true)
    assert.ok(relayCapturedHeaders, 'expected relay request to reach local upstream')
    assert.equal(relayCapturedHeaders[RELAY_HEADER], '1')
    assert.equal(relayCapturedHeaders[LAN_HEADER], undefined)
  } finally {
    agent.stop()
    await new Promise((r) => localSrv.close(r))
    await new Promise((r) => relaySrv.close(r))
    rmSync(dir, { recursive: true, force: true })
  }
})

test('proxy and agent-bridge enforce file limits only on relay, never on LAN (even if envelope spoofs header)', async () => {
  const dir = makeTempDir('acd-fs-policy-')
  const stateDir = join(dir, 'state')
  const sampleFile = join(dir, 'big.bin')
  const sampleBytes = randomBytes(256 * 1024) // 256 KB
  writeFileSync(sampleFile, sampleBytes)

  const policy = {
    relayBitrateKbps: 2000,
    relayFileMaxBytes: 64 * 1024, // 64 KB cap on relay only
    relayFileMaxBps: 512 * 1024, // 512 KB/s on relay only
  }
  const config = structuredClone(DEFAULTS)
  config.home = dir
  config.stateDir = stateDir
  config.listen = { host: '127.0.0.1', port: 0 }
  config.e2e = { ...config.e2e, enabled: true, strict: true }

  const keys = new KeyRing({ statePath: keyRingPath(stateDir), logger: { info() {}, warn() {}, error() {} }, readLegacyIdentity: false })
  const sessions = new SessionStore({ ttlHours: 1, logger: { info() {}, warn() {}, error() {} } })
  const password = new ConnectPassword({ stateDir, logger: { info() {}, warn() {}, error() {} } })
  const credentials = new CredentialStore({ stateDir, logger: { info() {}, warn() {}, error() {} } })
  const bridge = createAgentBridge({
    homeDir: dir,
    getTransportPolicy: () => policy,
    logger: { info() {}, warn() {}, error() {} },
  })
  const edge = createEdge({
    config,
    keys,
    sessions,
    upstream: { ready: false, info: { host: '127.0.0.1', port: 1 }, ensure: async () => {}, onUnauthorized: async () => {} },
    agentBridge: bridge,
    closeAgentBridge: true,
    connectPassword: password,
    credentials,
    getTransportPolicy: () => policy,
    logger: { info() {}, warn() {}, error() {} },
  })
  try {
    const addr = await edge.listen()
    const port = addr.port

    const sid = newSessionId()
    const dk = { c2s: randomBytes(32), s2c: randomBytes(32) }
    const sess = sessions.create({
      sid,
      kid: keys.identity.kid,
      keys: dk,
      protoVersion: PROTO_VERSION_V2,
      tunnelId: keys.tunnelId,
      authMode: 'psk',
      pskKid: 'test',
    })
    const clientSess = { sid, sidB64: sess.sidB64, keys: dk, tunnelId: keys.tunnelId, c2sSeq: 1 }
    // 1. Relay mode rejects 256 KB read (> 64 KB cap) even if envelope tries to spoof x-dsh-via-lan: 1
    const relayRead = await sendE2eRequest({
      port,
      session: clientSess,
      headers: { [RELAY_HEADER]: '1' },
      envelope: {
        m: 'POST',
        p: '/__agent/fs/read',
        h: { [LAN_HEADER]: '1' },
        b: Buffer.from(JSON.stringify({ path: sampleFile })).toString('base64url'),
      },
    })
    assert.equal(relayRead.meta.s, 413)

    // 2. LAN mode allows the same 256 KB read with no cap and marks x-acd-transport: lan
    const lanRead = await sendE2eRequest({
      port,
      session: clientSess,
      headers: { [LAN_HEADER]: '1' },
      envelope: {
        m: 'POST',
        p: '/__agent/fs/read',
        b: Buffer.from(JSON.stringify({ path: sampleFile })).toString('base64url'),
      },
    })
    assert.equal(lanRead.meta.s, 200)
    assert.equal(lanRead.meta.h['x-acd-transport'], 'lan')
    assert.equal(lanRead.body.equals(sampleBytes), true)

    // 3. Relay upload rejects > 64 KB; LAN upload succeeds
    const uploadPayload = Buffer.from(JSON.stringify({
      subdir: 'uploads',
      fileName: 'test.bin',
      dataBase64: sampleBytes.toString('base64'),
    })).toString('base64url')
    const relayUpload = await sendE2eRequest({
      port,
      session: clientSess,
      headers: { [RELAY_HEADER]: '1' },
      envelope: { m: 'POST', p: '/__agent/fs/upload', b: uploadPayload },
    })
    assert.equal(relayUpload.meta.s, 413)

    const lanUpload = await sendE2eRequest({
      port,
      session: clientSess,
      headers: { [LAN_HEADER]: '1' },
      envelope: { m: 'POST', p: '/__agent/fs/upload', b: uploadPayload },
    })
    assert.equal(lanUpload.meta.s, 200)
    assert.equal(JSON.parse(lanUpload.body.toString('utf8')).transport, 'lan')

    // 4. Rate limiter actually throttles positive rate and skips when 0
    const unlimited = createByteRateLimiter(0)
    assert.equal(unlimited.enabled, false)
    const limited = createByteRateLimiter(200_000) // 200 KB/s
    const t0 = Date.now()
    await limited.consume(20_000)
    await limited.consume(20_000)
    assert.ok(Date.now() - t0 >= 80, 'expected relay byte rate limiter to pace transfers')
  } finally {
    sessions.close()
    await edge.close()
    rmSync(dir, { recursive: true, force: true })
  }
})

test('host-screen gives unlimited bitrate on LAN viewers and caps only when a relay viewer is attached', async () => {
  const dir = makeTempDir('acd-hs-policy-')
  let settings = { hostScreen: { enabled: true, fps: 30, bitrateKbps: 0, relayBitrateKbps: 4000 } }
  const receivedCtrl = []
  const fakeDaemon = http.createServer((req, res) => {
    res.writeHead(200, { 'content-type': 'application/json' })
    res.end(JSON.stringify({ ok: true }))
  })
  fakeDaemon.on('upgrade', (req, socket, head) => {
    const ws = acceptUpgrade(req, socket, head)
    if (!ws) return
    ws.on('message', (payload, isText) => {
      if (!isText) return
      try {
        const msg = JSON.parse(payload.toString('utf8'))
        receivedCtrl.push(msg)
        if (msg.type === 'hello') {
          ws.sendBinary(buildCtrlJsonPacket(1, { type: 'hello_ack', width: 1280, height: 720, fps: 30, backend: 'mock' }))
        }
      } catch {}
    })
  })
  await new Promise((r) => fakeDaemon.listen(0, '127.0.0.1', r))
  const fakePort = fakeDaemon.address().port

  const bridge = new HostScreenBridge({
    port: fakePort,
    cacheRoot: dir,
    forceFallback: true,
    getSettings: () => settings,
    saveSettings: async (patch) => { settings = { ...settings, ...patch } },
    logger: { info() {}, warn() {} },
  })
  // Pretend daemon is already listening on fakePort
  bridge._proc = { killed: false, kill() {} }
  bridge.ensureDaemon = async () => fakePort

  const proxySrv = http.createServer()
  proxySrv.on('upgrade', (req, socket, head) => {
    void bridge.handleWsUpgrade({ req, socket, head })
  })
  await new Promise((r) => proxySrv.listen(0, '127.0.0.1', r))
  const wsBase = `ws://127.0.0.1:${proxySrv.address().port}/botmode/api/host-screen/ws`

  try {
    const waitFor = async (predicate, msg, timeoutMs = 2000) => {
      const deadline = Date.now() + timeoutMs
      while (Date.now() < deadline) {
        if (predicate()) return
        await new Promise((r) => setTimeout(r, 15))
      }
      assert.ok(predicate(), msg)
    }

    // 1. LAN viewer joins -> unlimited bitrate
    const lanWs = await connectWebSocket(`${wsBase}?clientId=lan1`, { headers: { [LAN_HEADER]: '1' } })
    const lanInit = await new Promise((resolve) => {
      lanWs.once('message', (payload) => resolve(JSON.parse(parseDshvPacket(payload).payload.toString('utf8'))))
    })
    assert.equal(lanInit.transportMode, 'lan')
    assert.equal(lanInit.bitrateLimited, false)
    assert.equal(lanInit.fpsLimited, false)
    assert.equal(bridge.getState().bitrateLimited, false)
    assert.equal(bridge.getState().fpsLimited, false)
    await waitFor(
      () => receivedCtrl.some((m) => m.type === 'set_bitrate' && m.unlimited === true)
        && receivedCtrl.some((m) => m.type === 'set_fps' && m.unlimited === true),
      'expected unlimited set_bitrate/set_fps for LAN viewer',
    )

    // 2. Relay viewer joins -> relay bitrate cap (4000 kbps) and relay fps cap (30 fps) activate
    receivedCtrl.length = 0
    const relayWs = await connectWebSocket(`${wsBase}?clientId=rel1`, { headers: { [RELAY_HEADER]: '1' } })
    const relayInit = await new Promise((resolve) => {
      relayWs.once('message', (payload) => resolve(JSON.parse(parseDshvPacket(payload).payload.toString('utf8'))))
    })
    assert.equal(relayInit.transportMode, 'relay')
    assert.equal(relayInit.bitrateLimited, true)
    assert.equal(relayInit.effectiveBitrateKbps, 4000)
    assert.equal(relayInit.fpsLimited, true)
    assert.equal(relayInit.effectiveFps, 30)
    await waitFor(
      () => receivedCtrl.some((m) => m.type === 'set_bitrate' && m.unlimited === false && m.kbps === 4000)
        && receivedCtrl.some((m) => m.type === 'set_fps' && m.unlimited === false && m.fps === 30),
      'expected capped set_bitrate/set_fps when relay viewer joins',
    )

    // 3. Relay viewer leaves -> LAN viewer immediately reverts to unlimited bitrate and unlimited fps
    receivedCtrl.length = 0
    relayWs.close(1000, 'bye')
    await waitFor(
      () => bridge.getState().bitrateLimited === false
        && bridge.getState().fpsLimited === false
        && receivedCtrl.some((m) => m.type === 'set_bitrate' && m.unlimited === true)
        && receivedCtrl.some((m) => m.type === 'set_fps' && m.unlimited === true),
      'expected unlimited revert after relay viewer disconnects',
    )

    lanWs.close(1000, 'bye')

    // 4. FallbackHostScreenDaemon supports unlimitedBitrate & unlimitedFps without 20 Mbps / 60 fps clamps
    const fb = new FallbackHostScreenDaemon({ source: 'synthetic', fps: 0, unlimitedFps: true, bitrateKbps: 0, unlimitedBitrate: true })
    assert.equal(fb.unlimitedBitrate, true)
    assert.equal(fb.bitrateKbps, 0)
    assert.equal(fb.unlimitedFps, true)
    assert.equal(fb.fps, 0)
  } finally {
    await bridge.shutdown()
    await new Promise((r) => proxySrv.close(r))
    await new Promise((r) => fakeDaemon.close(r))
    rmSync(dir, { recursive: true, force: true })
  }
})

test('WebSocket reset without error listener does not crash (src/core and relay-server)', async () => {
  for (const accept of [acceptUpgrade, acceptRelayUpgrade]) {
    const srv = http.createServer()
    let closed = false
    srv.on('upgrade', (req, socket, head) => {
      const conn = accept(req, socket, head)
      if (!conn) return
      conn.on('close', () => { closed = true })
    })
    await new Promise((r) => srv.listen(0, '127.0.0.1', r))
    const key = randomBytes(16).toString('base64')
    const client = net.connect(srv.address().port, '127.0.0.1')
    try {
      await new Promise((resolve, reject) => {
        client.once('connect', resolve)
        client.once('error', reject)
      })
      client.write(
        `GET /ws HTTP/1.1\r\nHost: 127.0.0.1:${srv.address().port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: ${key}\r\nSec-WebSocket-Version: 13\r\n\r\n`,
      )
      await new Promise((resolve) => {
        let buf = ''
        client.on('data', (chunk) => {
          buf += chunk.toString('latin1')
          if (!buf.includes('\r\n\r\n')) return
          client.on('error', () => {})
          client.resetAndDestroy()
          setTimeout(resolve, 40)
        })
      })
      assert.equal(closed, true)
    } finally {
      try { client.destroy() } catch {}
      await new Promise((r) => srv.close(r))
    }
  }
})
