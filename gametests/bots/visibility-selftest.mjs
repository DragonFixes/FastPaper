// FastPaper - checks the visibility test itself, without a Minecraft server: the packet ids against the patched
// sources, the decoders against hand-made buffers, the client against a tiny scripted server, and the rules against
// worlds with planted mistakes.
//
// usage: node visibility-selftest.mjs
import assert from 'node:assert/strict'
import fs from 'node:fs'
import net from 'node:net'
import path from 'node:path'
import zlib from 'node:zlib'
import { fileURLToPath } from 'node:url'
import * as P from './visibility-protocol.mjs'
import * as M from './visibility-model.mjs'

const { Reader, Writer } = P
const SOURCES = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../paper-server/src/minecraft/java/net/minecraft')
let count = 0
async function test (name, run) {
  const skipped = await run()
  count++
  console.log(`  ok    ${name}${skipped ? ` (${skipped})` : ''}`)
}

/** Values into longs the way SimpleBitStorage does. */
function pack (values, bits) {
  const perLong = Math.floor(64 / bits)
  const longs = new BigInt64Array(Math.ceil(values.length / perLong))
  values.forEach((v, i) => { longs[Math.floor(i / perLong)] |= BigInt(v) << BigInt(i % perLong * bits) })
  const w = new Writer()
  for (const l of longs) w.i64(l)
  return w.done()
}
function section (cells, { bits, palette, nonEmpty, fluid = 0 } = {}) {
  const w = new Writer().i16(nonEmpty ?? (typeof cells === 'number' ? (cells ? 4096 : 0) : cells.filter(c => c).length)).i16(fluid)
  if (typeof cells === 'number') w.u8(0).varint(cells)
  else if (palette) {
    w.u8(bits).varint(palette.length)
    for (const p of palette) w.varint(p)
    w.raw(pack(cells.map(c => palette.indexOf(c)), bits))
  } else w.u8(bits).raw(pack(cells, bits))
  return w.u8(0).varint(7).done() // one biome
}
const bitSet = list => {
  const b = Buffer.alloc(list.length ? (Math.max(...list) >> 3) + 1 : 0)
  for (const i of list) b[i >> 3] |= 1 << (i & 7)
  return b
}
function light (sky = [], block = [], emptySky = [], emptyBlock = []) {
  const w = new Writer()
  for (const m of [sky, block, emptySky, emptyBlock]) w.byteArray(bitSet(m))
  for (const m of [sky, block]) { w.varint(m.length); for (let i = 0; i < m.length; i++) w.byteArray(Buffer.alloc(2048, 0xff)) }
  return w.done()
}
function chunk (cx, cz, sections, blockEntities = [], lightData = light()) {
  const w = new Writer().i32(cx).i32(cz).varint(1).varint(4).varint(37).raw(Buffer.alloc(37 * 8)).byteArray(Buffer.concat(sections))
  w.varint(blockEntities.length)
  for (const [x, y, z, nbt] of blockEntities) w.u8((x & 15) << 4 | (z & 15)).i16(y).varint(1).raw(nbt ?? Buffer.from([0]))
  return w.raw(lightData).done()
}
// {name: "ab", list: [1b, 2b], child: {ints: [I; 1, 2]}}
const NBT = new Writer().u8(10).u8(8).u16(4).raw(Buffer.from('name')).u16(2).raw(Buffer.from('ab'))
  .u8(9).u16(4).raw(Buffer.from('list')).u8(1).i32(2).u8(1).u8(2)
  .u8(10).u16(5).raw(Buffer.from('child')).u8(11).u16(4).raw(Buffer.from('ints')).i32(2).i32(1).i32(2).u8(0).u8(0).done()

