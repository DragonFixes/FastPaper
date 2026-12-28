// FastPaper - network test of the visibility anti-xray (misc.visibility-anti-xray in config/leaf-global.yml).
//
// Joins a running offline-mode server as a 26.3 client, keeps the world the client was sent, and compares it with the
// real one. visibility-check.ps1 sets up and starts such a server; run that instead of this file.
//
//   (default)  builds known scenes in a flat world over RCON and walks through them. The truth is the test's own record
//              of what it built. State ids are learned by placing each block in the open and reading what arrives.
//   --walk     flies through the caves of a normal world and asks the server (a datapack function) which cells around
//              the player are open, to count ghost blocks.
//   --stats    joins, waits for the chunks and prints how many bytes they took.
//
// usage: node visibility-check.mjs --port <n> --rcon-port <n> [--host 127.0.0.1] [--walk|--stats] [--feature on|off]
//          [--rehide <seconds>] [--reveal-ms <ms>] [--seed <n>] [--sites <n>] [--hops <n>]
//        node visibility-check.mjs --write-datapack <world folder>     functions --walk needs; before the server starts
//        node visibility-check.mjs --rcon-port <n> --rcon <command>    one console command
// The RCON password comes from the environment variable VISIBILITY_RCON_PASSWORD.
// --feature off runs the same scenes and requires every block to be real, which checks the test itself.
// Exit code: 0 passed, 1 a check failed, 2 the test could not run.
import fs from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'
import { Client, Rcon, PLAY_CLIENTBOUND, cellKey, chunkKey } from './visibility-protocol.mjs'
import { Truth, UNKNOWN, HIDDEN, centreVisible, checkChunkPacket, compareWorld, findGhosts, findHiddenLight } from './visibility-model.mjs'

const BOT = 'VisBot'
const VIEW_RADIUS = 3 // chunks around the player that have to arrive before a check
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))

const { values: opt } = parseArgs({
  options: {
    host: { type: 'string', default: '127.0.0.1' },
    port: { type: 'string', default: '25595' },
    'rcon-port': { type: 'string', default: '25596' },
    feature: { type: 'string', default: 'on' },
    rehide: { type: 'string', default: '5' },
    'reveal-ms': { type: 'string', default: '1000' },
    seed: { type: 'string', default: '1' },
    sites: { type: 'string', default: '10' },
    hops: { type: 'string', default: '6' },
    walk: { type: 'boolean', default: false },
    stats: { type: 'boolean', default: false },
    'write-datapack': { type: 'string' },
    rcon: { type: 'string' }
  }
})
if (!['on', 'off'].includes(opt.feature)) throw new Error('--feature takes on or off')
const FEATURE = opt.feature === 'on'

// ---------------------------------------------------------------- results
let passed = 0
const failures = []
function check (label, ok, detail = '') {
  if (ok) {
    passed++
    console.log(`  ok    ${label}`)
  } else {
    failures.push(label)
    console.log(`  FAIL  ${label}${detail ? '\n          ' + detail : ''}`)
  }
}
const note = text => console.log(`  note  ${text}`)
const heading = text => console.log(`\n${text}`)

// ---------------------------------------------------------------- shared by all modes
let bot
let rcon
const chunkLog = []
const lightLog = []
let touches = []

async function join () {
  rcon = await new Rcon({ host: opt.host, port: Number(opt['rcon-port']), password: process.env.VISIBILITY_RCON_PASSWORD ?? '' }).connect()
  bot = new Client({ host: opt.host, port: Number(opt.port), username: BOT })
  bot.on('chunk', c => chunkLog.push({ dimension: bot.world.dimension, packet: c }))
  bot.on('light', l => lightLog.push(l))
  bot.on('touch', t => touches.push(t))
  bot.on('dimension', () => { chunkLog.length = 0; lightLog.length = 0; touches = [] })
  await bot.connect()
  bot.on('end', reason => { console.error(`the bot lost its connection: ${reason}`); process.exit(2) })
}

/** Runs a console command, retrying while its chunks load, and fails unless the reply matches. */
async function must (command, expected) {
  const deadline = Date.now() + 60_000
  for (;;) {
    const reply = await rcon.command(command)
    if (expected.test(reply)) return reply
    if (!/not loaded/i.test(reply) || Date.now() > deadline) throw new Error(`"${command}" answered: ${reply || '(nothing)'}`)
    await sleep(250)
  }
}

async function waitUntil (condition, ms) {
  const start = Date.now()
  for (;;) {
    if (condition()) return Date.now() - start
    if (Date.now() - start > ms) return -1
    await sleep(20)
  }
}

/** Waits until the client's world has been quiet for a moment. */
async function settle (quiet = 500, max = 30_000) {
  const start = Date.now()
  await sleep(quiet)
  while (Date.now() - bot.lastChange < quiet && Date.now() - start < max) await sleep(50)
}

async function waitForChunks (radius = VIEW_RADIUS) {
  const cx = Math.floor(bot.pos.x) >> 4
  const cz = Math.floor(bot.pos.z) >> 4
  const missing = () => {
    let n = 0
    for (let dx = -radius; dx <= radius; dx++) for (let dz = -radius; dz <= radius; dz++) if (!bot.world.chunk(cx + dx, cz + dz)) n++
    return n
  }
  if (await waitUntil(() => missing() === 0, 90_000) < 0) throw new Error(`${missing()} chunks around ${cx},${cz} never arrived`)
}

