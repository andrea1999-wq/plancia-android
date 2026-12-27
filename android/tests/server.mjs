// Server per provare l'app. Uso: node android/tests/server.mjs comando…  (il comando trova in PLANCIA_SERVER le porte).
// SSH: un sshd vero, solo su questo PC e con una chiave fatta apposta, se c'è /usr/sbin/sshd.
// VNC finto: gli accessi che TigerVNC non ha (RA2, Apple, MS-Logon II) e le codifiche rare, con le cifrature di noVNC. VNC vero: Xtigervnc, se PLANCIA_TIGERVNC dice dove sta.
import net from 'node:net'; import crypto from 'node:crypto'; import zlib from 'node:zlib'; import { execFileSync, spawn } from 'node:child_process'; import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'; import { tmpdir } from 'node:os'; import { join } from 'node:path'
globalThis.window = globalThis
const { DESCBCCipher, DESECBCipher } = await import('../../node_modules/@novnc/novnc/core/crypto/des.js'), { AESEAXCipher } = await import('../../node_modules/@novnc/novnc/core/crypto/aes.js')
const UTENTE = 'anna', PASSWORD = 'giustà-1', u16 = n => Buffer.from([n >> 8, n & 255]), u32 = n => { const b = Buffer.alloc(4); b.writeInt32BE(n | 0); return b }, big = b => BigInt('0x' + Buffer.from(b).toString('hex')), buf = (n, l) => Buffer.from(n.toString(16).padStart(l * 2, '0'), 'hex'), pow = (b, e, m) => { let r = 1n; for (b %= m; e; e >>= 1n) { if (e & 1n) r = r * b % m; b = b * b % m } return r }
const testo = b => b.subarray(0, b.indexOf(0)).toString(), giusto = (u, p) => u === UTENTE && p === PASSWORD
const accessi = {
  async 2(s, legge) { const c = crypto.randomBytes(16); s.write(c); const k = Buffer.alloc(8); Buffer.from(PASSWORD, 'latin1').copy(k); return Buffer.from(DESECBCipher.importKey([...k]).encrypt({}, [...c])).equals(await legge(16)) },
  async 30(s, legge) {
    const p = crypto.createDiffieHellman(512).getPrime(), g = 2n, P = big(p), x = big(crypto.randomBytes(64)); s.write(Buffer.concat([u16(2), u16(64), p, buf(pow(g, x, P), 64)])); const c = await legge(128), k = buf(pow(big(await legge(64)), x, P), 64)
    const d = crypto.createDecipheriv('aes-128-ecb', crypto.createHash('md5').update(k).digest(), null).setAutoPadding(false), t = d.update(c); return giusto(testo(t), testo(t.subarray(64)))
  },
  async 113(s, legge) {
    const P = 0xffffffffffffffc5n, x = big(crypto.randomBytes(8)); s.write(Buffer.concat([buf(5n, 8), buf(P, 8), buf(pow(5n, x, P), 8)])); const k = buf(pow(big(await legge(8)), x, P), 8), u = await legge(256), w = await legge(64)
    // noVNC sa solo cifrare: si rifà lo stesso testo e si confronta fino al primo blocco dopo la fine.
    const come = (t, c) => { const n = Math.floor(Buffer.byteLength(t) / 8) * 8, m = Buffer.alloc(n); Buffer.from(t).copy(m); return Buffer.from(DESCBCCipher.importKey([...k]).encrypt({ iv: [...k] }, m)).equals(c.subarray(0, n)) }; return come(PASSWORD, w) && come(UTENTE, u) && w.length === 64
  },
  async 6(s, legge) {
    const { publicKey, privateKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 }), j = publicKey.export({ format: 'jwk' }), mia = Buffer.concat([u32(2048), Buffer.from(j.n, 'base64url'), buf(big(Buffer.from(j.e, 'base64url')), 256)]); s.write(mia); s.chiave = 'SHA256:' + crypto.createHash('sha256').update(mia.toString('hex')).digest('base64').replace(/=+$/, ''); impronte.push(s.chiave)
    const sua = await legge(516), pub = crypto.createPublicKey({ key: { kty: 'RSA', n: sua.subarray(4, 260).toString('base64url'), e: buf(big(sua.subarray(260)), 3).toString('base64url') }, format: 'jwk' })
    if ((await legge(2)).readUInt16BE() !== 256) return false; const c = await legge(256); const d = privateKey.export({ format: 'jwk' }), m = buf(pow(big(c), big(Buffer.from(d.d, 'base64url')), big(Buffer.from(d.n, 'base64url'))), 256), suo = m.subarray(m.indexOf(0, 2) + 1); if (suo.length !== 16) return false
    const mio = crypto.randomBytes(16); s.write(Buffer.concat([u16(256), crypto.publicEncrypt({ key: pub, padding: crypto.constants.RSA_PKCS1_PADDING }, mio)]))
    const sha = (...x) => crypto.createHash('sha1').update(Buffer.concat(x)).digest(), busta = async k => { const a = await AESEAXCipher.importKey(k, {}, false, ['encrypt', 'decrypt']), n = new Uint8Array(16), giro = () => { for (let i = 0; i < 16 && n[i]++ === 255; i++); }; return { fai: async d => { const o = await a.encrypt({ iv: n, additionalData: new Uint8Array(u16(d.length)) }, new Uint8Array(d)); giro(); return Buffer.concat([u16(d.length), Buffer.from(o)]) }, leggi: async () => { const l = (await legge(2)).readUInt16BE(), o = await a.decrypt({ iv: n, additionalData: new Uint8Array(u16(l)) }, new Uint8Array(await legge(l + 16))); giro(); return o && Buffer.from(o) } } }
    const viene = await busta(sha(mio, suo).subarray(0, 16)), va = await busta(sha(suo, mio).subarray(0, 16)); const h = await viene.leggi(); if (!h?.equals(sha(sua, mia))) return false; s.write(await va.fai(sha(mia, sua))); s.write(await va.fai(Buffer.from([1])))
    const e = await viene.leggi(); if (!e) return false; const n = e[0]; return giusto(e.subarray(1, 1 + n).toString(), e.subarray(2 + n).toString())
  },
}
const impronte = [], arrivati = []
/** Uno schermo di 40×30: grezzo, copia sovrapposta, Tight con sfumatura, poi cambio di misura e ultimo pezzo. */
function schermo(s) {
  const W = 40, H = 30, col = (x, y) => [x * 6, y * 8, (x * y) & 255], r = (x, y, w, h, c, ...d) => Buffer.concat([u16(x), u16(y), u16(w), u16(h), u32(c), ...d]), tutto = Buffer.alloc(W * H * 4); for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) tutto.set(col(x, y), (y * W + x) * 4)
  s.write(Buffer.concat([Buffer.from([0, 0]), u16(65535), r(0, 0, W, H, 0, tutto), r(5, 5, 20, 20, 1, u16(0), u16(0)), r(0, 0, 0, 0, -224)]))
  const g = Buffer.alloc(W * 10 * 3), p = (x, y, i) => x < 0 || y < 0 ? 0 : col(x, y)[i]; for (let y = 0; y < 10; y++) for (let x = 0; x < W; x++) for (let i = 0; i < 3; i++) g[(y * W + x) * 3 + i] = col(x, y)[i] - Math.max(0, Math.min(255, p(x - 1, y, i) + p(x, y - 1, i) - p(x - 1, y - 1, i)))
  const z = zlib.deflateSync(g, { finishFlush: zlib.constants.Z_SYNC_FLUSH }), n = z.length, lungo = n < 128 ? [n] : n < 16384 ? [n & 127 | 128, n >> 7] : [n & 127 | 128, n >> 7 & 127 | 128, n >> 14]
  setTimeout(() => s.write(Buffer.concat([Buffer.from([0, 0]), u16(2), r(0, 0, 64, 48, -223), r(0, 20, W, 10, 7, Buffer.from([0x41, 2, ...lungo]), z)])), 100)
}
const finto = tipo => new Promise(ok => { const l = net.createServer(async s => {
  let b = Buffer.alloc(0), sveglia = () => { }; s.on('data', d => { b = Buffer.concat([b, d]); sveglia() }); s.on('error', () => { }); s.on('close', () => sveglia()); const legge = async n => { while (b.length < n) { if (s.destroyed) throw new Error('chiuso'); await new Promise(r => sveglia = r) } const x = b.subarray(0, n); b = b.subarray(n); return x }
  try {
    s.write('RFB 003.008\n'); await legge(12); s.write(Buffer.from([2, 99, tipo])); if ((await legge(1))[0] !== tipo) return s.destroy(); const si = await accessi[tipo](s, legge); s.write(si ? u32(0) : Buffer.concat([u32(1), u32(12), Buffer.from('chi va là? n')])); if (!si) return s.end()
    await legge(1); s.write(Buffer.concat([u16(40), u16(30), Buffer.alloc(16), u32(5), Buffer.from('finto')])); schermo(s); for (;;) { while (!b.length) { if (s.destroyed) return; await new Promise(r => sveglia = r) } arrivati.push((await legge(b.length)).toString('hex')) }
  } catch { s.destroy() }
}).listen(0, '127.0.0.1', () => ok(l.address().port)) })

