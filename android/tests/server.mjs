// Servers to test the app. Usage: node android/tests/server.mjs command…  (the command finds the ports in
// PLANCIA_SERVER).
// SSH: a real sshd, only on this PC and with a key made on purpose, if /usr/sbin/sshd is there.
// Fake VNC: the sign-ins TigerVNC doesn't have (RA2, Apple, MS-Logon II) and the rare encodings, with noVNC's ciphers.
// Real VNC: Xtigervnc, if PLANCIA_TIGERVNC says where it is.
import net from 'node:net'
import crypto from 'node:crypto'
import zlib from 'node:zlib'
import { execFileSync, spawn } from 'node:child_process'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
globalThis.window = globalThis
const { DESCBCCipher, DESECBCipher } = await import('../../node_modules/@novnc/novnc/core/crypto/des.js'),
  { AESEAXCipher } = await import('../../node_modules/@novnc/novnc/core/crypto/aes.js')
const OWNER = 'anna',
  PASSWORD = 'giustà-1',
  u16 = n => Buffer.from([n >> 8, n & 255]),
  u32 = n => {
    const b = Buffer.alloc(4)
    b.writeInt32BE(n | 0)
    return b
  },
  big = b => BigInt('0x' + Buffer.from(b).toString('hex')),
  buf = (n, l) => Buffer.from(n.toString(16).padStart(l * 2, '0'), 'hex'),
  pow = (b, e, m) => {
    let r = 1n
    for (b %= m; e; e >>= 1n) {
      if (e & 1n) r = (r * b) % m
      b = (b * b) % m
    }
    return r
  }
const cString = b => b.subarray(0, b.indexOf(0)).toString(),
  isOwner = (u, p) => u === OWNER && p === PASSWORD
const logins = {
  async 2(s, reads) {
    const c = crypto.randomBytes(16)
    s.write(c)
    const k = Buffer.alloc(8)
    Buffer.from(PASSWORD, 'latin1').copy(k)
    return Buffer.from(DESECBCipher.importKey([...k]).encrypt({}, [...c])).equals(await reads(16))
  },
  async 30(s, reads) {
    const p = crypto.createDiffieHellman(512).getPrime(),
      g = 2n,
      P = big(p),
      x = big(crypto.randomBytes(64))
    s.write(Buffer.concat([u16(2), u16(64), p, buf(pow(g, x, P), 64)]))
    const c = await reads(128),
      k = buf(pow(big(await reads(64)), x, P), 64)
    const d = crypto
        .createDecipheriv('aes-128-ecb', crypto.createHash('md5').update(k).digest(), null)
        .setAutoPadding(false),
      t = d.update(c)
    return isOwner(cString(t), cString(t.subarray(64)))
  },
  async 113(s, reads) {
    const P = 0xffffffffffffffc5n,
      x = big(crypto.randomBytes(8))
    s.write(Buffer.concat([buf(5n, 8), buf(P, 8), buf(pow(5n, x, P), 8)]))
    const k = buf(pow(big(await reads(8)), x, P), 8),
      u = await reads(256),
      w = await reads(64)
    // noVNC can only encrypt: the same text is made again and compared up to the first block after the end.
    const how = (t, c) => {
      const n = Math.floor(Buffer.byteLength(t) / 8) * 8,
        m = Buffer.alloc(n)
      Buffer.from(t).copy(m)
      return Buffer.from(DESCBCCipher.importKey([...k]).encrypt({ iv: [...k] }, m)).equals(c.subarray(0, n))
    }
    return how(PASSWORD, w) && how(OWNER, u) && w.length === 64
  },
  async 6(s, reads) {
    const { publicKey, privateKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 }),
      j = publicKey.export({ format: 'jwk' }),
      ourKey = Buffer.concat([u32(2048), Buffer.from(j.n, 'base64url'), buf(big(Buffer.from(j.e, 'base64url')), 256)])
    s.write(ourKey)
    s.key = 'SHA256:' + crypto.createHash('sha256').update(ourKey.toString('hex')).digest('base64').replace(/=+$/, '')
    hashes.push(s.key)
    const clientKey = await reads(516),
      pub = crypto.createPublicKey({
        key: {
          kty: 'RSA',
          n: clientKey.subarray(4, 260).toString('base64url'),
          e: buf(big(clientKey.subarray(260)), 3).toString('base64url'),
        },
        format: 'jwk',
      })
    if ((await reads(2)).readUInt16BE() !== 256) return false
    const c = await reads(256)
    const d = privateKey.export({ format: 'jwk' }),
      m = buf(pow(big(c), big(Buffer.from(d.d, 'base64url')), big(Buffer.from(d.n, 'base64url'))), 256),
      clientRandom = m.subarray(m.indexOf(0, 2) + 1)
    if (clientRandom.length !== 16) return false
    const ourRandom = crypto.randomBytes(16)
    s.write(
      Buffer.concat([
        u16(256),
        crypto.publicEncrypt({ key: pub, padding: crypto.constants.RSA_PKCS1_PADDING }, ourRandom),
      ]),
    )
    const sha = (...x) => crypto.createHash('sha1').update(Buffer.concat(x)).digest(),
      packet = async k => {
        const a = await AESEAXCipher.importKey(k, {}, false, ['encrypt', 'decrypt']),
          n = new Uint8Array(16),
          round = () => {
            for (let i = 0; i < 16 && n[i]++ === 255; i++);
          }
        return {
          fai: async d => {
            const o = await a.encrypt({ iv: n, additionalData: new Uint8Array(u16(d.length)) }, new Uint8Array(d))
            round()
            return Buffer.concat([u16(d.length), Buffer.from(o)])
          },
          leggi: async () => {
            const l = (await reads(2)).readUInt16BE(),
              o = await a.decrypt(
                { iv: n, additionalData: new Uint8Array(u16(l)) },
                new Uint8Array(await reads(l + 16)),
              )
            round()
            return o && Buffer.from(o)
          },
        }
      }
    const comes = await packet(sha(ourRandom, clientRandom).subarray(0, 16)),
      va = await packet(sha(clientRandom, ourRandom).subarray(0, 16))
    const h = await comes.leggi()
    if (!h?.equals(sha(clientKey, ourKey))) return false
    s.write(await va.fai(sha(ourKey, clientKey)))
    s.write(await va.fai(Buffer.from([1])))
    const e = await comes.leggi()
    if (!e) return false
    const n = e[0]
    return isOwner(e.subarray(1, 1 + n).toString(), e.subarray(2 + n).toString())
  },
}
const hashes = [],
  arrived = []