/** Teleports the bot; `arrived` runs 150 ms (three ticks) after the client was moved. */
async function teleport (x, y, z, { dimension, arrived } = {}) {
  const near = p => Math.abs(p.x - x) < 1 && Math.abs(p.y - y) < 1 && Math.abs(p.z - z) < 1
  let moved = false
  const onPosition = p => { if (near(p)) moved = true }
  bot.on('position', onPosition)
  await must(`${dimension ? `execute in ${dimension} run ` : ''}tp ${BOT} ${x} ${y} ${z}`, /Teleported/)
  const took = await waitUntil(() => moved, 60_000)
  bot.off('position', onPosition)
  if (took < 0) throw new Error(`the bot was never moved to ${x} ${y} ${z}`)
  bot.setFlying(true)
  if (arrived) {
    await sleep(150)
    await arrived()
  }
  await waitForChunks()
  await settle()
}

async function flyTo (x, y, z, onStep = () => {}) {
  const from = { ...bot.pos }
  const distance = Math.hypot(x - from.x, y - from.y, z - from.z)
  const steps = Math.max(1, Math.ceil(distance / 0.25))
  for (let i = 1; i <= steps; i++) {
    const t = i / steps
    const want = { x: from.x + (x - from.x) * t, y: from.y + (y - from.y) * t, z: from.z + (z - from.z) * t }
    bot.move(want.x, want.y, want.z)
    await sleep(50)
    if (Math.hypot(bot.pos.x - want.x, bot.pos.y - want.y, bot.pos.z - want.z) > 0.01) return false // the server put the bot back
    await onStep(i)
  }
  return true
}

/** Places each block in the open next to the bot and reads the state id the client is sent for it. */
async function learnStates (states, x, y, z) {
  const ids = { air: 0 }
  await must(`forceload add ${x} ${z}`, /force load|No chunks were marked/i)
  if (bot.world.get(x, y, z) !== 0) throw new Error(`the cell for learning block states (${x} ${y} ${z}) is not air`)
  for (const [name, state] of Object.entries(states)) {
    await must(`setblock ${x} ${y} ${z} ${state}`, /Changed the block/)
    if (await waitUntil(() => bot.world.get(x, y, z) !== 0, 5000) < 0) throw new Error(`no update arrived for ${state}, placed in the open`)
    ids[name] = bot.world.get(x, y, z)
    await must(`setblock ${x} ${y} ${z} air`, /Changed the block/)
    if (await waitUntil(() => bot.world.get(x, y, z) === 0, 5000) < 0) throw new Error(`no update arrived when ${state} was removed`)
  }
  if (new Set(Object.values(ids)).size !== Object.keys(ids).length) {
    throw new Error(`blocks placed in the open arrived as the same state: ${JSON.stringify(ids)}`)
  }
  await rcon.command(`forceload remove ${x} ${z}`)
  return ids
}

async function setRules (dimension) {
  for (const rule of ['random_tick_speed 0', 'spawn_mobs false', 'advance_time false', 'advance_weather false', 'respawn_radius 0']) {
    await must(`execute in ${dimension} run gamerule ${rule}`, /is now set to/)
  }
}

// ---------------------------------------------------------------- scenes
const STATES = {
  stone: 'stone', deepslate: 'deepslate', bedrock: 'bedrock', dirt: 'dirt', netherrack: 'netherrack', end_stone: 'end_stone',
  diamond_ore: 'diamond_ore', deepslate_diamond_ore: 'deepslate_diamond_ore', nether_gold_ore: 'nether_gold_ore', gold_block: 'gold_block',
  chest: 'chest', spawner: 'spawner', torch: 'torch', glowstone: 'glowstone', oak_planks: 'oak_planks', oak_log: 'oak_log',
  oak_leaves: 'oak_leaves[persistent=true]', glass: 'glass'
}
const OPEN_STATES = ['air', 'chest', 'spawner', 'torch', 'oak_leaves', 'glass']
const VALUABLE_STATES = ['diamond_ore', 'deepslate_diamond_ore', 'nether_gold_ore', 'gold_block', 'chest', 'spawner']
const BLOCK_ENTITIES = ['chest', 'spawner']

let ids
let names
let truth
let dimension = 'minecraft:overworld'

function makeTruth (minY, height, base, replacement) {
  const open = new Set(OPEN_STATES.map(n => ids[n]))
  // Leaves count their distance to a log: 7 states, 4 ids apart, of which the placed one (7) is the last.
  const leaf = id => id <= ids.oak_leaves && id >= ids.oak_leaves - 24 && (ids.oak_leaves - id) % 4 === 0
  return new Truth({
    minY,
    height,
    base,
    replacement,
    isOpaque: id => !open.has(id) && !leaf(id),
    same: (real, got) => real === got || (real === ids.oak_leaves && leaf(got)),
    valuables: new Set(VALUABLE_STATES.map(n => ids[n]))
  })
}

/** Fills a box in the current dimension, on the server and in the truth. */
async function fill (x1, y1, z1, x2, y2, z2, name) {
  await must(`execute in ${dimension} run fill ${x1} ${y1} ${z1} ${x2} ${y2} ${z2} ${STATES[name] ?? name}`, /Successfully filled/)
  for (let x = x1; x <= x2; x++) {
    for (let y = y1; y <= y2; y++) for (let z = z1; z <= z2; z++) truth.set(x, y, z, ids[name], BLOCK_ENTITIES.includes(name))
  }
}

