// FastPaper - what the visibility tests know about the real world, and the rules a client's copy is checked against.
//
// Truth is the test's own record of what it built, kept apart from everything the server sends. The checks follow
// from what a client may be shown, not from how the server works it out:
//   - every cell is the real block or the replacement for its height and dimension;
//   - surface cells (at or above the lowest ground of the 3x3 columns around them) are real;
//   - every cell a straight ray from the eye reaches through open cells is real (no ghost blocks);
//   - a section that shows nothing but the replacement carries no palette, count, block entity or light that says more.
import { cellKey, chunkKey } from './visibility-protocol.mjs'

/** Truth values that are not state ids. */
export const UNKNOWN = -2 // not built by the test: only the ray and leak checks that need no truth apply
export const HIDDEN = -3 // changed by the server itself (a piston): must be received as the replacement

const AIR = 0
const mod16 = v => v & 15
const at = (x, y, z) => mod16(y) << 8 | mod16(z) << 4 | mod16(x)

export class Truth {
  /**
   * @param base y -> state id (or UNKNOWN) of the untouched world
   * @param isOpaque state id -> whether it is a full cube nothing can be seen through
   * @param isGround state id -> whether it counts as ground (opaque, no leaf)
   * @param same (real, received) -> whether two state ids count as the same block
   */
  constructor ({ minY, height, base, replacement, isOpaque, isGround = isOpaque, same = (a, b) => a === b, valuables = new Set() }) {
    Object.assign(this, { minY, maxY: minY + height - 1, base, replacement, isOpaque, isGround, same, valuables })
    this.edited = new Map() // section key -> Int32Array
    this.baseSections = new Map()
    this.blockEntities = new Set()
    this.groundCache = new Map()
  }

  baseSection (sy) {
    let s = this.baseSections.get(sy)
    if (!s) {
      s = new Int32Array(4096)
      for (let y = 0; y < 16; y++) s.fill(this.base(sy * 16 + y), y << 8, (y + 1) << 8)
      this.baseSections.set(sy, s)
    }
    return s
  }

  section (sx, sy, sz) { return this.edited.get(`${sx},${sy},${sz}`) ?? this.baseSection(sy) }
  get (x, y, z) { return y < this.minY || y > this.maxY ? AIR : this.section(x >> 4, y >> 4, z >> 4)[at(x, y, z)] }

  set (x, y, z, id, blockEntity = false) {
    const key = `${x >> 4},${y >> 4},${z >> 4}`
    let s = this.edited.get(key)
    if (!s) this.edited.set(key, s = this.baseSection(y >> 4).slice())
    s[at(x, y, z)] = id
    if (blockEntity) this.blockEntities.add(cellKey(x, y, z))
    else this.blockEntities.delete(cellKey(x, y, z))
    this.groundCache.delete(chunkKey(x >> 4, z >> 4))
  }

  /** y of the highest ground block of each column of a chunk (minY - 1 for none, UNKNOWN columns give maxY + 1). */
  ground (cx, cz) {
    const key = chunkKey(cx, cz)
    let g = this.groundCache.get(key)
    if (g) return g
    g = new Int32Array(256).fill(this.minY - 1)
    let open = 256
    const done = new Uint8Array(256)
    for (let sy = this.maxY >> 4; sy >= this.minY >> 4 && open > 0; sy--) {
      const s = this.section(cx, sy, cz)
      for (let y = 15; y >= 0 && open > 0; y--) {
        for (let c = 0; c < 256; c++) {
          if (done[c]) continue
          const id = s[y << 8 | c]
          if (id === UNKNOWN || (id !== HIDDEN && this.isGround(id))) {
            g[c] = id === UNKNOWN ? this.maxY + 1 : sy * 16 + y
            done[c] = 1
            open--
          }
        }
      }
    }
    this.groundCache.set(key, g)
    return g
  }

  groundAt (x, z) { return this.ground(x >> 4, z >> 4)[mod16(z) << 4 | mod16(x)] }

  /** Lowest y of a column from which every cell upwards belongs to the surface. */
  surfaceFrom (x, z) {
    let min = Infinity
    for (let dx = -1; dx <= 1; dx++) for (let dz = -1; dz <= 1; dz++) min = Math.min(min, this.groundAt(x + dx, z + dz))
    return min
  }
}

/**
 * Walks the cells of a straight line (Amanatides-Woo). `visit(x, y, z, face)` returns true to stop there; face is
 * the axis crossed to enter the cell. Returns whether the walk was stopped.
 */
