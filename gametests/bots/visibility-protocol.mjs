// FastPaper - a small Minecraft 26.3 client (protocol 777) for the visibility tests, without dependencies.
//
// minecraft-protocol has no 26.3 support, and joining through ViaBackwards would rewrite the chunk data these tests
// are about, so the packets are read directly. Only what the tests need is decoded: chunks, light, block and
// section updates, block entity data, block events, entities, teleports and respawns. Everything else is skipped.
// The packet ids are the positions in GameProtocols/ConfigurationProtocols; visibility-selftest.mjs compares them.
import net from 'node:net'
import zlib from 'node:zlib'
import { createHash } from 'node:crypto'
import { EventEmitter } from 'node:events'

export const PROTOCOL_VERSION = 777

export const PLAY_CLIENTBOUND = {
  BUNDLE: 0, ADD_ENTITY: 1, BLOCK_DESTRUCTION: 5, BLOCK_ENTITY_DATA: 6, BLOCK_EVENT: 7, BLOCK_UPDATE: 8,
  CHUNK_BATCH_FINISHED: 11, CHUNK_BATCH_START: 12, DISCONNECT: 32, ENTITY_POSITION_SYNC: 35, FORGET_LEVEL_CHUNK: 38,
  GAME_EVENT: 39, KEEP_ALIVE: 45, LEVEL_CHUNK_WITH_LIGHT: 46, LIGHT_UPDATE: 49, LOGIN: 50, MOVE_ENTITY_POS: 54,
  MOVE_ENTITY_POS_ROT: 55, MOVE_ENTITY_ROT: 57, PING: 62, PLAYER_COMBAT_KILL: 69, PLAYER_POSITION: 73,
  REMOVE_ENTITIES: 78, RESPAWN: 84, ROTATE_HEAD: 85, SECTION_BLOCKS_UPDATE: 86, SET_ENTITY_DATA: 101,
  SET_ENTITY_MOTION: 103, SET_EQUIPMENT: 104, START_CONFIGURATION: 120, UPDATE_ATTRIBUTES: 134, UPDATE_MOB_EFFECT: 135
}
export const PLAY_SERVERBOUND = {
  ACCEPT_TELEPORTATION: 0, CHUNK_BATCH_RECEIVED: 11, CLIENT_COMMAND: 12, CLIENT_TICK_END: 13,
  CONFIGURATION_ACKNOWLEDGED: 16, KEEP_ALIVE: 28, MOVE_PLAYER_POS: 30, PLAYER_ABILITIES: 40, PLAYER_ACTION: 41,
  PLAYER_LOADED: 44, PONG: 45
}
export const CONFIG_CLIENTBOUND = { DISCONNECT: 2, FINISH_CONFIGURATION: 3, KEEP_ALIVE: 4, PING: 5, SELECT_KNOWN_PACKS: 15, CODE_OF_CONDUCT: 20 }
export const CONFIG_SERVERBOUND = {
  CLIENT_INFORMATION: 0, FINISH_CONFIGURATION: 3, KEEP_ALIVE: 4, PONG: 5, SELECT_KNOWN_PACKS: 7, ACCEPT_CODE_OF_CONDUCT: 9
}
/** Packets that start with the id of an entity the client must already know. */
const ENTITY_PACKETS = new Set([
  PLAY_CLIENTBOUND.ENTITY_POSITION_SYNC, PLAY_CLIENTBOUND.MOVE_ENTITY_POS, PLAY_CLIENTBOUND.MOVE_ENTITY_POS_ROT,
  PLAY_CLIENTBOUND.MOVE_ENTITY_ROT, PLAY_CLIENTBOUND.ROTATE_HEAD, PLAY_CLIENTBOUND.SET_ENTITY_DATA,
  PLAY_CLIENTBOUND.SET_ENTITY_MOTION, PLAY_CLIENTBOUND.SET_EQUIPMENT, PLAY_CLIENTBOUND.UPDATE_ATTRIBUTES,
  PLAY_CLIENTBOUND.UPDATE_MOB_EFFECT
])