async function put (x, y, z, name) {
  await must(`execute in ${dimension} run setblock ${x} ${y} ${z} ${STATES[name] ?? name}`, /Changed the block/)
  truth.set(x, y, z, ids[name], BLOCK_ENTITIES.includes(name))
}

async function forceload (x1, z1, x2, z2) {
  await must(`execute in ${dimension} run forceload add ${x1} ${z1} ${x2} ${z2}`, /force load/)
}

/** Summons an armour stand that never moves; the client recognises it by its UUID. */
async function stand (x, y, z, n) {
  await must(`execute in ${dimension} run summon armor_stand ${x} ${y} ${z} {UUID:[I;1447648067,0,0,${n}],NoGravity:1b,Invulnerable:1b}`, /Summoned/)
  return standUuid(n)
}
const standUuid = n => (1447648067).toString(16).padStart(8, '0') + '0'.repeat(16) + n.toString(16).padStart(8, '0')
const seesEntity = uuid => [...bot.world.entities.values()].some(e => e.uuid === uuid)

const describe = c => `${c.x},${c.y},${c.z} is ${names.get(c.real) ?? c.real}, received ${names.get(c.got) ?? c.got}`
const list = cells => `${cells.length} cells, e.g. ` + cells.slice(0, 5).map(describe).join('; ')

function box (x1, y1, z1, x2, y2, z2) {
  const cells = []
  for (let x = x1; x <= x2; x++) for (let y = y1; y <= y2; y++) for (let z = z1; z <= z2; z++) cells.push({ x, y, z, real: truth.get(x, y, z), got: bot.world.get(x, y, z) })
  return cells
}
const shown = b => box(...b).filter(c => c.got !== truth.replacement(c.y))
const notReal = b => box(...b).filter(c => !truth.same(c.real, c.got))

function expectHidden (label, ...boxes) {
  if (!FEATURE) return
  const bad = boxes.flatMap(shown)
  check(`${label}: received as the replacement`, bad.length === 0, list(bad))
}
function expectReal (label, ...boxes) {
  const bad = boxes.flatMap(notReal)
  check(`${label}: received as it is`, bad.length === 0, list(bad))
}
function expectEntity (label, uuid, visible) {
  if (!visible && !FEATURE) return
  check(`${label} ${visible ? 'is' : 'is not'} sent`, seesEntity(uuid) === visible)
}

/** Everything that must hold at any moment, on every loaded chunk. */
function invariants (label, { allReal = !FEATURE, light = true } = {}) {
  const w = bot.world
  const r = compareWorld(w, truth, { allReal })
  const problems = []
  if (r.cells === 0) problems.push('no chunk with known blocks is loaded')
  if (r.wrong.length) problems.push(`neither the real block nor the replacement: ${list(r.wrong)}`)
  if (r.masked.length) problems.push(`${allReal ? 'replaced' : 'surface block replaced'}: ${list(r.masked)}`)
  if (r.leaked.length) problems.push(`hidden change shown: ${list(r.leaked)}`)
  const ghosts = findGhosts(w, truth, bot.eye())
  if (ghosts.length) problems.push(`ghost blocks in plain sight: ${list(ghosts)}`)
  const known = new Set(Object.values(ids))
  for (const { packet } of chunkLog.filter(c => c.dimension === w.dimension)) {
    problems.push(...checkChunkPacket(packet, w.minY, truth, known))
    if (light && !allReal) problems.push(...findHiddenLight(w, truth, packet.cx, packet.cz, packet.light))
  }
  if (light && !allReal) for (const l of lightLog) problems.push(...findHiddenLight(w, truth, l.cx, l.cz, l.light))
  for (const t of touches) if (t.type === 'entity') problems.push(`packet ${t.packet} names entity ${t.entity}, which was never spawned for the client`)
  for (const key of w.blockEntities) {
    const [x, y, z] = key.split(',').map(Number)
    if (truth.get(x, y, z) !== UNKNOWN && w.get(x, y, z) === truth.replacement(y)) problems.push(`block entity data at ${key}, shown as the replacement`)
  }
  chunkLog.length = 0
  lightLog.length = 0
  touches = []
  const unique = [...new Set(problems)]
  check(`${label}: invariants over ${w.chunks.size} chunks (${r.hidden} cells hidden)`, unique.length === 0,
    unique.slice(0, 8).join('\n          ') + (unique.length > 8 ? `\n          and ${unique.length - 8} more` : ''))
  return r
}

const LOOKOUT = [400.5, 64, 400.5]
const BURIED_ORES = [[410, 40, 410, 411, 40, 410], [410, -30, 410, 410, -30, 410], [412, 40, 410, 412, 40, 410]]
const ROOM = [436, 20, 372, 442, 24, 378]
const ABOVE_ROOM = [439.5, 64, 376.5]
const CORNER_ORE = [411, 30, 450, 411, 30, 450]
const CORNER_CHEST = [410, 30, 452, 410, 30, 452]
const DIG_ROOM = [400, 30, 470, 406, 33, 476]
const DIG_ORE = [402, 31, 477, 402, 31, 477]
const DIG_CHEST = [402, 30, 474, 402, 30, 474]
const CAVE = [360, 20, 430, 375, 30, 450]
const HOUSE = [404, 64, 384, 412, 68, 392]
const TRUNK = [392, 64, 392, 392, 68, 392]
const OVERHANG = [384, 70, 404, 390, 70, 410]