const dir = mkdtempSync(join(tmpdir(), 'plancia-vnc-')), figli = [], porte = { utente: UTENTE, password: PASSWORD, finti: {}, veri: {} }; for (const t of Object.keys(accessi)) porte.finti[t] = await finto(Number(t))
const libera = () => new Promise(ok => { const l = net.createServer().listen(0, '127.0.0.1', () => { const p = l.address().port; l.close(() => ok(p)) }) })
if (existsSync('/usr/sbin/sshd')) {
  const p = porte.ssh = await libera(), casa = join(dir, 'casa'); mkdirSync(join(casa, 'documenti'), { recursive: true }); writeFileSync(join(casa, 'nota.txt'), 'ciao\n'); writeFileSync(join(casa, 'relazione.pdf'), Buffer.alloc(345678)); porte.casa = casa
  for (const f of ['host', 'chiave']) execFileSync('ssh-keygen', ['-q', '-t', 'ed25519', '-N', '', '-C', 'prova', '-f', join(dir, f)]); porte.chiave = readFileSync(join(dir, 'chiave'), 'utf8')
  // Una shell senza le impostazioni di chi lancia le prove: nelle foto non deve finire niente di suo.
  writeFileSync(join(dir, 'entra'), `#!/bin/bash\ncd ${casa}; export HOME=${casa} PS1='anna@prova:~$ ' TERM=xterm-256color LC_ALL=C.UTF-8\ncase "$SSH_ORIGINAL_COMMAND" in internal-sftp|*sftp-server) exec /usr/lib/openssh/sftp-server -d ${casa};; "") exec bash --norc -i;; *) exec bash --norc -c "$SSH_ORIGINAL_COMMAND";; esac\n`, { mode: 0o755 })
  writeFileSync(join(dir, 'sshd'), `Port ${p}\nListenAddress 127.0.0.1\nHostKey ${dir}/host\nAuthorizedKeysFile ${dir}/chiave.pub\nPasswordAuthentication no\nUsePAM no\nPidFile none\nStrictModes no\nPrintMotd no\nPrintLastLog no\nForceCommand ${dir}/entra\nSubsystem sftp internal-sftp\n`); figli.push(spawn('/usr/sbin/sshd', ['-D', '-f', join(dir, 'sshd')], { stdio: 'ignore' })); await new Promise(r => setTimeout(r, 400))
}
const T = process.env.PLANCIA_TIGERVNC
if (T) {
  // La stessa pagina su ogni server: lettere, sfumature e tinte piatte. I tre quadri in alto diventano verdi con il testo, il tasto destro e la rotella giusti.
  writeFileSync(join(dir, 'p.html'), `<meta charset=utf8><style>*{margin:0}body{background:#234;overflow:hidden;font:16px sans-serif;color:#fff}i{position:absolute;top:0;width:100px;height:100px;background:#c00}canvas{position:absolute;left:0;top:200px}input{position:absolute;top:120px;left:20px;width:300px;caret-color:transparent;outline:0}</style><i id=a></i><i id=b style=left:100px></i><i id=c style=left:200px></i><input autofocus autocomplete=off><p style="position:absolute;top:160px;left:20px">Plancia: lettere nitide su tinta piatta</p><canvas width=800 height=400></canvas><script>const g=document.querySelector('canvas').getContext('2d');for(let i=0;i<8;i++){const l=g.createLinearGradient(0,0,800,400);l.addColorStop(0,'hsl('+i*45+' 80% 50%)');l.addColorStop(1,'#000');g.fillStyle=i%2?l:'hsl('+i*45+' 60% 40%)';g.fillRect(i*100,0,100,400)}for(let i=0;i<3000;i++){g.fillStyle='hsl('+i*7%360+' 90% 60%)';g.fillRect(i*37%800,i*91%400,2,2)}const v=x=>document.getElementById(x).style.background='#0c0',t=document.querySelector('input');t.oninput=()=>{document.getElementById('a').style.background=t.value==='Ciao Ab'?'#0c0':'#c00'};oncontextmenu=e=>{e.preventDefault();e.clientX===400&&e.clientY===50&&v('b')};onwheel=e=>e.deltaY>0&&v('c')</script>`)
  writeFileSync(join(dir, 'pw'), DESECBCipher.importKey([23, 82, 107, 6, 35, 78, 88, 7]).encrypt({}, (() => { const k = Buffer.alloc(8); Buffer.from('segreta1').copy(k); return [...k] })())); let n = 71
  for (const [nome, opz] of Object.entries({ nessuno: ['-SecurityTypes', 'None'], normale: ['-rfbauth', join(dir, 'pw')], vnc: ['-SecurityTypes', 'VncAuth', '-rfbauth', join(dir, 'pw')] })) {
    const porta = 5900 + ++n; figli.push(spawn(join(T, 'Xtigervnc'), [':' + n, '-rfbport', porta, '-localhost', '-geometry', '800x600', '-depth', '24', ...opz], { stdio: 'ignore' })); porte.veri[nome] = porta
    if (nome === 'nessuno') { await new Promise(r => setTimeout(r, 1500)); figli.push(spawn('google-chrome', ['--user-data-dir=' + join(dir, 'chrome'), '--no-first-run', '--no-default-browser-check', '--disable-gpu', '--disable-extensions', '--window-position=0,0', '--window-size=800,600', '--kiosk', 'file://' + join(dir, 'p.html')], { env: { ...process.env, DISPLAY: ':' + n }, stdio: 'ignore', detached: true })) }
  }
  await new Promise(r => setTimeout(r, 6000))
}
porte.impronte = join(dir, 'impronte'); porte.arrivati = join(dir, 'arrivati'); writeFileSync(join(dir, 'porte.json'), JSON.stringify(porte)); const scrivi = setInterval(() => { writeFileSync(porte.impronte, impronte.join('\n')); writeFileSync(porte.arrivati, arrivati.join('')) }, 20)
const [c, ...a] = process.argv.slice(2), p = spawn(c, a, { stdio: 'inherit', env: { ...process.env, PLANCIA_SERVER: join(dir, 'porte.json') } })
p.on('exit', x => { clearInterval(scrivi); for (const f of figli) try { f.spawnargs[0].includes('chrome') ? process.kill(-f.pid) : f.kill() } catch { } setTimeout(() => { rmSync(dir, { recursive: true, force: true, maxRetries: 5 }); process.exit(x ?? 1) }, 700) })