/** A 40×30 screen: raw, overlapping copy, Tight with a gradient, then a change of size and the last piece. */
function screen(s) {
  const W = 40,
    H = 30,
    col = (x, y) => [x * 6, y * 8, (x * y) & 255],
    r = (x, y, w, h, c, ...d) => Buffer.concat([u16(x), u16(y), u16(w), u16(h), u32(c), ...d]),
    all = Buffer.alloc(W * H * 4)
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) all.set(col(x, y), (y * W + x) * 4)
  s.write(
    Buffer.concat([
      Buffer.from([0, 0]),
      u16(65535),
      r(0, 0, W, H, 0, all),
      r(5, 5, 20, 20, 1, u16(0), u16(0)),
      r(0, 0, 0, 0, -224),
    ]),
  )
  const g = Buffer.alloc(W * 10 * 3),
    p = (x, y, i) => (x < 0 || y < 0 ? 0 : col(x, y)[i])
  for (let y = 0; y < 10; y++)
    for (let x = 0; x < W; x++)
      for (let i = 0; i < 3; i++)
        g[(y * W + x) * 3 + i] =
          col(x, y)[i] - Math.max(0, Math.min(255, p(x - 1, y, i) + p(x, y - 1, i) - p(x - 1, y - 1, i)))
  const z = zlib.deflateSync(g, { finishFlush: zlib.constants.Z_SYNC_FLUSH }),
    n = z.length,
    long = n < 128 ? [n] : n < 16384 ? [(n & 127) | 128, n >> 7] : [(n & 127) | 128, ((n >> 7) & 127) | 128, n >> 14]
  setTimeout(
    () =>
      s.write(
        Buffer.concat([
          Buffer.from([0, 0]),
          u16(2),
          r(0, 0, 64, 48, -223),
          r(0, 20, W, 10, 7, Buffer.from([0x41, 2, ...long]), z),
        ]),
      ),
    100,
  )
}
const fake = kind =>
  new Promise(ok => {
    const l = net
      .createServer(async s => {
        let b = Buffer.alloc(0),
          wake = () => {}
        s.on('data', d => {
          b = Buffer.concat([b, d])
          wake()
        })
        s.on('error', () => {})
        s.on('close', () => wake())
        const reads = async n => {
          while (b.length < n) {
            if (s.destroyed) throw new Error('chiuso')
            await new Promise(r => (wake = r))
          }
          const x = b.subarray(0, n)
          b = b.subarray(n)
          return x
        }
        try {
          s.write('RFB 003.008\n')
          await reads(12)
          s.write(Buffer.from([2, 99, kind]))
          if ((await reads(1))[0] !== kind) return s.destroy()
          const si = await logins[kind](s, reads)
          s.write(si ? u32(0) : Buffer.concat([u32(1), u32(12), Buffer.from('chi va là? n')]))
          if (!si) return s.end()
          await reads(1)
          s.write(Buffer.concat([u16(40), u16(30), Buffer.alloc(16), u32(5), Buffer.from('finto')]))
          screen(s)
          for (;;) {
            while (!b.length) {
              if (s.destroyed) return
              await new Promise(r => (wake = r))
            }
            arrived.push((await reads(b.length)).toString('hex'))
          }
        } catch {
          s.destroy()
        }
      })
      .listen(0, '127.0.0.1', () => ok(l.address().port))
  })