// ---------------------------------------------------------------- buffers
export class Reader {
  constructor (buf, off = 0) { this.b = buf; this.o = off }
  get left () { return this.b.length - this.o }
  u8 () { return this.b.readUInt8(this.o++) }
  i8 () { return this.b.readInt8(this.o++) }
  bool () { return this.u8() !== 0 }
  i16 () { const v = this.b.readInt16BE(this.o); this.o += 2; return v }
  i32 () { const v = this.b.readInt32BE(this.o); this.o += 4; return v }
  i64 () { const v = this.b.readBigInt64BE(this.o); this.o += 8; return v }
  f32 () { const v = this.b.readFloatBE(this.o); this.o += 4; return v }
  f64 () { const v = this.b.readDoubleBE(this.o); this.o += 8; return v }
  bytes (n) {
    if (n < 0 || n > this.left) throw new Error(`need ${n} bytes, ${this.left} left`)
    const v = this.b.subarray(this.o, this.o + n)
    this.o += n
    return v
  }

  varint () {
    let v = 0
    for (let shift = 0; shift < 35; shift += 7) {
      const c = this.u8()
      v |= (c & 127) << shift
      if (!(c & 128)) return v
    }
    throw new Error('varint too long')
  }

  varlong () {
    let v = 0n
    for (let shift = 0n; shift < 70n; shift += 7n) {
      const c = this.u8()
      v |= BigInt(c & 127) << shift
      if (!(c & 128)) return BigInt.asIntN(64, v)
    }
    throw new Error('varlong too long')
  }

  string () { return this.bytes(this.varint()).toString('utf8') }
  uuid () { return this.bytes(16).toString('hex') }
  blockPos () {
    const v = this.i64()
    return { x: Number(v >> 38n), y: Number(BigInt.asIntN(12, v)), z: Number(BigInt.asIntN(26, v >> 12n)) }
  }

  /** A tag without a name, as FriendlyByteBuf#writeNbt sends it. Returns false for the empty (END) tag. */
  skipNbt () {
    const type = this.u8()
    if (type === 0) return false
    this.skipTag(type)
    return true
  }

  skipTag (type) {
    switch (type) {
      case 1: this.bytes(1); break
      case 2: this.bytes(2); break
      case 3: case 5: this.bytes(4); break
      case 4: case 6: this.bytes(8); break
      case 7: this.bytes(this.i32()); break
      case 8: this.bytes(this.b.readUInt16BE((this.o += 2) - 2)); break
      case 9: {
        const inner = this.u8()
        for (let n = this.i32(); n > 0; n--) this.skipTag(inner)
        break
      }
      case 10:
        for (let t = this.u8(); t !== 0; t = this.u8()) {
          this.skipTag(8)
          this.skipTag(t)
        }
        break
      case 11: this.bytes(this.i32() * 4); break
      case 12: this.bytes(this.i32() * 8); break
      default: throw new Error(`unknown nbt tag ${type}`)
    }
  }
}

export class Writer {
  constructor () { this.parts = [] }
  raw (b) { this.parts.push(b); return this }
  fixed (n, method, v) { const b = Buffer.alloc(n); b[method](v); return this.raw(b) }
  u8 (v) { return this.raw(Buffer.from([v & 255])) }
  bool (v) { return this.u8(v ? 1 : 0) }
  i16 (v) { return this.fixed(2, 'writeInt16BE', v) }
  u16 (v) { return this.fixed(2, 'writeUInt16BE', v) }
  i32 (v) { return this.fixed(4, 'writeInt32BE', v) }
  i64 (v) { return this.fixed(8, 'writeBigInt64BE', BigInt.asIntN(64, BigInt(v))) }
  f32 (v) { return this.fixed(4, 'writeFloatBE', v) }
  f64 (v) { return this.fixed(8, 'writeDoubleBE', v) }
  varint (v) {
    const out = []
    v >>>= 0
    while (v > 127) { out.push((v & 127) | 128); v >>>= 7 }
    out.push(v)
    return this.raw(Buffer.from(out))
  }

