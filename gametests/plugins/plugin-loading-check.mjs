// Builds the test plugins in src/, boots a server jar with them and checks how they were enabled.
// Started by plugin-loading-check.ps1, which documents the options.
import { execFile, spawn, spawnSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseArgs, promisify } from 'node:util'

const HERE = path.dirname(fileURLToPath(import.meta.url))
const LIBRARY = 'com.vdurmont:semver4j:3.1.0'
const LIBRARY_URL = 'https://repo.maven.apache.org/maven2/com/vdurmont/semver4j/3.1.0/semver4j-3.1.0.jar'
const run = promisify(execFile)

const { values: opt } = parseArgs({ options: {
  jar: { type: 'string' }, 'work-dir': { type: 'string' }, java: { type: 'string' }, javac: { type: 'string' },
  mode: { type: 'string', default: 'both' }, repeat: { type: 'string', default: '1' }, port: { type: 'string', default: '25615' },
  memory: { type: 'string', default: '2G' }, timeout: { type: 'string', default: '120' }
} })
const WORK = opt['work-dir']
const RUNTIME = path.join(WORK, 'runtime')
const servers = new Set()

// ---- test plugins ------------------------------------------------------------------------------------------------

// name: [main class, plugin.yml extras, config.yml values]
const PLUGINS = {
  Slow1: ['Slow', {}, { delay: 600 }],
  Slow2: ['Slow', {}, { delay: 600 }],
  Slow3: ['Slow', {}, { delay: 600 }],
  Slow4: ['Slow', {}, { delay: 600 }],
  Early1: ['Slow', { load: 'STARTUP' }, { delay: 300 }],
  Early2: ['Slow', { load: 'STARTUP' }, { delay: 300 }],
  ChainA: ['Slow', {}, { delay: 300 }],
  ChainB: ['Slow', { depend: ['ChainA'] }, { delay: 200, 'expect-enabled': 'ChainA' }],
  ChainC: ['Slow', { depend: ['ChainB'] }, { delay: 0, 'expect-enabled': 'ChainB' }],
  PaperUser: ['Slow', { paper: 'ChainA' }, { delay: 0, 'expect-enabled': 'ChainA' }],
  SoftTarget: ['Slow', {}, { delay: 300 }],
  SoftUser: ['Slow', { softdepend: ['SoftTarget', 'NotInstalled'] }, { delay: 0, 'expect-enabled': 'SoftTarget' }],
  BeforeFirst: ['Slow', { loadbefore: ['BeforeSecond'] }, { delay: 300 }],
  BeforeSecond: ['Slow', {}, { delay: 0, 'expect-enabled': 'BeforeFirst' }],
  LookupTarget: ['Slow', {}, { delay: 500 }],
  LookupAsker: ['Lookup', {}, { delay: 0, target: 'LookupTarget' }],
  LockTarget: ['Api', {}, { delay: 500, uses: 'recipe' }],
  LockAsker: ['Lookup', {}, { delay: 0, target: 'LockTarget', 'recipe-first': true }],
  ServiceProvider: ['Service', {}, { delay: 400, provide: true }],
  ServiceAsker: ['Service', {}, { delay: 0 }],
  ApiRecipe: ['Api', {}, { uses: 'recipe' }],
  ApiScoreboard: ['Api', {}, { uses: 'scoreboard' }],
  ApiEvent: ['Api', {}, { uses: 'event' }],
  ApiChunk: ['Api', {}, { uses: 'chunk' }],
  ApiCommand: ['Api', {}, { uses: 'command' }],
  ApiWorld: ['Api', {}, { uses: 'world' }],
  Listen1: ['Listen', {}, { delay: 250 }],
  Listen2: ['Listen', {}, { delay: 180 }],
  Listen3: ['Listen', {}, { delay: 110 }],
  Listen4: ['Listen', {}, { delay: 40 }],
  Bulk1: ['Bulk', { commands: ['bulkshared'] }, { delay: 60 }],
  Bulk2: ['Bulk', { commands: ['bulkshared'] }, { delay: 40 }],
  Bulk3: ['Bulk', { commands: ['bulkshared'] }, { delay: 20 }],
  Bulk4: ['Bulk', { commands: ['bulkshared'] }, { delay: 0 }],
  Thrower: ['Thrower', {}, { delay: 100 }],
  ThrowerUser: ['Slow', { depend: ['Thrower'] }, { 'expect-enabled': 'Thrower' }],
  SyncOnly: ['Api', {}, { delay: 50, uses: 'recipe' }],
  OldApi: ['OldApi', { api: '1.20' }, {}],
  Changing: ['Changing', { api: '1.20' }, {}],
  Library1: ['Library', { libraries: [LIBRARY] }, {}],
  Library2: ['Library', { libraries: [LIBRARY] }, {}],
  AllEarlier: ['LookupAll', {}, {}],
  ZReport: ['Report', {}, {}, 'Report']
}
// [plugin, what must have finished before it starts]
const ORDERED = [['ChainB', 'ChainA'], ['ChainC', 'ChainB'], ['PaperUser', 'ChainA'], ['SoftUser', 'SoftTarget'], ['BeforeSecond', 'BeforeFirst'],
  ['ThrowerUser', 'Thrower']]