async function buildOverworld () {
  await forceload(352, 352, 463, 495)
  await fill(410, 40, 410, 411, 40, 410, 'diamond_ore')
  await put(410, -30, 410, 'deepslate_diamond_ore')
  await put(412, 40, 410, 'gold_block')
  // a sealed room, in a section whose neighbours hold nothing but stone
  await fill(...ROOM, 'air')
  await put(438, 20, 374, 'chest')
  await put(440, 20, 374, 'torch')
  // an L-shaped tunnel: the ore and the chest are round the corner from its west end
  await fill(400, 30, 440, 410, 31, 440, 'air')
  await fill(410, 30, 441, 410, 31, 452, 'air')
  await put(411, 30, 450, 'diamond_ore')
  await put(410, 30, 452, 'chest')
  // a short tunnel, three blocks of stone, and a room behind them
  await fill(400, 30, 462, 403, 31, 466, 'air')
  await fill(...DIG_ROOM, 'air')
  await put(402, 30, 474, 'chest')
  await put(402, 30, 476, 'spawner')
  await put(405, 30, 474, 'torch')
  await put(402, 31, 477, 'diamond_ore')
  await put(403, 31, 477, 'gold_block')
  // a sealed cave with pillars
  await fill(...CAVE, 'air')
  await fill(366, 20, 440, 367, 30, 441, 'stone')
  await fill(371, 20, 434, 371, 30, 435, 'stone')
  // on the surface: a tree, an overhang and a house with a window and a doorway
  await fill(391, 67, 391, 393, 69, 393, 'oak_leaves')
  await fill(...TRUNK, 'oak_log')
  await fill(384, 64, 404, 385, 69, 405, 'dirt')
  await fill(...OVERHANG, 'dirt')
  await fill(...HOUSE, 'oak_planks')
  await fill(405, 64, 385, 411, 67, 391, 'air')
  await put(404, 65, 388, 'glass')
  await fill(408, 64, 392, 408, 65, 392, 'air')
  await put(410, 64, 386, 'chest')
}