await test('packet ids match the sources', () => {
  const lists = [
    ['protocol/game/GameProtocols.java', { CLIENTBOUND: P.PLAY_CLIENTBOUND, SERVERBOUND: P.PLAY_SERVERBOUND }],
    ['protocol/configuration/ConfigurationProtocols.java', { CLIENTBOUND: P.CONFIG_CLIENTBOUND, SERVERBOUND: P.CONFIG_SERVERBOUND }]
  ]
  if (!lists.every(([file]) => fs.existsSync(path.join(SOURCES, 'network', file)))) return 'skipped: run applyPatches for the sources'
  for (const [file, bounds] of lists) {
    const source = fs.readFileSync(path.join(SOURCES, 'network', file), 'utf8')
    for (const [bound, ids] of Object.entries(bounds)) {
      const order = [...source.matchAll(new RegExp(`(?:addPacket|withBundlePacket)\\(\\s*\\w+PacketTypes\\.${bound}_(\\w+)`, 'g'))].map(m => m[1])
      for (const [name, id] of Object.entries(ids)) assert.equal(order.indexOf(name), id, `${file} ${bound}_${name}`)
    }
  }
  assert.match(fs.readFileSync(path.join(SOURCES, 'SharedConstants.java'), 'utf8'), new RegExp(`RELEASE_NETWORK_PROTOCOL_VERSION = ${P.PROTOCOL_VERSION};`))
})

await test('numbers, positions and nbt', () => {
  for (const v of [0, 1, 127, 128, 300, 2 ** 31 - 1, -1]) assert.equal(new Reader(new Writer().varint(v).done()).varint(), v)
  for (const v of [0n, 5n << 12n | 4095n, (1n << 40n) + 3n, -1n]) assert.equal(new Reader(new Writer().varlong(v).done()).varlong(), v)
  for (const [x, y, z] of [[0, 0, 0], [410, -30, 410], [-1, 319, -30000000], [33554431, -64, -5]]) {
    assert.deepEqual(new Reader(new Writer().blockPos(x, y, z).done()).blockPos(), { x, y, z })
  }
  const r = new Reader(Buffer.concat([NBT, Buffer.from([0, 9])]))
  assert.equal(r.skipNbt(), true)
  assert.equal(r.skipNbt(), false)
  assert.equal(r.u8(), 9)
})

const mixed = Array.from({ length: 4096 }, (_, i) => (i * 7) % 5 + 1)
await test('sections of every palette kind', () => {
  const many = Array.from({ length: 4096 }, (_, i) => (i * 31) % 200)
  const wide = Array.from({ length: 4096 }, (_, i) => (i * 7919) % 32000)
  const buf = Buffer.concat([
    section(0), section(1), section(mixed, { bits: 4, palette: [1, 2, 3, 4, 5] }),
    section(many, { bits: 8, palette: Array.from({ length: 200 }, (_, i) => i) }), section(wide, { bits: 15 }), section(wide, { bits: 17 })
  ])
  const s = P.readSections(buf)
  assert.deepEqual([s[0].cells, s[0].nonEmpty, s[1].cells, s[1].nonEmpty], [0, 0, 1, 4096])
  assert.deepEqual([...s[2].cells], mixed)
  assert.deepEqual([...s[3].cells], many)
  assert.deepEqual([...s[4].cells], wide)
  assert.deepEqual([...s[5].cells], wide)
  // biomes: a 2-bit palette and the global palette
  const biomes = Array.from({ length: 64 }, (_, i) => i % 3)
  for (const bits of [2, 7]) {
    const w = new Writer().u8(bits)
    if (bits === 2) w.varint(3).varint(10).varint(11).varint(12)
    const r = new Reader(w.raw(pack(biomes, bits)).u8(99).done())
    assert.deepEqual([...P.readContainer(r, 64, 3).indices], biomes)
    assert.equal(r.u8(), 99)
  }
})

await test('chunk packet with block entities and light', () => {
  const c = P.readChunkPacket(new Reader(chunk(-3, 25, [section(1), section(0)], [[-40, -60, 405, NBT], [-33, -50, 400]], light([1], [2], [0], [1]))))
  assert.deepEqual([c.cx, c.cz, c.sections.length], [-3, 25, 2])
  assert.deepEqual(c.blockEntities, [{ x: -40, y: -60, z: 405 }, { x: -33, y: -50, z: 400 }])
  assert.deepEqual([...c.light.sky], ['empty', 'data'])
  assert.deepEqual([c.light.block[1], c.light.block[2]], ['empty', 'data'])
  assert.throws(() => P.readChunkPacket(new Reader(Buffer.concat([chunk(0, 0, [section(1)]), Buffer.from([0])]))), /bytes left/)
})