const dir = mkdtempSync(join(tmpdir(), 'plancia-vnc-')),
  children = [],
  ports = { user: OWNER, password: PASSWORD, fake: {}, real: {} }
for (const t of Object.keys(logins)) ports.fake[t] = await fake(Number(t))
const free = () =>
  new Promise(ok => {
    const l = net.createServer().listen(0, '127.0.0.1', () => {
      const p = l.address().port
      l.close(() => ok(p))
    })
  })
if (existsSync('/usr/sbin/sshd')) {
  const p = (ports.ssh = await free()),
    home = join(dir, 'casa')
  mkdirSync(join(home, 'documenti'), { recursive: true })
  writeFileSync(join(home, 'nota.txt'), 'ciao\n')
  writeFileSync(join(home, 'relazione.pdf'), Buffer.alloc(345678))
  ports.home = home
  for (const f of ['host', 'chiave'])
    execFileSync('ssh-keygen', ['-q', '-t', 'ed25519', '-N', '', '-C', 'prova', '-f', join(dir, f)])
  ports.key = readFileSync(join(dir, 'chiave'), 'utf8')
  // A shell without the settings of whoever runs the tests: nothing of theirs must end up in the pictures.
  writeFileSync(
    join(dir, 'entra'),
    `#!/bin/bash\ncd ${home}; export HOME=${home} PS1='anna@prova:~$ ' TERM=xterm-256color LC_ALL=C.UTF-8\ncase "$SSH_ORIGINAL_COMMAND" in internal-sftp|*sftp-server) exec /usr/lib/openssh/sftp-server -d ${home};; "") exec bash --norc -i;; *) exec bash --norc -c "$SSH_ORIGINAL_COMMAND";; esac\n`,
    { mode: 0o755 },
  )
  writeFileSync(
    join(dir, 'sshd'),
    `Port ${p}\nListenAddress 127.0.0.1\nHostKey ${dir}/host\nAuthorizedKeysFile ${dir}/chiave.pub\nPasswordAuthentication no\nUsePAM no\nPidFile none\nStrictModes no\nPrintMotd no\nPrintLastLog no\nForceCommand ${dir}/entra\nSubsystem sftp internal-sftp\n`,
  )
  children.push(spawn('/usr/sbin/sshd', ['-D', '-f', join(dir, 'sshd')], { stdio: 'ignore' }))
  await new Promise(r => setTimeout(r, 400))
}
if (existsSync('/usr/sbin/sshd') && process.argv.at(-1).endsWith('.CertTest'))
  ports.certs = await (await import('./certs.mjs')).default(dir, free, children)
if (existsSync('/usr/sbin/sshd') && process.env.PLANCIA_STEPCA && process.argv.at(-1).endsWith('.StepCaTest'))
  ports.stepCa = await (await import('./stepca.mjs')).default(dir, free, children, process.argv[2])