async function overworldScenes () {
  const roomStand = await stand(439.5, 20, 376.5, 1)
  const digStand = await stand(402.5, 30, 472.5, 2)

  heading('Joining the scenes from the surface')
  await teleport(...LOOKOUT)
  const first = invariants('surface')
  if (FEATURE) check('blocks are being hidden at all', first.hidden > 0, 'every cell is real; is misc.visibility-anti-xray.enabled set?')
  expectHidden('buried ores', ...BURIED_ORES)
  expectHidden('sealed air room with chest and torch', ROOM)
  expectHidden('sealed cave', CAVE)
  expectHidden('dirt below the top layer', [396, 60, 396, 402, 61, 402])
  expectReal('ground around the player', [396, 63, 396, 402, 64, 402])
  expectReal('tree', TRUNK, [391, 67, 391, 393, 69, 393])
  expectReal('overhang', OVERHANG, [384, 64, 404, 385, 69, 405])
  expectReal('house walls', [404, 64, 384, 404, 67, 392], [412, 64, 384, 412, 67, 392], [404, 64, 384, 412, 67, 384], [404, 64, 392, 412, 67, 392])
  expectReal('house roof', [404, 68, 384, 412, 68, 392])

  heading('Standing on the ground above the sealed room')
  await teleport(...ABOVE_ROOM)
  invariants('above the room')
  expectHidden('sealed air room', ROOM)
  expectEntity('the armour stand in the room', roomStand, false)
  if (FEATURE) {
    const room = sectionsAtRoomHeight.get(chunkKey(27, 23))
    const solid = sectionsAtRoomHeight.get(chunkKey(29, 23))
    check('the section of the room is a single-value palette', room?.bits === 0, `${room?.bits} bits per block`)
    check('light masks do not tell the lit room from solid stone', room && solid && room.light === solid.light, `room: ${room?.light}, solid: ${solid?.light}`)
  }

  heading('Changing hidden blocks')
  await teleport(...LOOKOUT)
  invariants('back at the lookout')
  const changed = new Set()
  const mark = (x, y, z) => changed.add(cellKey(x, y, z))
  await fill(420, 45, 420, 420, 48, 420, 'air')
  await settle()
  touches = []
  lightLog.length = 0
  await put(410, 45, 410, 'gold_block'); mark(410, 45, 410)
  await put(411, 45, 410, 'air'); mark(411, 45, 410)
  await put(412, 45, 410, 'spawner'); mark(412, 45, 410)
  await put(414, 45, 410, 'glowstone'); mark(414, 45, 410)
  await put(437, 20, 373, 'chest'); mark(437, 20, 373)
  await put(410, 40, 410, 'stone'); mark(410, 40, 410)
  await put(410, 40, 410, 'diamond_ore')
  // a piston sends block events of its own when it extends
  await must('setblock 420 45 420 piston[facing=up]', /Changed the block/)
  await must('setblock 420 44 420 redstone_block', /Changed the block/)
  for (let y = 44; y <= 47; y++) { mark(420, y, 420); truth.set(420, y, 420, HIDDEN) }
  const lateStand = await stand(438.5, 20, 376.5, 3)
  await sleep(1500)
  if (FEATURE) {
    const told = touches.filter(t => t.type !== 'entity' && changed.has(cellKey(t.x, t.y, t.z)))
    check('no packet names a hidden block that changed', told.length === 0, told.slice(0, 8).map(t => `${t.type} ${t.x},${t.y},${t.z}`).join('; '))
  }
  expectEntity('an armour stand summoned out of sight', lateStand, false)
  // The break effect of a hidden block is rewritten for the player instead of dropped, which must happen only once.
  await must('setblock 413 45 410 air destroy', /Changed the block/)
  truth.set(413, 45, 410, ids.air)
  await sleep(500)
  check('the server survives the break effect of a hidden block', /players online/.test(await rcon.command('list').catch(() => '')))
  invariants('after the hidden changes')

  heading('An ore and a chest round a cave corner')
  await teleport(400.5, 30, 440.5)
  invariants('west end of the tunnel')
  expectHidden('ore round the corner', CORNER_ORE)
  expectHidden('chest round the corner', CORNER_CHEST)
  let worst = 0
  const walked = await flyTo(410.5, 30, 440.5, i => { if (i % 5 === 0) worst = Math.max(worst, findGhosts(bot.world, truth, bot.eye(), 48).length) })
  check('the player can fly to the corner', walked, `the server put the bot back to ${bot.pos.x},${bot.pos.y},${bot.pos.z}`)
  note(`most cells not yet revealed at any point of the flight: ${worst}`)
  await settle()
  invariants('at the corner')
  expectReal('ore, now in sight', CORNER_ORE)
  expectReal('chest, now in sight', CORNER_CHEST)

  heading('Digging into a room')
  await teleport(402.5, 30, 464.5)
  invariants('in front of the wall')
  expectHidden('room behind the wall', DIG_ROOM, DIG_ORE)
  expectEntity('the armour stand behind the wall', digStand, false)
  bot.dig(402, 31, 467, 2)
  const dug = await waitUntil(() => bot.world.get(402, 31, 467) === ids.air, 5000)
  check('a block dug by the player becomes air', dug >= 0)
  if (dug >= 0) truth.set(402, 31, 467, ids.air)
  await must('fill 402 30 467 402 31 469 air', /Successfully filled/)
  for (let z = 467; z <= 469; z++) for (let y = 30; y <= 31; y++) truth.set(402, y, z, ids.air)
  const limit = Number(opt['reveal-ms'])
  const inSight = () => findGhosts(bot.world, truth, bot.eye(), 48).length === 0 && notReal(DIG_CHEST).length === 0 && notReal(DIG_ORE).length === 0
  const took = await waitUntil(inSight, 10_000)
  check(`the room is revealed within ${limit} ms of breaking through`, took >= 0 && took <= limit, took < 0 ? 'not within 10 s' : `took ${took} ms`)
  note(`revealed ${took} ms after the wall was gone`)
  const met = await waitUntil(() => seesEntity(digStand), 5000)
  check('the armour stand in the opened room is sent', met >= 0)
  await settle()
  // A chest needs no data (the client makes its block entity from the block); a spawner's data is always sent.
  check('the data of the spawner in the opened room is sent', bot.world.blockEntities.has('402,30,476'))
  invariants('looking into the opened room')
  expectReal('chest and ore in the opened room', DIG_CHEST, DIG_ORE)

  heading('Teleporting into a cave')
  await teleport(...LOOKOUT)
  await teleport(362.5, 21, 433.5, {
    arrived: () => {
      const ghosts = findGhosts(bot.world, truth, bot.eye(), 48)
      check('no ghost block in sight three ticks after the teleport', ghosts.length === 0, list(ghosts))
    }
  })
  invariants('in the cave')
  expectReal('cells around the player', [360, 20, 430, 366, 25, 437])

  heading('Hiding what has been out of sight')
  await teleport(...LOOKOUT)
  if (FEATURE) {
    const wait = Number(opt.rehide) * 1000 + 15_000
    const hidden = await waitUntil(() => shown(DIG_ROOM).length === 0 && shown(DIG_ORE).length === 0 && shown(CAVE).length === 0, wait)
    check(`the opened room and the cave are hidden again (rehide-after-seconds: ${opt.rehide})`, hidden >= 0, list([DIG_ROOM, DIG_ORE, CAVE].flatMap(shown)))
    note(`hidden ${(hidden / 1000).toFixed(1)} s after leaving`)
    const gone = await waitUntil(() => !seesEntity(digStand), 5000)
    check('the armour stand is removed again', gone >= 0)
  }
  // Light of the opened room was sent while it was in sight.
  invariants('after hiding', { light: false })
  await teleport(402.5, 30, 464.5)
  invariants('back at the opened room')
  expectReal('chest and ore, seen again', DIG_CHEST, DIG_ORE)
  await teleport(...LOOKOUT)

  heading('Respawning')
  let respawned = false
  const onRespawn = () => { respawned = true }
  bot.on('dimension', onRespawn)
  await must('setworldspawn 400 64 400', /spawn point/i)
  await must(`kill ${BOT}`, /Killed/)
  if (await waitUntil(() => respawned, 20_000) < 0) throw new Error('the bot did not respawn')
  bot.off('dimension', onRespawn)
  await sleep(500)
  await teleport(...LOOKOUT)
  invariants('after respawning')
  expectHidden('sealed rooms', ROOM, DIG_ROOM, ...BURIED_ORES)

  heading('Spectator mode')
  await teleport(...ABOVE_ROOM)
  await must(`gamemode spectator ${BOT}`, /game mode/i)
  const all = await waitUntil(() => notReal(ROOM).length === 0, 20_000)
  check('a spectator is sent the real blocks', all >= 0, list(notReal(ROOM)))
  await waitForChunks()
  await settle()
  invariants('spectating', { allReal: true })
  check('a spectator is sent the armour stand in the room', await waitUntil(() => seesEntity(roomStand), 5000) >= 0)
  await must(`gamemode creative ${BOT}`, /game mode/i)
  bot.setFlying(true)
  if (FEATURE) {
    const back = await waitUntil(() => shown(ROOM).length === 0, 20_000)
    check('leaving spectator mode hides the blocks again', back >= 0, list(shown(ROOM)))
  }
  await waitForChunks()
  await settle()
  invariants('back in creative mode', { light: false })
  expectEntity('the armour stand in the room', roomStand, false)
}