const yaml = (value) => Object.entries(value).map(([key, entry]) => `${key}: ${JSON.stringify(entry)}`).join('\n') + '\n'

function descriptor(name, main, extra) {
  const base = { name, version: '1', main: `plt.${main}`, 'api-version': extra.api ?? '26.3' }
  if (extra.paper) {
    return ['paper-plugin.yml', yaml({ ...base, dependencies: { server: { [extra.paper]: { load: 'BEFORE', required: true } } } })]
  }
  const { api, commands, ...rest } = extra
  if (commands) rest.commands = Object.fromEntries(commands.map((command) => [command, { description: name }]))
  return ['plugin.yml', yaml({ ...base, ...rest })]
}

const crcTable = Array.from({ length: 256 }, (_, n) => {
  for (let k = 0; k < 8; k++) n = n & 1 ? 0xedb88320 ^ (n >>> 1) : n >>> 1
  return n >>> 0
})
const crc32 = (data) => {
  let crc = 0xffffffff
  for (const byte of data) crc = crcTable[(crc ^ byte) & 0xff] ^ (crc >>> 8)
  return (crc ^ 0xffffffff) >>> 0
}

// A jar is a zip; stored entries need no compressor.
function writeJar(file, entries) {
  const parts = []
  const central = []
  let offset = 0
  for (const [name, content] of entries) {
    const nameBytes = Buffer.from(name)
    const data = Buffer.from(content)
    const common = Buffer.alloc(26)
    common.writeUInt16LE(20, 0)
    common.writeUInt16LE(0x21, 8) // 1980-01-01
    common.writeUInt32LE(crc32(data), 10)
    common.writeUInt32LE(data.length, 14)
    common.writeUInt32LE(data.length, 18)
    common.writeUInt16LE(nameBytes.length, 22)
    parts.push(Buffer.from('PK\x03\x04', 'latin1'), common, nameBytes, data)
    const tail = Buffer.alloc(14)
    tail.writeUInt32LE(offset, 10)
    central.push(Buffer.from('PK\x01\x02\x14\x00', 'latin1'), common, tail, nameBytes)
    offset += 30 + nameBytes.length + data.length
  }
  const directory = Buffer.concat(central)
  const end = Buffer.alloc(22)
  end.write('PK\x05\x06', 'latin1')
  end.writeUInt16LE(entries.length, 8)
  end.writeUInt16LE(entries.length, 10)
  end.writeUInt32LE(directory.length, 12)
  end.writeUInt32LE(offset, 16)
  fs.writeFileSync(file, Buffer.concat([...parts, directory, end]))
}

const jarsIn = (dir) => fs.readdirSync(dir, { recursive: true }).filter((file) => file.endsWith('.jar')).map((file) => path.join(dir, file))