  varlong (v) {
    const out = []
    v = BigInt.asUintN(64, BigInt(v))
    while (v > 127n) { out.push(Number(v & 127n) | 128); v >>= 7n }
    out.push(Number(v))
    return this.raw(Buffer.from(out))
  }

  string (s) { const b = Buffer.from(s, 'utf8'); return this.varint(b.length).raw(b) }
  byteArray (b) { return this.varint(b.length).raw(b) }
  blockPos (x, y, z) {
    return this.i64((BigInt.asUintN(26, BigInt(x)) << 38n) | (BigInt.asUintN(26, BigInt(z)) << 12n) | BigInt.asUintN(12, BigInt(y)))
  }

  done () { return Buffer.concat(this.parts) }
}

// ---------------------------------------------------------------- chunk format
/** Values packed low bits first into longs, no value crossing a long (SimpleBitStorage). */
export function unpackLongs (r, bits, count) {
  const out = new Int32Array(count)
  const perLong = Math.floor(64 / bits)
  const longs = Math.ceil(count / perLong)
  const data = r.bytes(longs * 8)
  const mask = 2 ** bits - 1
  for (let i = 0; i < count; i++) {
    const at = Math.floor(i / perLong) * 8
    const shift = (i % perLong) * bits
    const lo = data.readUInt32BE(at + 4)
    if (shift + bits <= 32) out[i] = (lo >>> shift) & mask
    else {
      const hi = data.readUInt32BE(at)
      out[i] = shift >= 32 ? (hi >>> (shift - 32)) & mask : ((lo >>> shift) | (hi << (32 - shift))) & mask
    }
  }
  return out
}

/** PalettedContainer: `linearMax` is the largest bit count that still has a palette (8 for blocks, 3 for biomes). */
export function readContainer (r, count, linearMax) {
  const bits = r.u8()
  if (bits === 0) return { bits, palette: [r.varint()], indices: null }
  let palette = null
  if (bits <= linearMax) {
    palette = Array.from({ length: r.varint() }, () => r.varint())
  }
  return { bits, palette, indices: unpackLongs(r, bits, count) }
}

/** The sections of a chunk packet: `cells` is one state id for a uniform section, else 4096 ids indexed y<<8|z<<4|x. */
export function readSections (buf) {
  const r = new Reader(buf)
  const sections = []
  while (r.left > 0) {
    const nonEmpty = r.i16()
    const fluid = r.i16()
    const { bits, palette, indices } = readContainer(r, 4096, 8)
    readContainer(r, 64, 3)
    let cells
    if (indices === null) cells = palette[0]
    else if (palette === null) cells = indices
    else {
      cells = indices
      for (let i = 0; i < 4096; i++) {
        if (cells[i] >= palette.length) throw new Error(`palette index ${cells[i]} of ${palette.length}`)
        cells[i] = palette[cells[i]]
      }
    }
    sections.push({ nonEmpty, fluid, bits, palette, cells })
  }
  return sections
}

const LIGHT_DATA = 'data'
const LIGHT_EMPTY = 'empty'

/** Light per layer: entry i is 'data', 'empty' or undefined (not sent) for section minSection - 1 + i. */
export function readLight (r) {
  const bitSet = () => {
    const b = r.bytes(r.varint())
    const out = []
    for (let i = 0; i < b.length * 8; i++) if (b[i >> 3] >> (i & 7) & 1) out.push(i)
    return out
  }
  const skyMask = bitSet()
  const blockMask = bitSet()
  const emptySky = bitSet()
  const emptyBlock = bitSet()
  const layers = mask => {
    const n = r.varint()
    if (n !== mask.length) throw new Error(`${n} light arrays for ${mask.length} sections`)
    for (let i = 0; i < n; i++) {
      const len = r.varint()
      if (len !== 2048) throw new Error(`light array of ${len} bytes`)
      r.bytes(len)
    }
  }
  layers(skyMask)
  layers(blockMask)
  const light = { sky: [], block: [] }
  for (const i of emptySky) light.sky[i] = LIGHT_EMPTY
  for (const i of emptyBlock) light.block[i] = LIGHT_EMPTY
  for (const i of skyMask) light.sky[i] = LIGHT_DATA
  for (const i of blockMask) light.block[i] = LIGHT_DATA
  return light
}