/** A 32x32x32 block of the dimension's stone with a pocket for the player and a sealed room. */
async function otherDimension (name, stone, base) {
  heading(`Dimension change: ${name}`)
  const home = truth
  dimension = name
  truth = makeTruth(0, 256, () => base, () => ids[stone])
  await setRules(name)
  await forceload(368, 368, 431, 431)
  const room = [404, 52, 404, 410, 56, 410]
  const ore = [412, 34, 412, 412, 34, 412]
  // The box may already hold some of this block, and a fill that changes nothing is an error.
  await must(`execute in ${name} run fill 384 32 384 415 63 415 air`, /Successfully filled|No blocks were filled/)
  await fill(384, 32, 384, 415, 63, 415, stone)
  await fill(392, 40, 392, 395, 42, 395, 'air')
  await fill(...room, 'air')
  await put(406, 52, 406, 'chest')
  await put(408, 52, 406, 'torch')
  await put(412, 34, 412, 'nether_gold_ore')
  const uuid = await stand(407.5, 52, 408.5, 10)
  await teleport(393.5, 40, 393.5, {
    dimension: name,
    arrived: () => {
      const ghosts = findGhosts(bot.world, truth, bot.eye(), 32)
      check('no ghost block in sight three ticks after arriving', ghosts.length === 0, list(ghosts))
    }
  })
  check('the client is in the new dimension', bot.world.dimension === name, bot.world.dimension)
  invariants('in the pocket')
  expectHidden('sealed room and ore', room, ore)
  expectReal('the pocket', [392, 40, 392, 395, 42, 395])
  expectEntity('the armour stand in the sealed room', uuid, false)
  await must(`execute in ${name} run forceload remove all`, /force load/i)
  dimension = 'minecraft:overworld'
  truth = home
}

/** Bits per block and announced light of section 1 (y 16-31), the height of the sealed room, in each chunk's latest packet. */
const sectionsAtRoomHeight = new Map()

async function runScenes () {
  await join()
  bot.on('chunk', c => {
    if (bot.world.dimension !== 'minecraft:overworld') return
    const index = 1 - (bot.world.minY >> 4)
    // Light has one section more below the world.
    const light = `sky ${c.light.sky[index + 1] ?? 'absent'}, block ${c.light.block[index + 1] ?? 'absent'}`
    sectionsAtRoomHeight.set(chunkKey(c.cx, c.cz), { bits: c.sections[index].bits, light })
  })
  await must(`gamemode creative ${BOT}`, /game mode/i)
  await setRules('minecraft:overworld')
  await teleport(0.5, 66, 0.5)
  ids = await learnStates(STATES, 3, 64, 0)
  names = new Map(Object.entries(ids).map(([name, id]) => [id, name]))
  const layer = y => y === -64 ? ids.bedrock : y < 0 ? ids.deepslate : y < 60 ? ids.stone : y < 64 ? ids.dirt : ids.air
  truth = makeTruth(-64, 384, layer, y => y < 0 ? ids.deepslate : ids.stone)
  chunkLog.length = 0
  await buildOverworld()
  await overworldScenes()
  // Without the tickets the chunks can unload during the dimension changes and are read from disk afterwards.
  await must('forceload remove all', /force load/i)
  await otherDimension('minecraft:the_nether', 'netherrack', UNKNOWN)
  await otherDimension('minecraft:the_end', 'end_stone', ids.air)
  heading('Back in the overworld')
  await teleport(...LOOKOUT, { dimension: 'minecraft:overworld' })
  invariants('lookout after two dimension changes')
  expectHidden('sealed rooms', ROOM, DIG_ROOM, ...BURIED_ORES)
}

// ---------------------------------------------------------------- walk
const PROBE = 4 // blocks around the eye
const PROBE_SIZE = PROBE * 2 + 1
const COLUMN = { from: -52, to: 40 }