async function buildPlugins() {
  const build = path.join(WORK, 'plugins')
  fs.rmSync(build, { recursive: true, force: true })
  const library = path.join(WORK, 'semver4j-3.1.0.jar')
  if (!fs.existsSync(library)) {
    const response = await fetch(LIBRARY_URL)
    if (!response.ok) throw new Error(`${LIBRARY_URL}: HTTP ${response.status}`)
    fs.writeFileSync(library, Buffer.from(await response.arrayBuffer()))
  }
  const classpath = [...jarsIn(path.join(RUNTIME, 'libraries')), library].join(path.delimiter)
  const compile = async (sources, target) => {
    fs.mkdirSync(target, { recursive: true })
    const args = path.join(target, '..', path.basename(target) + '.args')
    const quote = (text) => `"${text.replaceAll('\\', '/')}"`
    fs.writeFileSync(args, ['-nowarn', '-proc:none', '-encoding', 'UTF-8', '--release', '25', '-d', quote(target), '-cp', quote(classpath), ...sources.map(quote)].join('\n'))
    await run(opt.javac, ['@' + args])
  }
  const sources = fs.readdirSync(path.join(HERE, 'src/plt')).map((file) => path.join(HERE, 'src/plt', file))
  const shared = ['Kit', 'Base'].map((name) => path.join(HERE, `src/plt/${name}.java`))
  const classes = path.join(build, 'classes')
  const changed = path.join(build, 'classes-changed')
  await Promise.all([compile(sources, classes), compile([path.join(HERE, 'src-changed/plt/Changing.java'), ...shared], changed)])

  const jar = (name, from, target) => {
    const [main, extra, config] = PLUGINS[name]
    const [file, text] = descriptor(name === 'ZReport' ? 'Report' : name, main, extra)
    const entries = [['META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\r\n\r\n'], [file, text], ['config.yml', yaml(config)]]
    for (const own of fs.readdirSync(path.join(from, 'plt'))) {
      // Only what the plugin uses, so no plugin can load another one's main class from its own jar.
      if (new RegExp(`^(Kit|Base|Recipes|${main})(\\$.*)?\\.class$`).test(own)) entries.push([`plt/${own}`, fs.readFileSync(path.join(from, 'plt', own))])
    }
    writeJar(path.join(target, `${name}.jar`), entries)
  }
  const jars = path.join(build, 'jars')
  const jarsChanged = path.join(build, 'jars-changed')
  fs.mkdirSync(jars)
  fs.mkdirSync(jarsChanged)
  for (const name of Object.keys(PLUGINS)) jar(name, classes, jars)
  jar('Changing', changed, jarsChanged)
  return { jars, jarsChanged }
}

// ---- servers -----------------------------------------------------------------------------------------------------

const CACHE = 'cache/fastpaper-plugins'
const cacheFiles = (dir) => {
  const cache = path.join(dir, CACHE)
  return fs.existsSync(cache) ? fs.readdirSync(cache, { recursive: true }).map((file) => path.join(cache, file)).filter((file) => fs.statSync(file).isFile()) : []
}

function prepareFolder(dir, port, jars) {
  for (const old of ['world', 'world_nether', 'world_the_end', 'plt_world', 'plugins', 'libraries', CACHE]) {
    fs.rmSync(path.join(dir, old), { recursive: true, force: true })
  }
  fs.mkdirSync(path.join(dir, 'plugins'), { recursive: true })
  fs.cpSync(jars, path.join(dir, 'plugins'), { recursive: true })
  fs.writeFileSync(path.join(dir, 'eula.txt'), 'eula=true\n')
  fs.writeFileSync(path.join(dir, 'bukkit.yml'), 'settings:\n  allow-end: false\n')
  fs.writeFileSync(path.join(dir, 'server.properties'), ['online-mode=false', 'server-ip=127.0.0.1', `server-port=${port}`, 'enable-rcon=false',
    'enable-query=false', 'max-players=1', 'allow-nether=false', 'generate-structures=false', 'level-type=minecraft\\:flat',
    'generator-settings={"layers"\\:[],"biome"\\:"minecraft\\:the_void"}', 'view-distance=2', 'simulation-distance=2', 'motd=plugin-loading-check', ''].join('\n'))
}