await test('client against a scripted server', async () => {
  const received = []
  const server = net.createServer(socket => {
    let threshold = -1
    let state = 'login'
    let buffer = Buffer.alloc(0)
    const send = (id, body = Buffer.alloc(0)) => {
      let b = Buffer.concat([new Writer().varint(id).done(), body])
      if (threshold >= 0) b = b.length >= threshold ? new Writer().varint(b.length).raw(zlib.deflateSync(b)).done() : Buffer.concat([Buffer.from([0]), b])
      const framed = new Writer().varint(b.length).raw(b).done()
      // two writes, so the client also sees packets in pieces
      socket.write(framed.subarray(0, framed.length >> 1))
      socket.write(framed.subarray(framed.length >> 1))
    }
    const S = P.PLAY_CLIENTBOUND
    const info = dim => new Writer().varint(0).string(dim).i64(1n).u8(1).u8(255).bool(false).bool(true).bool(false).varint(0).varint(63).done()
    let hello = 0
    socket.on('error', () => {})
    socket.on('data', d => {
      buffer = Buffer.concat([buffer, d])
      for (;;) {
        if (!buffer.length) return
        const r = new Reader(buffer)
        let length
        try { length = r.varint() } catch { return }
        if (r.left < length) return
        let body = r.bytes(length)
        buffer = buffer.subarray(r.o)
        if (threshold >= 0) {
          const h = new Reader(body)
          body = h.varint() ? zlib.inflateSync(h.bytes(h.left)) : h.bytes(h.left)
        }
        const p = new Reader(body)
        const id = p.varint()
        received.push(`${state}:${id}`)
        if (state === 'login') {
          if (id === 0 && ++hello === 2) {
            send(3, new Writer().varint(64).done())
            threshold = 64
            send(2, new Writer().raw(Buffer.alloc(16)).string('VisBot').varint(0).raw(Buffer.alloc(16)).done())
          } else if (id === 3) {
            state = 'config'
            send(P.CONFIG_CLIENTBOUND.SELECT_KNOWN_PACKS, new Writer().varint(1).string('minecraft').string('core').string('26.3').done())
          }
        } else if (state === 'config') {
          if (id === P.CONFIG_SERVERBOUND.SELECT_KNOWN_PACKS) send(P.CONFIG_CLIENTBOUND.FINISH_CONFIGURATION)
          else if (id === P.CONFIG_SERVERBOUND.FINISH_CONFIGURATION) {
            state = 'play'
            send(S.LOGIN, new Writer().i32(42).bool(false).varint(1).string('minecraft:overworld').varint(5).varint(6).varint(4)
              .bool(false).bool(true).bool(false).raw(info('minecraft:overworld')).bool(false).bool(false).done())
            send(S.CHUNK_BATCH_START)
            send(S.LEVEL_CHUNK_WITH_LIGHT, chunk(-1, 2, Array.from({ length: 24 }, () => section(1)), [[-10, 5, 40]]))
            send(S.CHUNK_BATCH_FINISHED, new Writer().varint(1).done())
            send(S.BLOCK_UPDATE, new Writer().blockPos(-16, -64, 47).varint(300).done())
            const at = (7n & 15n) << 8n | (3n & 15n) << 4n | 9n // x 7, z 3, y 9 in the section
            const pos = BigInt.asUintN(22, -1n) << 42n | 2n << 20n | BigInt.asUintN(20, -2n)
            send(S.SECTION_BLOCKS_UPDATE, new Writer().i64(pos).varint(1).varlong(555n << 12n | at).done())
            send(S.ADD_ENTITY, new Writer().varint(9).raw(Buffer.alloc(16, 0xab)).varint(5).f64(-1.5).f64(70).f64(33).raw(Buffer.alloc(5)).done())
            send(S.ROTATE_HEAD, new Writer().varint(9).u8(0).done())
            send(S.ROTATE_HEAD, new Writer().varint(1234).u8(0).done())
            send(S.PLAYER_POSITION, new Writer().varint(77).f64(-8.5).f64(80).f64(40.5).raw(Buffer.alloc(24)).f32(0).f32(0).i32(0).done())
          }
        } else if (id === P.PLAY_SERVERBOUND.ACCEPT_TELEPORTATION) {
          assert.deepEqual([p.varint(), p.f64(), p.f64(), p.f64()], [77, -8.5, 80, 40.5])
          send(S.RESPAWN, Buffer.concat([info('minecraft:the_nether'), Buffer.from([0])]))
        }
      }
    })
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const client = new P.Client({ port: server.address().port, username: 'VisBot' })
  const touches = []
  client.on('touch', t => touches.push(t))
  const respawn = new Promise(resolve => client.on('dimension', d => { if (d === 'minecraft:the_nether') resolve() }))
  let before
  client.once('position', () => {
    const w = client.world
    before = [w.get(-16, -64, 47), w.get(-9, -23, 35), w.get(-10, 5, 40), w.get(0, 0, 0), w.blockEntities.has('-10,5,40'), w.entities.get(9)?.x, w.entities.get(9)?.z]
  })
  await client.connect(5000)
  await respawn
  assert.deepEqual(before, [300, 555, 1, -1, true, -1.5, 33])
  assert.deepEqual([client.world.dimension, client.world.minY, client.world.chunks.size], ['minecraft:the_nether', 0, 0])
  assert.deepEqual(touches.map(t => t.type), ['block_update', 'section_update', 'entity'])
  assert.equal(touches[2].entity, 1234)
  assert.ok(received.includes(`play:${P.PLAY_SERVERBOUND.CHUNK_BATCH_RECEIVED}`) && received.includes(`play:${P.PLAY_SERVERBOUND.PLAYER_LOADED}`))
  client.close()
  server.close()
})

await test('rcon with split replies', async () => {
  const server = net.createServer(socket => socket.on('data', d => {
    const id = d.readInt32LE(4)
    const type = d.readInt32LE(8)
    const text = d.toString('utf8', 12, d.length - 2)
    const send = s => {
      const b = Buffer.alloc(s.length + 14)
      b.writeInt32LE(s.length + 10, 0); b.writeInt32LE(id, 4); b.write(s, 12)
      socket.write(b)
    }
    if (type === 3) return send('')
    const reply = text === 'long' ? 'x'.repeat(9000) : 'ran ' + text
    for (let i = 0; i === 0 || i < reply.length; i += 4096) send(reply.slice(i, i + 4096))
  }))
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const rcon = await new P.Rcon({ port: server.address().port, password: 'p' }).connect()
  const replies = await Promise.all([rcon.command('a'), rcon.command('long'), rcon.command('b')])
  assert.deepEqual([replies[0], replies[1].length, replies[2]], ['ran a', 9000, 'ran b'])
  rcon.close()
  server.close()
})

// ---------------------------------------------------------------- rules
const STONE = 1
const ORE = 3
const CHEST = 4
function scene () {
  const truth = new M.Truth({
    minY: 0, height: 64, base: y => y < 40 ? STONE : 0, replacement: () => STONE,
    isOpaque: id => id === STONE || id === ORE, valuables: new Set([ORE])
  })
  // a player's cave at 4..11 with an ore in its wall, and a sealed room with a chest
  for (let x = 4; x <= 11; x++) for (let y = 4; y <= 7; y++) for (let z = 4; z <= 11; z++) truth.set(x, y, z, 0)
  truth.set(12, 5, 8, ORE)
  for (let x = 20; x <= 26; x++) for (let y = 20; y <= 23; y++) for (let z = 20; z <= 26; z++) truth.set(x, y, z, 0)
  truth.set(22, 20, 22, CHEST, true)
  const world = new P.ClientWorld('minecraft:the_nether')
  for (let cx = -1; cx <= 2; cx++) {
    for (let cz = -1; cz <= 2; cz++) {
      const sections = Array.from({ length: 4 }, (_, sy) => ({ cells: Int32Array.from(truth.section(cx, sy, cz)) }))
      world.loadChunk({ cx, cz, sections, blockEntities: [] })
    }
  }
  const hideRoom = () => { for (let x = 20; x <= 26; x++) for (let y = 20; y <= 23; y++) for (let z = 20; z <= 26; z++) world.set(x, y, z, STONE) }
  return { truth, world, hideRoom, eye: { x: 7.5, y: 5.62, z: 7.5 } }
}

await test('a correctly masked world passes', () => {
  const { truth, world, hideRoom, eye } = scene()
  assert.equal(M.compareWorld(world, truth, { allReal: true }).masked.length, 0)
  hideRoom()
  const r = M.compareWorld(world, truth)
  assert.deepEqual([r.wrong.length, r.masked.length, r.leaked.length, r.hidden], [0, 0, 0, 7 * 4 * 7])
  assert.equal(M.findGhosts(world, truth, eye).length, 0)
})

await test('planted mistakes are found', () => {
  const { truth, world, hideRoom, eye } = scene()
  hideRoom()
  world.set(9, 6, 9, STONE)
  assert.deepEqual(M.findGhosts(world, truth, eye).map(g => [g.x, g.y, g.z]), [[9, 6, 9]])
  world.set(9, 6, 9, 0)
  world.set(12, 5, 8, STONE)
  assert.deepEqual(M.findGhosts(world, truth, eye).map(g => g.real), [ORE])
  world.set(12, 5, 8, ORE)
  world.set(3, 41, 3, STONE) // a block floating over the ground
  assert.equal(M.compareWorld(world, truth).masked.length, 1)
  world.set(3, 41, 3, 0)
  world.set(30, 10, 30, 99)
  assert.equal(M.compareWorld(world, truth).wrong.length, 1)
  assert.equal(M.compareWorld(world, truth, { allReal: true }).masked.length, 7 * 4 * 7 - 0)
  truth.set(30, 10, 30, M.HIDDEN)
  assert.equal(M.compareWorld(world, truth).leaked.length, 1)
})

await test('surface rule: a roof hides the inside, not the walls', () => {
  const { truth } = scene()
  for (let x = 0; x <= 6; x++) for (let z = 0; z <= 6; z++) truth.set(x, 44, z, STONE)
  assert.equal(truth.surfaceFrom(20, 20), 39)
  assert.equal(truth.surfaceFrom(0, 3), 39)
  assert.equal(truth.surfaceFrom(3, 3), 44)
})

await test('packets that say more than they show are found', () => {
  const { truth } = scene()
  const known = new Set([0, STONE, ORE])
  const read = (sections, blockEntities, l) => P.readChunkPacket(new Reader(chunk(1, 1, sections, blockEntities, l)))
  const stone = new Array(4096).fill(STONE)
  const check = (...a) => M.checkChunkPacket(read(...a), 0, truth, known)
  const rest = [section(0), section(0)]
  assert.deepEqual(check([section(STONE), section(STONE), ...rest]), [])
  assert.match(check([section(STONE), section(stone, { bits: 4, palette: [STONE, 0] }), ...rest])[0], /lists state 0/)
  assert.match(check([section(STONE), section(stone, { bits: 4, palette: [STONE], nonEmpty: 3900 }), ...rest])[0], /says 3900 blocks/)
  assert.match(check([section(STONE), section(STONE), ...rest], [[22, 20, 22]])[0], /block entity data sent for the hidden cell/)
  const open = Array.from(truth.section(1, 1, 1))
  assert.match(check([section(STONE), section(open, { bits: 4, palette: [0, STONE, CHEST] }), ...rest])[0], /does not list it/)
})

await test('light of hidden sections is found', () => {
  const truth = new M.Truth({ minY: 0, height: 256, base: () => STONE, replacement: () => STONE, isOpaque: id => id === STONE })
  const world = new P.ClientWorld('minecraft:the_nether')
  for (let cx = -1; cx <= 1; cx++) for (let cz = -1; cz <= 1; cz++) world.loadChunk({ cx, cz, sections: Array.from({ length: 16 }, () => ({ cells: STONE })), blockEntities: [] })
  const l = { sky: [], block: [] }
  l.block[1 + 5] = 'data'
  l.sky[1 + 5] = 'empty'
  assert.deepEqual(M.findHiddenLight(world, truth, 0, 0, l), ['block light sent for the hidden section 0,5,0'])
  world.set(18, 85, 3, 0)
  assert.deepEqual(M.findHiddenLight(world, truth, 0, 0, l), [])
})

console.log(`\n${count} self-tests passed`)