export function walkRay (ox, oy, oz, dx, dy, dz, length, visit) {
  const o = [ox, oy, oz]
  const d = [dx, dy, dz]
  const cell = o.map(Math.floor)
  const step = d.map(Math.sign)
  const delta = d.map(v => v === 0 ? Infinity : Math.abs(1 / v))
  const next = d.map((v, i) => v === 0 ? Infinity : (v > 0 ? cell[i] + 1 - o[i] : o[i] - cell[i]) * delta[i])
  let axis = -1
  for (;;) {
    if (visit(cell[0], cell[1], cell[2], axis)) return true
    axis = next[0] < next[1] ? (next[0] < next[2] ? 0 : 2) : (next[1] < next[2] ? 1 : 2)
    if (next[axis] > length) return false
    cell[axis] += step[axis]
    next[axis] += delta[axis]
  }
}

/** Whether the line from an eye to a point inside or on cell x,y,z meets no blocked cell before that cell. */
export function lineReaches (blocked, eye, point, x, y, z) {
  const d = [point[0] - eye.x, point[1] - eye.y, point[2] - eye.z]
  const length = Math.hypot(...d)
  if (length === 0) return true
  let reached = false
  walkRay(eye.x, eye.y, eye.z, d[0] / length, d[1] / length, d[2] / length, length + 1e-6, (cx, cy, cz) => {
    if (cx === x && cy === y && cz === z) return (reached = true)
    return blocked(cx, cy, cz)
  })
  return reached
}

/** Whether the centre of one of the faces turned to the eye is in a clear line from the eye. */
export function centreVisible (blocked, eye, x, y, z) {
  const points = []
  // Just inside the cell, so that rounding cannot put the end of the line into the neighbour.
  const inset = 1e-3
  if (eye.x < x) points.push([x + inset, y + 0.5, z + 0.5]); else if (eye.x > x + 1) points.push([x + 1 - inset, y + 0.5, z + 0.5])
  if (eye.y < y) points.push([x + 0.5, y + inset, z + 0.5]); else if (eye.y > y + 1) points.push([x + 0.5, y + 1 - inset, z + 0.5])
  if (eye.z < z) points.push([x + 0.5, y + 0.5, z + inset]); else if (eye.z > z + 1) points.push([x + 0.5, y + 0.5, z + 1 - inset])
  // No face is turned to an eye inside the cell.
  return points.length === 0 || points.some(p => lineReaches(blocked, eye, p, x, y, z))
}

/** `count` directions spread evenly over the sphere. */
export function sphereDirections (count) {
  const golden = Math.PI * (3 - Math.sqrt(5))
  return Array.from({ length: count }, (_, i) => {
    const y = 1 - 2 * (i + 0.5) / count
    const r = Math.sqrt(1 - y * y)
    return [Math.cos(golden * i) * r, y, Math.sin(golden * i) * r]
  })
}
const DIRECTIONS = sphereDirections(8000)

/** Ghost blocks: cells in a clear line from the eye that the client has as something else than the real block. */
export function findGhosts (world, truth, eye, range = 96) {
  const ghosts = new Map()
  const blocked = (x, y, z) => { const id = truth.get(x, y, z); return id === UNKNOWN || id === HIDDEN || truth.isOpaque(id) }
  for (const [dx, dy, dz] of DIRECTIONS) {
    walkRay(eye.x, eye.y, eye.z, dx, dy, dz, range, (x, y, z) => {
      if (y < truth.minY || y > truth.maxY) return true
      const got = world.get(x, y, z)
      if (got === -1) return true
      const real = truth.get(x, y, z)
      if (real === UNKNOWN || real === HIDDEN) return true
      if (!truth.same(real, got)) {
        // Valuables are revealed by a line-of-sight test of their own, which looks at chosen points of the block and
        // not at every one, so a sliver of one may stay hidden.
        if (!truth.valuables.has(real) || centreVisible(blocked, eye, x, y, z)) ghosts.set(cellKey(x, y, z), { x, y, z, real, got })
      }
      return truth.isOpaque(real)
    })
  }
  return [...ghosts.values()]
}