export function readChunkPacket (r) {
  const cx = r.i32()
  const cz = r.i32()
  for (let n = r.varint(); n > 0; n--) { // heightmaps
    r.varint()
    r.bytes(r.varint() * 8)
  }
  const sections = readSections(r.bytes(r.varint()))
  const blockEntities = []
  for (let n = r.varint(); n > 0; n--) {
    const xz = r.u8()
    const y = r.i16()
    r.varint()
    r.skipNbt()
    blockEntities.push({ x: cx * 16 + (xz >> 4), y, z: cz * 16 + (xz & 15) })
  }
  const light = readLight(r)
  if (r.left !== 0) throw new Error(`${r.left} bytes left after chunk ${cx},${cz}`)
  return { cx, cz, sections, blockEntities, light }
}

// ---------------------------------------------------------------- the client's copy of the world
const DIMENSION_MIN_Y = { 'minecraft:overworld': -64, 'minecraft:the_nether': 0, 'minecraft:the_end': 0 }
export const chunkKey = (cx, cz) => `${cx},${cz}`
export const cellKey = (x, y, z) => `${x},${y},${z}`

export class ClientWorld {
  constructor (dimension = 'minecraft:overworld') { this.reset(dimension) }

  reset (dimension) {
    this.dimension = dimension
    this.minY = DIMENSION_MIN_Y[dimension] ?? -64
    this.chunks = new Map()
    this.blockEntities = new Set()
    this.entities = new Map()
  }

  loadChunk (packet) {
    this.unloadChunk(packet.cx, packet.cz)
    this.chunks.set(chunkKey(packet.cx, packet.cz), { cx: packet.cx, cz: packet.cz, sections: packet.sections.map(s => s.cells) })
    for (const be of packet.blockEntities) this.blockEntities.add(cellKey(be.x, be.y, be.z))
  }

  unloadChunk (cx, cz) {
    if (!this.chunks.delete(chunkKey(cx, cz))) return
    for (const key of this.blockEntities) {
      const [x, , z] = key.split(',').map(Number)
      if (x >> 4 === cx && z >> 4 === cz) this.blockEntities.delete(key)
    }
  }

  chunk (cx, cz) { return this.chunks.get(chunkKey(cx, cz)) }

  /** The cells of a section (one id or 4096 ids), or undefined outside the loaded chunks and the build height. */
  section (sx, sy, sz) { return this.chunk(sx, sz)?.sections[sy - (this.minY >> 4)] }

  /** State id the client has at a cell, or -1 when it has no data there. */
  get (x, y, z) {
    const cells = this.section(x >> 4, y >> 4, z >> 4)
    if (cells === undefined) return -1
    return typeof cells === 'number' ? cells : cells[(y & 15) << 8 | (z & 15) << 4 | (x & 15)]
  }

  set (x, y, z, id) {
    const chunk = this.chunk(x >> 4, z >> 4)
    const index = (y - this.minY) >> 4
    if (!chunk || chunk.sections[index] === undefined) return false
    let cells = chunk.sections[index]
    if (typeof cells === 'number') {
      if (cells === id) return true
      cells = chunk.sections[index] = new Int32Array(4096).fill(cells)
    }
    const at = (y & 15) << 8 | (z & 15) << 4 | (x & 15)
    // A client drops the block entity when the block under it is replaced.
    if (cells[at] !== id) this.blockEntities.delete(cellKey(x, y, z))
    cells[at] = id
    return true
  }
}