async function boot(dir, label, flags) {
  const results = path.join(dir, `${label}.tsv`)
  const log = path.join(dir, `${label}.log`)
  fs.rmSync(results, { force: true })
  const out = fs.openSync(log, 'w')
  const started = Date.now()
  const child = spawn(opt.java, [`-Xms${opt.memory}`, `-Xmx${opt.memory}`, '-Dcom.mojang.eula.agree=true', '-Ddisable.watchdog=true', `-DbundlerRepoDir=${RUNTIME}`,
    `-Dplt.results=${results}`, '-Dfastpaper.plugins.async.syncPlugins=SyncOnly', ...flags, '-jar', opt.jar, '--nogui', '--noconsole'],
  { cwd: dir, stdio: ['ignore', out, out], windowsHide: true })
  fs.closeSync(out)
  servers.add(child)
  let exit = null
  child.once('error', (error) => { exit = error.message })
  child.once('exit', (code, signal) => { exit = code ?? signal })
  let hung = false
  while (exit === null) {
    await new Promise((resolve) => setTimeout(resolve, 200))
    if (exit === null && Date.now() - started > Number(opt.timeout) * 1000) {
      hung = true
      // Written next to the log, since it shows which plugins wait for each other.
      const dump = spawnSync(path.join(path.dirname(opt.javac), 'jstack'), ['-l', String(child.pid)], { encoding: 'utf8', timeout: 20000 })
      fs.writeFileSync(path.join(dir, `${label}-threads.txt`), (dump.stdout ?? '') + (dump.stderr ?? ''))
      child.kill('SIGKILL')
      while (exit === null) await new Promise((resolve) => setTimeout(resolve, 100))
    }
  }
  servers.delete(child)
  return { label, log, results, exit, hung, seconds: (Date.now() - started) / 1000 }
}

// ---- checks ------------------------------------------------------------------------------------------------------

function read(boot) {
  const facts = new Map()
  const events = new Map()
  const heard = []
  const text = fs.existsSync(boot.results) ? fs.readFileSync(boot.results, 'utf8') : ''
  for (const line of text.split('\n').filter(Boolean)) {
    const [type, a, b, c, d] = line.split('\t')
    if (type === 'fact') {
      facts.set(`${a}.${b}`, c)
    } else if (c === 'heard') {
      heard.push(b)
    } else {
      events.set(`${b}.${c}`, { at: BigInt(a), thread: d })
    }
  }
  facts.set('Report.listener-order', heard.join(','))
  return { facts, events, log: fs.readFileSync(boot.log, 'utf8') }
}