function writeDatapack (world) {
  const pack = path.join(world, 'datapacks', 'visibility')
  const functions = path.join(pack, 'data', 'visibility', 'function')
  fs.mkdirSync(functions, { recursive: true })
  fs.writeFileSync(path.join(pack, 'pack.mcmeta'), JSON.stringify({ pack: { description: 'FastPaper visibility test', min_format: [121, 0], max_format: [121, 0] } }))
  // Printed lists are cut after 128 entries, so every layer of the cube has a list of its own.
  const cube = [`data modify storage visibility:probe c set value {${Array.from({ length: PROBE_SIZE }, (_, i) => `l${i}:[]`).join(',')}}`]
  for (let y = 0; y < PROBE_SIZE; y++) {
    for (let i = 0; i < PROBE_SIZE ** 2; i++) {
      const at = `~${i % PROBE_SIZE - PROBE} ~${y - PROBE} ~${Math.floor(i / PROBE_SIZE) - PROBE}`
      cube.push(`execute if block ${at} #minecraft:replaceable run data modify storage visibility:probe c.l${y} append value ${i}`)
    }
  }
  fs.writeFileSync(path.join(functions, 'cube.mcfunction'), cube.join('\n') + '\n')
  const column = ['data modify storage visibility:probe c set value {l0:[]}']
  for (let y = COLUMN.from; y <= COLUMN.to; y++) {
    column.push(`execute if block ~ ${y} ~ #minecraft:air if block ~ ${y + 1} ~ #minecraft:air run data modify storage visibility:probe c.l0 append value ${y}`)
  }
  fs.writeFileSync(path.join(functions, 'column.mcfunction'), column.join('\n') + '\n')
}

/** Runs a probe function at a position and returns its lists of numbers. */
async function probe (name, x, y, z) {
  const ran = await rcon.command(`execute positioned ${x} ${y} ${z} run function visibility:${name}`)
  if (/unknown function|error/i.test(ran)) throw new Error(`the datapack is missing (--write-datapack): ${ran}`)
  const reply = await must('data get storage visibility:probe c', /has the following contents/)
  const lists = []
  for (const m of reply.matchAll(/"?l(\d+)"?: \[([^\]]*)\]/g)) lists[m[1]] = m[2].trim() ? m[2].split(',').map(Number) : []
  return lists
}