// ---------------------------------------------------------------- connection
export function offlineUuid (name) {
  const h = createHash('md5').update('OfflinePlayer:' + name).digest()
  h[6] = (h[6] & 0x0f) | 0x30
  h[8] = (h[8] & 0x3f) | 0x80
  return h
}

/**
 * Joins an offline-mode server and keeps `world` up to date.
 *
 * Events: 'position' (teleported by the server), 'chunk' (decoded chunk packet), 'light' ({cx, cz, light}),
 * 'touch' ({type, x, y, z}: any packet naming a block position, or an unknown entity id for type 'entity'),
 * 'change' (the world copy changed), 'dimension', 'end' (reason).
 */
export class Client extends EventEmitter {
  constructor ({ host = '127.0.0.1', port, username, viewDistance = 10 }) {
    super()
    Object.assign(this, { host, port, username, viewDistance })
    this.world = new ClientWorld()
    this.state = 'login'
    this.threshold = -1
    this.pos = null
    this.eyeHeight = 1.62
    this.entityId = -1
    this.seenEntities = new Set()
    this.lastChange = 0
    this.lastError = null
    this.batches = 0
    this.traffic = new Map() // packet name -> {packets, raw, wire}
    this.pending = Buffer.alloc(0)
  }

  connect (timeoutMs = 30_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => this.fail(new Error('timed out while joining')), timeoutMs)
      const settle = (fn, v) => { clearTimeout(timer); fn(v) }
      this.once('position', () => settle(resolve, this))
      this.once('end', reason => settle(reject, new Error(`${this.username}: ${reason}`)))
      this.socket = net.connect({ host: this.host, port: this.port }, () => {
        this.socket.setNoDelay(true)
        this.send(0, new Writer().varint(PROTOCOL_VERSION).string(this.host).u16(this.port).varint(2))
        this.send(0, new Writer().string(this.username).raw(offlineUuid(this.username)))
      })
      this.socket.on('data', d => this.receive(d))
      this.socket.on('error', e => this.fail(e))
      this.socket.on('close', () => this.fail(new Error('connection closed by the server')))
    })
  }

  fail (error) {
    if (this.lastError) return
    this.lastError = error
    clearInterval(this.ticker)
    this.socket?.destroy()
    this.emit('end', error.message)
  }

  close () {
    this.lastError ??= new Error('closed')
    clearInterval(this.ticker)
    this.socket?.destroy()
  }

  send (id, writer = new Writer()) {
    if (this.lastError) throw this.lastError
    let body = Buffer.concat([new Writer().varint(id).done(), writer.done()])
    if (this.threshold >= 0) {
      body = body.length >= this.threshold
        ? new Writer().varint(body.length).raw(zlib.deflateSync(body)).done()
        : new Writer().varint(0).raw(body).done()
    }
    this.socket.write(new Writer().varint(body.length).raw(body).done())
  }

  receive (data) {
    this.pending = this.pending.length ? Buffer.concat([this.pending, data]) : data
    let offset = 0
    while (!this.lastError) {
      let length = 0
      let at = offset
      let complete = false
      for (let shift = 0; at < this.pending.length && shift < 21; shift += 7) {
        const c = this.pending[at++]
        length |= (c & 127) << shift
        if (!(c & 128)) { complete = true; break }
      }
      if (!complete || this.pending.length - at < length) break
      const frame = this.pending.subarray(at, at + length)
      offset = at + length
      try {
        this.frame(frame, offset - at)
      } catch (e) {
        this.fail(new Error(`cannot read a ${this.state} packet: ${e.stack}`))
      }
    }
    this.pending = this.pending.subarray(offset)
  }

  frame (frame, wire) {
    let body = frame
    if (this.threshold >= 0) {
      const r = new Reader(frame)
      const size = r.varint()
      body = r.bytes(r.left)
      if (size > 0) {
        body = zlib.inflateSync(body)
        if (body.length !== size) throw new Error(`inflated ${body.length} of ${size} bytes`)
      }
    }
    const r = new Reader(body)
    const id = r.varint()
    if (this.state === 'login') this.login(id, r)
    else if (this.state === 'config') this.config(id, r)
    else {
      const t = this.traffic.get(id) ?? { packets: 0, raw: 0, wire: 0 }
      t.packets++
      t.raw += body.length
      t.wire += wire
      this.traffic.set(id, t)
      this.play(id, r)
    }
  }

  login (id, r) {
    if (id === 0) throw new Error('refused: ' + r.string())
    if (id === 1) throw new Error('the server asks for encryption; it must run with online-mode=false')
    if (id === 2) {
      this.send(3)
      this.state = 'config'
      this.send(CONFIG_SERVERBOUND.CLIENT_INFORMATION, new Writer().string('en_us').u8(this.viewDistance)
        .varint(0).bool(true).u8(127).varint(1).bool(false).bool(true).varint(0))
    } else if (id === 3) this.threshold = r.varint()
    else if (id === 4) this.send(2, new Writer().varint(r.varint()).bool(false))
  }

  config (id, r) {
    const C = CONFIG_CLIENTBOUND
    const S = CONFIG_SERVERBOUND
    if (id === C.DISCONNECT) throw new Error('disconnected: ' + printable(r))
    else if (id === C.KEEP_ALIVE) this.send(S.KEEP_ALIVE, new Writer().raw(r.bytes(8)))
    else if (id === C.PING) this.send(S.PONG, new Writer().raw(r.bytes(4)))
    else if (id === C.SELECT_KNOWN_PACKS) this.send(S.SELECT_KNOWN_PACKS, new Writer().raw(r.bytes(r.left)))
    else if (id === C.CODE_OF_CONDUCT) this.send(S.ACCEPT_CODE_OF_CONDUCT)
    else if (id === C.FINISH_CONFIGURATION) {
      this.send(S.FINISH_CONFIGURATION)
      this.state = 'play'
      clearInterval(this.ticker)
      this.ticker = setInterval(() => { if (this.state === 'play' && !this.lastError) this.send(PLAY_SERVERBOUND.CLIENT_TICK_END) }, 50)
    }
  }

  spawnInfo (r) {
    r.varint()
    const dimension = r.string()
    this.world.reset(dimension)
    this.seenEntities = new Set([this.entityId])
    this.loaded = false
    this.changed()
    this.emit('dimension', dimension)
  }

  changed () {
    this.lastChange = Date.now()
    this.emit('change')
  }

  touch (type, x, y, z) { this.emit('touch', { type, x, y, z }) }

  play (id, r) {
    const C = PLAY_CLIENTBOUND
    const S = PLAY_SERVERBOUND
    const w = this.world
    if (ENTITY_PACKETS.has(id)) {
      const entity = r.varint()
      if (!this.seenEntities.has(entity)) this.emit('touch', { type: 'entity', entity, packet: id })
      return
    }
    switch (id) {
      case C.LOGIN:
        this.entityId = r.i32()
        r.bool()
        for (let n = r.varint(); n > 0; n--) r.string()
        r.varint(); r.varint(); r.varint()
        r.bool(); r.bool(); r.bool()
        this.spawnInfo(r)
        break
      case C.RESPAWN: this.spawnInfo(r); break
      case C.LEVEL_CHUNK_WITH_LIGHT: {
        const chunk = readChunkPacket(r)
        w.loadChunk(chunk)
        this.emit('chunk', chunk)
        this.changed()
        break
      }
      case C.FORGET_LEVEL_CHUNK: {
        const pos = r.i64()
        w.unloadChunk(Number(BigInt.asIntN(32, pos)), Number(pos >> 32n))
        this.changed()
        break
      }
      case C.CHUNK_BATCH_FINISHED:
        this.batches++
        this.send(S.CHUNK_BATCH_RECEIVED, new Writer().f32(20))
        if (!this.loaded) {
          this.loaded = true
          this.send(S.PLAYER_LOADED)
        }
        break
      case C.BLOCK_UPDATE: {
        const p = r.blockPos()
        w.set(p.x, p.y, p.z, r.varint())
        this.touch('block_update', p.x, p.y, p.z)
        this.changed()
        break
      }
      case C.SECTION_BLOCKS_UPDATE: {
        const s = r.i64()
        const sx = Number(s >> 42n) * 16
        const sy = Number(BigInt.asIntN(20, s)) * 16
        const sz = Number(BigInt.asIntN(22, s >> 20n)) * 16
        for (let n = r.varint(); n > 0; n--) {
          const v = r.varlong()
          const at = Number(v & 4095n)
          const x = sx + (at >> 8)
          const y = sy + (at & 15)
          const z = sz + (at >> 4 & 15)
          w.set(x, y, z, Number(v >> 12n))
          this.touch('section_update', x, y, z)
        }
        this.changed()
        break
      }
      case C.BLOCK_ENTITY_DATA: {
        const p = r.blockPos()
        w.blockEntities.add(cellKey(p.x, p.y, p.z))
        this.touch('block_entity_data', p.x, p.y, p.z)
        this.changed()
        break
      }
      case C.BLOCK_EVENT: {
        const p = r.blockPos()
        this.touch('block_event', p.x, p.y, p.z)
        break
      }
      case C.BLOCK_DESTRUCTION: {
        r.varint()
        const p = r.blockPos()
        this.touch('block_destruction', p.x, p.y, p.z)
        break
      }
      case C.LIGHT_UPDATE: {
        const cx = r.varint()
        const cz = r.varint()
        this.emit('light', { cx, cz, light: readLight(r) })
        this.changed()
        break
      }
      case C.ADD_ENTITY: {
        const entity = r.varint()
        const uuid = r.uuid()
        const type = r.varint()
        w.entities.set(entity, { uuid, type, x: r.f64(), y: r.f64(), z: r.f64() })
        this.seenEntities.add(entity)
        this.changed()
        break
      }
      case C.REMOVE_ENTITIES:
        for (let n = r.varint(); n > 0; n--) w.entities.delete(r.varint())
        this.changed()
        break
      case C.PLAYER_POSITION: {
        const teleport = r.varint()
        const v = [r.f64(), r.f64(), r.f64()]
        r.bytes(24)
        const yaw = r.f32()
        const pitch = r.f32()
        const relative = r.i32()
        const old = this.pos ?? { x: 0, y: 0, z: 0, yaw: 0, pitch: 0 }
        this.pos = {
          x: v[0] + (relative & 1 ? old.x : 0),
          y: v[1] + (relative & 2 ? old.y : 0),
          z: v[2] + (relative & 4 ? old.z : 0),
          yaw: yaw + (relative & 8 ? old.yaw : 0),
          pitch: pitch + (relative & 16 ? old.pitch : 0)
        }
        const p = this.pos
        this.send(S.ACCEPT_TELEPORTATION, new Writer().varint(teleport).f64(p.x).f64(p.y).f64(p.z).f32(p.yaw).f32(p.pitch))
        this.emit('position', p)
        break
      }
      case C.PLAYER_COMBAT_KILL: this.send(S.CLIENT_COMMAND, new Writer().varint(0)); break
      case C.KEEP_ALIVE: this.send(S.KEEP_ALIVE, new Writer().raw(r.bytes(8))); break
      case C.PING: this.send(S.PONG, new Writer().raw(r.bytes(4))); break
      case C.START_CONFIGURATION:
        this.send(S.CONFIGURATION_ACKNOWLEDGED)
        this.state = 'config'
        break
      case C.DISCONNECT: throw new Error('disconnected: ' + printable(r))
    }
  }

  // -------------------------------------------------------------- actions
  eye () { return { x: this.pos.x, y: this.pos.y + this.eyeHeight, z: this.pos.z } }

  setFlying (flying) { this.send(PLAY_SERVERBOUND.PLAYER_ABILITIES, new Writer().u8(flying ? 2 : 0)) }

  /** One position packet; the server allows one per client tick, so callers wait a tick between calls. */
  move (x, y, z) {
    this.pos = { ...this.pos, x, y, z }
    this.send(PLAY_SERVERBOUND.MOVE_PLAYER_POS, new Writer().f64(x).f64(y).f64(z).u8(0))
    this.send(PLAY_SERVERBOUND.CLIENT_TICK_END)
  }

  /** Starts breaking a block; in creative mode this breaks it at once. */
  dig (x, y, z, face = 1) {
    this.digs = (this.digs ?? 0) + 1
    this.send(PLAY_SERVERBOUND.PLAYER_ACTION, new Writer().varint(0).blockPos(x, y, z).u8(face).varint(this.digs))
  }
}