function check(boot, async, version) {
  const problems = []
  const expect = (ok, text) => { if (!ok) problems.push(text) }
  const { facts, events, log } = read(boot)
  if (boot.hung) return { problems: [`did not finish within ${opt.timeout}s; threads in ${boot.label}-threads.txt`], facts }
  if (!events.has('Report.done')) return { problems: [`the server ended (exit ${boot.exit}) before the plugins had reported`], facts }
  expect(boot.exit === 0, `exit code ${boot.exit}`)

  const names = Object.keys(PLUGINS).map((name) => name === 'ZReport' ? 'Report' : name)
  const order = facts.get('Report.load-order').split(',')
  expect(names.every((name) => order.includes(name)), `not loaded: ${names.filter((name) => !order.includes(name))}`)
  expect(facts.get('Report.disabled') === 'Thrower', `disabled plugins: "${facts.get('Report.disabled')}", expected only Thrower`)
  for (const [plugin, dependency] of ORDERED) {
    const start = events.get(`${plugin}.start`)
    const end = events.get(`${dependency}.end`)
    expect(start && end && start.at >= end.at, `${plugin} started before ${dependency} had finished`)
  }
  const expected = {
    'ChainB.sees-ChainA': 'true', 'ChainC.sees-ChainB': 'true', 'PaperUser.sees-ChainA': 'true', 'SoftUser.sees-SoftTarget': 'true',
    'BeforeSecond.sees-BeforeFirst': 'true', 'ThrowerUser.sees-Thrower': 'false',
    'ApiRecipe.result': 'true', 'ApiScoreboard.result': 'true', 'ApiEvent.result': '1', 'ApiChunk.result': 'GOLD_BLOCK true',
    'ApiCommand.result': 'true', 'ApiCommand.ran': 'pltdynamic', 'ApiWorld.result': 'true', 'SyncOnly.result': 'true',
    'OldApi.cow': 'AbstractCow', 'OldApi.source': 'OldApi.jar', 'OldApi.package': 'plt', 'Changing.version': `${version} AbstractCow`,
    'Library1.library': 'true', 'Library2.library': 'true', 'AllEarlier.earlier-disabled': '[]',
    // These four need the other plugin to come first in the load order, which is checked below.
    'LookupAsker.target-enabled': 'true', 'LockAsker.target-enabled': 'true', 'ServiceAsker.service': '42'
  }
  for (let i = 1; i <= 4; i++) {
    expected[`Bulk${i}.counts`] = '200 permissions, 200 commands, 50 recipes, 200 services'
    expected[`Bulk${i}.tasks`] = '200'
  }
  for (const [key, value] of Object.entries(expected)) {
    expect(facts.get(key) === value, `${key} is ${facts.get(key)}, expected ${value}`)
  }
  for (const [key, value] of facts) {
    if (key.endsWith('.primary-thread')) expect(value === 'true', `Bukkit.isPrimaryThread() is false in ${key.split('.')[0]}`)
  }
  for (const [first, second] of [['LookupTarget', 'LookupAsker'], ['LockTarget', 'LockAsker'], ['ServiceProvider', 'ServiceAsker']]) {
    expect(order.indexOf(first) < order.indexOf(second), `test setup: ${first} has to load before ${second}`)
  }
  const inOrder = (prefix) => order.filter((name) => name.startsWith(prefix)).join(',')
  expect(facts.get('Report.listener-order') === inOrder('Listen'), `listeners called as ${facts.get('Report.listener-order')}, load order is ${inOrder('Listen')}`)
  expect(facts.get('Report.bulkshared-owner') === order.find((name) => name.startsWith('Bulk')), `/bulkshared belongs to ${facts.get('Report.bulkshared-owner')}`)

  const overlap = (plugins) => {
    const points = plugins.flatMap((name) => [[events.get(`${name}.start`), 1], [events.get(`${name}.end`), -1]]).filter(([event]) => event)
      .sort(([a, x], [b, y]) => a.at < b.at ? -1 : a.at > b.at ? 1 : x - y)
    let now = 0
    return Math.max(...points.map(([, change]) => now += change))
  }
  expect(events.get('SyncOnly.start')?.thread === 'Server thread', `SyncOnly ran on "${events.get('SyncOnly.start')?.thread}"`)
  const slow = overlap(['Slow1', 'Slow2', 'Slow3', 'Slow4'])
  if (async) {
    expect(slow >= 3, `only ${slow} of the 4 slow plugins ran at the same time`)
    expect(overlap(['Early1', 'Early2']) === 2, 'the STARTUP plugins did not run at the same time')
  } else {
    expect(overlap(names) === 1, 'plugins overlapped with async enabling off')
    expect(names.every((name) => events.get(`${name}.start`)?.thread === 'Server thread'), 'a plugin ran off the server thread with async enabling off')
  }
  const errors = log.split('\n').filter((line) => /\/(ERROR|FATAL)\]/.test(line) && !/Thrower/.test(line))
  expect(errors.length === 0, `errors in the log:\n      ${errors.slice(0, 5).map((line) => line.trim()).join('\n      ')}`)

  const at = [...events].filter(([key]) => /\.(start|end)$/.test(key) && !key.startsWith('Early')).map(([, event]) => event.at)
  const span = at.reduce((a, b) => a > b ? a : b) - at.reduce((a, b) => a < b ? a : b)
  return { problems, facts, enableMs: Number(span / 1000000n), slow }
}

// ---- run ---------------------------------------------------------------------------------------------------------

function stopServers() {
  for (const child of servers) child.kill('SIGKILL')
}
for (const signal of ['SIGINT', 'SIGTERM', 'SIGBREAK', 'SIGHUP']) process.on(signal, () => { stopServers(); process.exit(2) })
process.on('exit', stopServers)