function random (seed) {
  return () => {
    seed = (seed + 0x6D2B79F5) | 0
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

async function runWalk () {
  await join()
  await must(`gamemode creative ${BOT}`, /game mode/i)
  await setRules('minecraft:overworld')
  await teleport(0.5, 220, 0.5)
  // A section holding nothing but air ignores another kind of air, so a stone keeps this one from being empty.
  await must('forceload add 3 0', /force load|No chunks were marked/i)
  await must('setblock 5 220 0 stone', /Changed the block/)
  ids = await learnStates({ stone: 'stone', deepslate: 'deepslate', cave_air: 'cave_air', void_air: 'void_air' }, 3, 220, 0)
  await must('setblock 5 220 0 air', /Changed the block/)
  names = new Map(Object.entries(ids).map(([name, id]) => [id, name]))
  const air = new Set([ids.air, ids.cave_air, ids.void_air])
  const replacement = y => y < 0 ? ids.deepslate : ids.stone
  const rand = random(Number(opt.seed))
  const total = { sites: 0, probes: 0, open: 0, ghosts: 0, late: 0, pockets: 0, blocked: 0 }
  const examples = []

  /** Cells around the eye that are open on the server, shown as the replacement, and in sight. */
  const look = async () => {
    const eye = bot.eye()
    const [bx, by, bz] = [eye.x, eye.y, eye.z].map(Math.floor)
    const snapshot = new Map()
    for (let dx = -PROBE; dx <= PROBE; dx++) {
      for (let dy = -PROBE; dy <= PROBE; dy++) {
        for (let dz = -PROBE; dz <= PROBE; dz++) snapshot.set(cellKey(bx + dx, by + dy, bz + dz), bot.world.get(bx + dx, by + dy, bz + dz))
      }
    }
    const layers = await probe('cube', bx, by, bz)
    const open = new Set()
    layers.forEach((layer, y) => layer.forEach(i => open.add(cellKey(bx + i % PROBE_SIZE - PROBE, by + y - PROBE, bz + Math.floor(i / PROBE_SIZE) - PROBE))))
    const blocked = (x, y, z) => !open.has(cellKey(x, y, z))
    const seen = []
    let pockets = 0
    for (const key of open) {
      const [x, y, z] = key.split(',').map(Number)
      if (snapshot.get(key) !== replacement(y)) continue
      if (centreVisible(blocked, eye, x, y, z)) seen.push(key)
      else pockets++
    }
    return { open: open.size, seen, pockets }
  }
  const strict = async where => {
    await settle(400, 10_000)
    const r = await look()
    total.probes++
    total.open += r.open
    total.pockets += r.pockets
    total.ghosts += r.seen.length
    if (r.seen.length && examples.length < 10) examples.push(`${where}, eye ${Object.values(bot.eye()).map(v => v.toFixed(2)).join(',')}: ${r.seen.slice(0, 4).join(' ')}`)
  }
  const quick = async () => { total.late += (await look()).seen.length }

  /** A way through cells the client sees as air, two high, to one of the farthest cells it can reach. */
  const route = () => {
    const start = [bot.pos.x, bot.pos.y, bot.pos.z].map(Math.floor)
    const free = (x, y, z) => air.has(bot.world.get(x, y, z)) && air.has(bot.world.get(x, y + 1, z))
    const from = new Map([[cellKey(...start), null]])
    const queue = [start]
    for (let i = 0; i < queue.length && queue.length < 6000; i++) {
      const [x, y, z] = queue[i]
      for (const [dx, dy, dz] of [[1, 0, 0], [-1, 0, 0], [0, 0, 1], [0, 0, -1], [0, 1, 0], [0, -1, 0]]) {
        const next = [x + dx, y + dy, z + dz]
        const key = cellKey(...next)
        if (from.has(key) || next[1] > 50 || Math.abs(next[0] - start[0]) > 16 || Math.abs(next[2] - start[2]) > 16 || !free(...next)) continue
        from.set(key, queue[i])
        queue.push(next)
      }
    }
    const goal = queue[queue.length - 1 - Math.floor(rand() * Math.min(queue.length, 40))]
    const cells = []
    for (let c = goal; c; c = from.get(cellKey(...c))) cells.unshift(c)
    return cells.slice(1)
  }

  for (let site = 0; site < Number(opt.sites); site++) {
    const sx = Math.floor((site % 4 - 2) * 192 + rand() * 64)
    const sz = Math.floor((Math.floor(site / 4) - 1) * 192 + rand() * 64)
    await teleport(sx + 0.5, 220, sz + 0.5)
    let found = null
    for (let tries = 0; tries < 24 && !found; tries++) {
      const x = sx + Math.floor((rand() - 0.5) * 64)
      const z = sz + Math.floor((rand() - 0.5) * 64)
      const [heights] = await probe('column', x, 0, z)
      if (heights?.length) found = [x, heights[Math.floor(rand() * heights.length)], z]
    }
    if (!found) {
      note(`site ${site + 1}: no cave under ${sx},${sz}`)
      continue
    }
    total.sites++
    await teleport(found[0] + 0.5, found[1], found[2] + 0.5, { arrived: quick })
    await strict(`arriving at site ${site + 1}`)
    for (let hop = 0; hop < Number(opt.hops); hop++) {
      const cells = route()
      if (!cells.length) break
      let moved = true
      for (let i = 0; i < cells.length && moved; i++) {
        moved = await flyTo(cells[i][0] + 0.5, cells[i][1], cells[i][2] + 0.5)
        if (i % 4 === 3) await quick()
      }
      if (!moved) total.blocked++
      await strict(`site ${site + 1}, hop ${hop + 1}`)
    }
    console.log(`  site ${site + 1}: ${found.join(',')} done, ghosts so far ${total.ghosts}, late ${total.late}`)
  }

  heading('Walk result')
  console.log(`  sites ${total.sites}, settled probes ${total.probes}, open cells compared ${total.open}`)
  console.log(`  ghost blocks (open on the server, in sight, still the replacement once settled): ${total.ghosts}`)
  console.log(`  late cells (the same, but while moving or three ticks after a teleport): ${total.late}`)
  console.log(`  separate air pockets correctly shown as the replacement: ${total.pockets}`)
  console.log(`  flights the server stopped: ${total.blocked}`)
  check('caves were found', total.sites > 0 && total.open > 0)
  check('no ghost blocks', total.ghosts === 0, examples.join('\n          '))
  if (!FEATURE) check('no open cell is replaced with the feature off', total.pockets + total.late === 0)
}

// ---------------------------------------------------------------- stats
async function runStats () {
  await join()
  await must(`gamemode creative ${BOT}`, /game mode/i)
  bot.traffic.clear()
  // Far enough from the spawn that every chunk is sent after the counters were cleared.
  await teleport(2000.5, 100, 2000.5)
  await waitForChunks(5)
  await settle(3000, 180_000)
  const of = id => bot.traffic.get(id) ?? { packets: 0, raw: 0, wire: 0 }
  const rows = {
    chunks: of(PLAY_CLIENTBOUND.LEVEL_CHUNK_WITH_LIGHT),
    'section updates': of(PLAY_CLIENTBOUND.SECTION_BLOCKS_UPDATE),
    'block updates': of(PLAY_CLIENTBOUND.BLOCK_UPDATE),
    'block entities': of(PLAY_CLIENTBOUND.BLOCK_ENTITY_DATA),
    'light updates': of(PLAY_CLIENTBOUND.LIGHT_UPDATE)
  }
  heading(`Data received with the feature ${opt.feature} (bytes; "network" is after compression)`)
  for (const [name, t] of Object.entries(rows)) console.log(`  ${name.padEnd(16)} ${String(t.packets).padStart(7)} packets ${String(t.raw).padStart(12)} raw ${String(t.wire).padStart(12)} network`)
  console.log('STATS ' + JSON.stringify({ feature: opt.feature, ...rows }))
  check('chunks were received', rows.chunks.packets > 0)
}

// ---------------------------------------------------------------- main
async function main () {
  if (opt['write-datapack']) return writeDatapack(path.resolve(opt['write-datapack']))
  if (opt.rcon) {
    const console_ = await new Rcon({ host: opt.host, port: Number(opt['rcon-port']), password: process.env.VISIBILITY_RCON_PASSWORD ?? '' }).connect()
    console.log(await console_.command(opt.rcon))
    return console_.close()
  }
  if (opt.walk) await runWalk()
  else if (opt.stats) await runStats()
  else await runScenes()
  bot.close()
  rcon.close()
  console.log(`\n${passed} checks passed, ${failures.length} failed`)
  for (const f of failures) console.log(`  failed: ${f}`)
  process.exitCode = failures.length ? 1 : 0
}

main().catch(e => {
  console.error(`\nThe test could not finish: ${e.stack}`)
  if (failures.length) console.error(`Failed before that: ${failures.join('; ')}`)
  process.exit(2)
})