function printable (r) { return r.bytes(r.left).toString('latin1').replace(/[^\x20-\x7e]+/g, ' ').trim() }

// ---------------------------------------------------------------- RCON
export class Rcon {
  constructor ({ host = '127.0.0.1', port, password }) { Object.assign(this, { host, port, password, seq: 1, queue: Promise.resolve() }) }

  async connect () {
    this.buffer = Buffer.alloc(0)
    this.socket = net.connect({ host: this.host, port: this.port })
    this.socket.on('data', d => { this.buffer = Buffer.concat([this.buffer, d]); this.wake?.() })
    this.socket.on('close', () => { this.closed = true; this.wake?.() })
    await new Promise((resolve, reject) => { this.socket.once('connect', resolve); this.socket.once('error', reject) })
    this.socket.on('error', () => {})
    this.write(3, this.password)
    const reply = await this.packet(10_000)
    if (!reply || reply.id === -1) throw new Error('RCON login refused')
    return this
  }

  write (type, text) {
    const body = Buffer.from(text, 'utf8')
    if (body.length + 14 > 1460) throw new Error(`RCON command of ${body.length} bytes is too long`)
    const b = Buffer.alloc(body.length + 14)
    b.writeInt32LE(body.length + 10, 0)
    b.writeInt32LE(this.seq, 4)
    b.writeInt32LE(type, 8)
    body.copy(b, 12)
    this.socket.write(b)
  }

