// The real APK in an emulator already running (adb): it starts, opens a vault from Android's picker, connects over SSH
// and, if xrdp is there, to the remote desktop. Usage: node android/tests/emulator.mjs uscita/Plancia-X.apk
// It needs sshd and ssh-keygen. The pictures stay in uscita/schermate.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { createCipheriv, createDecipheriv, randomBytes, scryptSync } from 'node:crypto'
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  openSync,
  readFileSync,
  writeFileSync,
} from 'node:fs'
import net from 'node:net'
import { tmpdir, userInfo } from 'node:os'
import { join } from 'node:path'
const T = mkdtempSync(join(tmpdir(), 'plancia-a-')),
  SHOTS = 'uscita/schermate',
  PW = 'password-di-prova',
  wait = n => new Promise(r => setTimeout(r, n)),
  ok = m => console.log('  ok  ' + m)
const adb = (...a) => execFileSync('adb', a, { maxBuffer: 1 << 26 }),
  sh = c => adb('shell', c).toString()
let n = 0
const shot = () => adb('exec-out', 'screencap', '-p'),
  savePicture = name => writeFileSync(`${SHOTS}/${++n}-${name}.png`, shot())
// The emulator may be in English: each text is looked for in all the app's languages.
const TEXTS = JSON.parse(readFileSync('engine/data/i18n.json', 'utf8')),
  escaped = t => t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'),
  inAnyLanguage = t => {
    const v = Array.isArray(TEXTS) ? TEXTS.find(x => x[0] === t)?.slice(1) : TEXTS[t]
    return new RegExp(
      '^(' +
        [t, ...Object.values(v ?? {}).flat()]
          .filter(x => typeof x === 'string')
          .map(escaped)
          .join('|') +
        ')',
    )
  }