const T = process.env.PLANCIA_TIGERVNC
if (T) {
  // The same page on every server: letters, gradients and flat tints. The three squares at the top turn green with the
  // right text, right button and wheel.
  writeFileSync(
    join(dir, 'p.html'),
    `<meta charset=utf8><style>*{margin:0}body{background:#234;overflow:hidden;font:16px sans-serif;color:#fff}i{position:absolute;top:0;width:100px;height:100px;background:#c00}canvas{position:absolute;left:0;top:200px}input{position:absolute;top:120px;left:20px;width:300px;caret-color:transparent;outline:0}</style><i id=a></i><i id=b style=left:100px></i><i id=c style=left:200px></i><input autofocus autocomplete=off><p style="position:absolute;top:160px;left:20px">Plancia: lettere nitide su tinta piatta</p><canvas width=800 height=400></canvas><script>const g=document.querySelector('canvas').getContext('2d');for(let i=0;i<8;i++){const l=g.createLinearGradient(0,0,800,400);l.addColorStop(0,'hsl('+i*45+' 80% 50%)');l.addColorStop(1,'#000');g.fillStyle=i%2?l:'hsl('+i*45+' 60% 40%)';g.fillRect(i*100,0,100,400)}for(let i=0;i<3000;i++){g.fillStyle='hsl('+i*7%360+' 90% 60%)';g.fillRect(i*37%800,i*91%400,2,2)}const v=x=>document.getElementById(x).style.background='#0c0',t=document.querySelector('input');t.oninput=()=>{document.getElementById('a').style.background=t.value==='Ciao Ab'?'#0c0':'#c00'};oncontextmenu=e=>{e.preventDefault();e.clientX===400&&e.clientY===50&&v('b')};onwheel=e=>e.deltaY>0&&v('c')</script>`,
  )
  writeFileSync(
    join(dir, 'pw'),
    DESECBCipher.importKey([23, 82, 107, 6, 35, 78, 88, 7]).encrypt(
      {},
      (() => {
        const k = Buffer.alloc(8)
        Buffer.from('segreta1').copy(k)
        return [...k]
      })(),
    ),
  )
  let n = 71
  for (const [name, options] of Object.entries({
    nessuno: ['-SecurityTypes', 'None'],
    normale: ['-rfbauth', join(dir, 'pw')],
    vnc: ['-SecurityTypes', 'VncAuth', '-rfbauth', join(dir, 'pw')],
  })) {
    const port = 5900 + ++n
    children.push(
      spawn(
        join(T, 'Xtigervnc'),
        [':' + n, '-rfbport', port, '-localhost', '-geometry', '800x600', '-depth', '24', ...options],
        { stdio: 'ignore' },
      ),
    )
    ports.real[name] = port
    if (name === 'nessuno') {
      await new Promise(r => setTimeout(r, 1500))
      children.push(
        spawn(
          'google-chrome',
          [
            '--user-data-dir=' + join(dir, 'chrome'),
            '--no-first-run',
            '--no-default-browser-check',
            '--disable-gpu',
            '--disable-extensions',
            '--window-position=0,0',
            '--window-size=800,600',
            '--kiosk',
            'file://' + join(dir, 'p.html'),
          ],
          { env: { ...process.env, DISPLAY: ':' + n }, stdio: 'ignore', detached: true },
        ),
      )
    }
  }
  await new Promise(r => setTimeout(r, 6000))
}
ports.hashesFile = join(dir, 'impronte')
ports.arrivedFile = join(dir, 'arrivati')
writeFileSync(join(dir, 'ports.json'), JSON.stringify(ports))
const write = setInterval(() => {
  writeFileSync(ports.hashesFile, hashes.join('\n'))
  writeFileSync(ports.arrivedFile, arrived.join(''))
}, 20)
const [c, ...a] = process.argv.slice(2),
  p = spawn(c, a, { stdio: 'inherit', env: { ...process.env, PLANCIA_SERVER: join(dir, 'ports.json') } })
p.on('exit', x => {
  clearInterval(write)
  for (const f of children)
    try {
      f.spawnargs[0].includes('chrome') ? process.kill(-f.pid) : f.kill()
    } catch {}
  setTimeout(() => {
    rmSync(dir, { recursive: true, force: true, maxRetries: 5 })
    process.exit(x ?? 1)
  }, 700)
})