  /** The next packet, or null after `ms` without one. */
  async packet (ms) {
    const deadline = Date.now() + ms
    for (;;) {
      if (this.buffer.length >= 4) {
        const size = this.buffer.readInt32LE(0)
        if (this.buffer.length >= size + 4) {
          const p = { id: this.buffer.readInt32LE(4), text: this.buffer.toString('utf8', 12, size + 2) }
          this.buffer = this.buffer.subarray(size + 4)
          return p
        }
      }
      if (this.closed) throw new Error('RCON connection closed')
      const left = deadline - Date.now()
      if (left <= 0) return null
      await new Promise(resolve => { const t = setTimeout(resolve, left); this.wake = () => { clearTimeout(t); resolve() } })
    }
  }

  /** Runs a command on the server's main thread and returns what it printed. */
  command (text, ms = 60_000) {
    const run = async () => {
      this.seq++
      this.write(2, text)
      let out = ''
      for (;;) {
        // Replies are split every 4096 characters; a full part means that another one may follow.
        const p = await this.packet(out ? 500 : ms)
        if (!p) {
          if (out) return out
          throw new Error(`no RCON reply to: ${text}`)
        }
        if (p.id !== this.seq) continue
        out += p.text
        if (p.text.length < 4096) return out
      }
    }
    const result = this.queue.then(run)
    this.queue = result.catch(() => {})
    return result
  }

  close () { this.socket?.destroy() }
}