function screen() {
  let x
  try {
    sh('uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1')
    x = sh('cat /data/local/tmp/ui.xml')
  } catch {
    return []
  }
  return [...x.matchAll(/<node [^>]*>/g)].map(m => {
    const g = k =>
        (new RegExp(` ${k}="([^"]*)"`).exec(m[0])?.[1] ?? '')
          .replace(/&#10;/g, '\n')
          .replace(/&apos;/g, "'")
          .replace(/&amp;/g, '&'),
      b = g('bounds').match(/\d+/g).map(Number)
    return {
      text: g('text'),
      label: g('content-desc'),
      kindName: g('class'),
      x: (b[0] + b[2]) >> 1,
      y: (b[1] + b[3]) >> 1,
      height: b[3] - b[1],
    }
  })
}
const firstMatch = (l, re, kind) =>
  l.find(v => (re.test(v.text) || re.test(v.label)) && (!kind || v.kindName.endsWith(kind)) && v.height > 0)
async function find(re, ms = 40000, kind) {
  const t = Date.now()
  let l = []
  while (Date.now() - t < ms) {
    l = screen()
    const v = firstMatch(l, re, kind)
    if (v) return v
    await wait(600)
  }
  throw new Error(
    `Non trovo ${re}. Sullo schermo: ${l
      .map(v => v.text || v.label)
      .filter(Boolean)
      .join(' | ')}`,
  )
}
const tap = async (re, kind) => {
  const v = await find(re, 40000, kind)
  sh(`input tap ${v.x} ${v.y}`)
  await wait(800)
}
const aad = k => Buffer.from(`plancia|1|${k.name}|${k.N}|${k.r}|${k.p}|${k.salt}`),
  vaultKey = k => scryptSync(PW, Buffer.from(k.salt, 'base64'), 32, { N: k.N, r: k.r, p: k.p, maxmem: 1 << 29 })
const sealVault = items => {
  const kdf = { name: 'scrypt', N: 131072, r: 8, p: 1, salt: randomBytes(16).toString('base64') },
    iv = randomBytes(12),
    c = createCipheriv('aes-256-gcm', vaultKey(kdf), iv).setAAD(aad(kdf))
  const data = Buffer.concat([c.update(JSON.stringify({ items })), c.final(), c.getAuthTag()])
  return JSON.stringify({ app: 'plancia', v: 1, kdf, iv: iv.toString('base64'), data: data.toString('base64') })
}
const openVault = t => {
  const e = JSON.parse(t),
    b = Buffer.from(e.data, 'base64'),
    d = createDecipheriv('aes-256-gcm', vaultKey(e.kdf), Buffer.from(e.iv, 'base64')).setAAD(aad(e.kdf))
  d.setAuthTag(b.subarray(-16))
  return JSON.parse(Buffer.concat([d.update(b.subarray(0, -16)), d.final()])).items
}
const rdp = await new Promise(y => {
  const c = net
    .connect(3389, '127.0.0.1', () => {
      c.destroy()
      y(true)
    })
    .on('error', () => y(false))
})
mkdirSync(SHOTS, { recursive: true })
let d
try {
  for (const k of ['host', 'user']) execFileSync('ssh-keygen', ['-q', '-t', 'ed25519', '-N', '', '-f', join(T, k)])
  copyFileSync(T + '/user.pub', T + '/auth')
  chmodSync(T + '/auth', 0o600)
  writeFileSync(
    T + '/c',
    `Port 22922\nListenAddress 127.0.0.1\nHostKey ${T}/host\nAuthorizedKeysFile ${T}/auth\nPasswordAuthentication no\nUsePAM no\nPidFile none\nStrictModes no\n`,
  )
  d = spawn('/usr/sbin/sshd', ['-D', '-e', '-f', T + '/c'], { stdio: ['ignore', 'ignore', openSync(T + '/log', 'w')] })
  const s = (id, name, kind, port, other) => ({
      id,
      type: 'session',
      updatedAt: 1,
      kind,
      name,
      folder: '',
      host: '10.0.2.2',
      port,
      ...other,
    }),
    F = T + '/archivio.plancia'
  writeFileSync(
    F,
    sealVault([
      { id: 'k', type: 'key', updatedAt: 1, name: 'chiave', privateKey: readFileSync(T + '/user', 'utf8') },
      s('s', 'serverprova', 'ssh', 22922, { user: userInfo().username, auth: 'key', keyId: 'k' }),
      s('r', 'desktopremoto', 'rdp', 3389, { user: 'nessuno', auth: 'password', password: 'x' }),
    ]),
  )
  adb('push', F, '/sdcard/Download/archivio.plancia')
  adb('install', '-r', process.argv[2])
  sh('logcat -c')
  sh('am start -W -n it.plancia.app/.MainActivity')
  await find(inAnyLanguage('I tuoi server, anche qui'))
  assert(shot().length < 30000, 'le schermate devono essere vietate')
  ok('si avvia, schermate vietate')
  await tap(/^/, 'EditText')
  sh('input text ' + PW)
  await wait(500)
  await tap(inAnyLanguage('Scegli il file'))
  await wait(2500)
  savePicture('selettore')
  // The picker changes from one Android to the next and on an emulator it is slow: one looks at what is there and takes
  // one step at a time.
  const seen = l =>
    l
      .map(v => v.text || v.label)
      .filter(Boolean)
      .join(' | ')
  let before = '',
    inside = false
  for (let i = 0; i < 40 && !inside; i++) {
    const l = screen(),
      now = seen(l)
    if (firstMatch(l, /serverprova/)) {
      inside = true
      break
    }
    if (now !== before) {
      before = now
      await wait(1500)
      continue
    }
    const v =
      firstMatch(l, /^archivio\.plancia$/) ??
      firstMatch(l, /^Downloads$/) ??
      firstMatch(l, /^Download$/) ??
      firstMatch(l, /^(Show roots|Mostra)/)
    if (v) {
      console.log('      selettore:', v.text || v.label)
      sh(`input tap ${v.x} ${v.y}`)
    }
    before = ''
    await wait(2500)
  }
  savePicture('aperto')
  await find(/serverprova/, 5000)
  ok('archivio aperto dal selettore di Android, con il motore ARM')
  await tap(inAnyLanguage('Impostazioni'))
  for (let i = 0; i < 12 && !firstMatch(screen(), inAnyLanguage('Permetti le schermate')); i++) {
    sh('input swipe 540 1700 540 900 300')
    await wait(700)
  }
  await tap(inAnyLanguage('Permetti le schermate'))
  savePicture('impostazioni')
  sh('input keyevent 4')
  await wait(1000)
  savePicture('elenco')
  assert(shot().length > 30000, 'schermate permesse')
  ok('impostazioni')
  await tap(/serverprova/)
  await find(inAnyLanguage('Mi fido'))
  savePicture('fiducia')
  await tap(inAnyLanguage('Mi fido'))
  for (let i = 0; i < 6; i++) {
    const v = firstMatch(screen(), /^(Allow|Consenti)$/)
    if (v) {
      sh(`input tap ${v.x} ${v.y}`)
      break
    }
    await wait(700)
  }
  await find(/^Esc$/)
  await wait(2500)
  sh('input tap 500 900')
  await wait(1500)
  savePicture('terminale')
  sh(`input text 'touch%s${T}/fatto'`)
  sh('input keyevent 66')
  for (let i = 0; i < 40 && !existsSync(T + '/fatto'); i++) await wait(250)
  savePicture('comando')
  assert(existsSync(T + '/fatto'), 'il comando non è arrivato al server')
  ok('SSH con chiave ed25519, comando eseguito sul server')
  sh('input keyevent 3')
  await wait(4000)
  assert.match(sh('dumpsys activity services it.plancia.app'), /isForeground=true/)
  sh('am start -n it.plancia.app/.MainActivity')
  await wait(1500)
  ok('sessione viva in secondo piano')
  for (let i = 0; i < 3 && !firstMatch(screen(), /desktopremoto/); i++) {
    sh('input keyevent 4')
    await wait(1000)
  }
  if (rdp) {
    await tap(/desktopremoto/)
    await tap(inAnyLanguage('Mi fido'))
    await find(/^(Win|Ctrl)$/)
    await wait(6000)
    savePicture('desktop')
    assert(!firstMatch(screen(), inAnyLanguage('Ricollega')), 'desktop remoto caduto')
    assert(shot().length > 30000, 'desktop vuoto')
    ok("desktop remoto dentro l'app")
  }
  await wait(3000)
  adb('pull', '/sdcard/Download/archivio.plancia', F)
  const note = openVault(readFileSync(F, 'utf8')).filter(x => x.type === 'hostkey')
  assert.equal(note.length, rdp ? 2 : 1)
  ok('modifica del telefono scritta nel file condiviso e riletta sul PC')
  assert(!/FATAL EXCEPTION/.test(sh('logcat -d')))
  ok('nessun arresto anomalo')
  d.kill()
  process.exit(0)
} catch (e) {
  console.error('FALLITO', e)
  try {
    savePicture('errore')
    console.error(
      sh('logcat -d')
        .split('\n')
        .filter(l => / E AndroidRuntime|it\.plancia|libmotore/i.test(l))
        .slice(-40)
        .join('\n'),
    )
    console.error(readFileSync(T + '/log', 'utf8').slice(-1500))
  } catch {}
  d?.kill()
  process.exit(1)
}