/** Compares every loaded cell with the truth. `allReal`: nothing may be replaced (feature off, spectator). */
export function compareWorld (world, truth, { allReal = false } = {}) {
  const wrong = [] // neither the real block nor the replacement
  const masked = [] // replaced although it has to be real
  const leaked = [] // HIDDEN cells shown as something else
  let cells = 0
  let hidden = 0
  const add = (list, v) => { if (list.length < 1000) list.push(v) }
  for (const { cx, cz, sections } of world.chunks.values()) {
    const surface = new Int32Array(256)
    for (let c = 0; c < 256; c++) surface[c] = truth.surfaceFrom(cx * 16 + (c & 15), cz * 16 + (c >> 4))
    sections.forEach((got, index) => {
      const sy = index + (world.minY >> 4)
      const real = truth.section(cx, sy, cz)
      const uniform = typeof got === 'number'
      for (let i = 0; i < 4096; i++) {
        const want = real[i]
        if (want === UNKNOWN) continue
        cells++
        const have = uniform ? got : got[i]
        if (want === have) continue
        const y = sy * 16 + (i >> 8)
        const replacement = truth.replacement(y)
        const cell = () => ({ x: cx * 16 + (i & 15), y, z: cz * 16 + (i >> 4 & 15), real: want, got: have })
        if (want === HIDDEN) {
          if (have !== replacement && !allReal) add(leaked, cell())
          continue
        }
        if (truth.same(want, have)) continue
        if (have !== replacement) add(wrong, cell())
        else if (allReal || y >= surface[i & 255]) add(masked, cell())
        else hidden++
      }
    })
  }
  return { cells, hidden, wrong, masked, leaked }
}

/** True when the section exists for the client and shows nothing but the replacement. */
export function sectionIsReplaced (cells, sy, replacement) {
  if (cells === undefined) return false
  for (let y = 0; y < 16; y++) {
    const want = replacement(sy * 16 + y)
    if (typeof cells === 'number') {
      if (cells !== want) return false
    } else {
      for (let i = y << 8; i < (y + 1) << 8; i++) if (cells[i] !== want) return false
    }
  }
  return true
}

/**
 * Checks one chunk packet as it was sent, before later updates: counts and palettes must describe the cells that were
 * sent and nothing else. `known` holds the state ids whose emptiness and fluids are known (air is 0, no fluids).
 */
export function checkChunkPacket (packet, minY, truth, known) {
  const problems = []
  packet.sections.forEach((s, index) => {
    const sy = index + (minY >> 4)
    const where = `section ${packet.cx},${sy},${packet.cz}`
    const uniform = typeof s.cells === 'number'
    const used = new Set(uniform ? [s.cells] : s.cells)
    if (s.palette && s.bits !== 0) {
      // An entry no cell uses is normal in a section sent as it is. It is a leak when the real section holds that
      // block in a cell the client was sent as the replacement.
      // Cells whose real state counts as the same as the sent one (leaves, by distance to a log) hide nothing.
      const hidden = new Set(truth.section(packet.cx, sy, packet.cz).filter((id, i) => !truth.same(id, uniform ? s.cells : s.cells[i])))
      for (const id of s.palette) if (!used.has(id) && hidden.has(id)) problems.push(`${where} lists state ${id} in its palette but shows it nowhere`)
    }
    if ([...used].every(id => known.has(id))) {
      const filled = uniform ? (s.cells === AIR ? 0 : 4096) : s.cells.reduce((n, id) => n + (id === AIR ? 0 : 1), 0)
      if (s.nonEmpty !== filled) problems.push(`${where} says ${s.nonEmpty} blocks, shows ${filled}`)
      if (s.fluid !== 0) problems.push(`${where} says ${s.fluid} fluids, shows none`)
    }
  })
  const sent = (x, y, z) => {
    const cells = packet.sections[(y - minY) >> 4]?.cells
    return typeof cells === 'number' ? cells : cells?.[at(x, y, z)]
  }
  const listed = new Set(packet.blockEntities.map(be => cellKey(be.x, be.y, be.z)))
  for (const be of packet.blockEntities) {
    if (sent(be.x, be.y, be.z) === truth.replacement(be.y)) problems.push(`block entity data sent for the hidden cell ${be.x},${be.y},${be.z}`)
  }
  for (const key of truth.blockEntities) {
    const [x, y, z] = key.split(',').map(Number)
    if (x >> 4 === packet.cx && z >> 4 === packet.cz && sent(x, y, z) === truth.get(x, y, z) && !listed.has(key)) {
      problems.push(`the chunk shows the block entity at ${key} but does not list it`)
    }
  }
  return problems
}

/** Light arrays for sections in the middle of 3x3x3 sections that show nothing but the replacement. */
export function findHiddenLight (world, truth, cx, cz, light) {
  const problems = []
  const minSection = world.minY >> 4
  for (const layer of ['sky', 'block']) {
    light[layer].forEach((state, i) => {
      if (state !== 'data') return
      const sy = minSection - 1 + i
      for (let dx = -1; dx <= 1; dx++) {
        for (let dz = -1; dz <= 1; dz++) {
          for (let dy = -1; dy <= 1; dy++) {
            if (!sectionIsReplaced(world.section(cx + dx, sy + dy, cz + dz), sy + dy, truth.replacement)) return
          }
        }
      }
      problems.push(`${layer} light sent for the hidden section ${cx},${sy},${cz}`)
    })
  }
  return problems
}