let failed = 0
function report(boot, result) {
  const detail = result.enableMs === undefined ? '' : `, onEnable ${result.enableMs} ms, ${result.slow} slow plugins at once`
  console.log(`${result.problems.length ? 'FAIL' : 'ok  '} ${boot.label} (${boot.seconds.toFixed(1)}s${detail})`)
  for (const problem of result.problems) console.log(`    - ${problem}`)
  if (result.problems.length) console.log(`    log: ${boot.log}`)
  failed += result.problems.length ? 1 : 0
  return result
}

const differences = (a, b, ignore = []) => [...new Set([...a.facts.keys(), ...b.facts.keys()])]
  .filter((key) => !ignore.includes(key) && a.facts.get(key) !== b.facts.get(key)).map((key) => `${key}: ${a.facts.get(key)} / ${b.facts.get(key)}`)
function compare(name, a, b, ignore) {
  if (!a || !b) return
  const found = differences(a, b, ignore)
  console.log(`${found.length ? 'FAIL' : 'ok  '} ${name}`)
  for (const line of found) console.log(`    - ${line}`)
  failed += found.length ? 1 : 0
}

try {
  fs.mkdirSync(RUNTIME, { recursive: true })
  // Unpacks the server once, so servers started together share it, and gives javac the API of this very jar.
  await run(opt.java, ['-Dpaperclip.patchonly=true', `-DbundlerRepoDir=${RUNTIME}`, '-jar', opt.jar], { cwd: RUNTIME })
  const { jars, jarsChanged } = await buildPlugins()

  const mode = async (async, port) => {
    const name = async ? 'async' : 'serial'
    const dir = path.join(WORK, name)
    const flags = [`-Dfastpaper.plugins.async.tryAll=${async}`]
    prepareFolder(dir, port, jars)
    let started = await boot(dir, `${name}-cold`, flags)
    const cold = report(started, check(started, async, 1))
    if (started.hung) return null // a killed server leaves a half-written world, so later starts would prove nothing
    const cached = cacheFiles(dir).length
    fs.cpSync(jarsChanged, path.join(dir, 'plugins'), { recursive: true })
    started = await boot(dir, `${name}-warm`, flags)
    const warm = report(started, check(started, async, 2))
    console.log(`     ${name}: ${cached} class cache files after the cold start`)
    if (async && cached) {
      // Damage the middle of every file: the server has to notice and use the jars.
      for (const file of cacheFiles(dir)) {
        const data = fs.readFileSync(file)
        for (let i = data.length >> 1; i < Math.min(data.length, (data.length >> 1) + 64); i++) data[i] ^= 0x5a
        fs.writeFileSync(file, data)
      }
      started = await boot(dir, 'async-damaged-cache', flags)
      report(started, check(started, async, 2))
    }
    compare(`${name}: cold and warm start agree`, cold, warm, ['Changing.version'])
    return cold
  }
  let left = Number(opt.repeat) - 1
  const repeats = async (lane, port) => {
    const dir = path.join(WORK, `repeat-${lane}`)
    for (let first = true; left > 0; first = false) {
      const label = `async-repeat-${left--}`
      if (first) prepareFolder(dir, port, jars)
      const started = await boot(dir, label, ['-Dfastpaper.plugins.async.tryAll=true', '-Dplt.jitter=150'])
      report(started, check(started, true, 1))
    }
  }
  // Two servers at a time: one lane per mode, and each lane takes repeats once its own starts are done.
  const port = Number(opt.port)
  const [on, off] = await Promise.all([true, false].map(async (async, lane) => {
    const wanted = opt.mode === 'both' || opt.mode === (async ? 'async' : 'serial')
    const cold = wanted ? await mode(async, port + lane) : null
    if (opt.mode !== 'serial') await repeats(lane, port + lane)
    return cold
  }))
  compare('async and serial agree', on, off)
  console.log(failed ? `\n${failed} checks failed` : '\nAll checks passed')
  process.exitCode = failed ? 1 : 0
} catch (error) {
  console.error(`plugin-loading-check: ${error.stderr || error.stack || error}`)
  process.exitCode = 2
}
