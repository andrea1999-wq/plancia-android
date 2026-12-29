// Compila l'APK senza Gradle: cargo → aapt2 → kotlinc → javac → R8 → zipalign → apksigner.
// `prova` si ferma dopo R8 e lascia le classi ridotte in uscita/prova.jar, per rifare le prove su quelle: PLANCIA_RIDOTTO=uscita/prova.jar android/tests/test.sh
// In android/strumenti servono android.jar (platforms/android-36 dell'SDK), bt/ (build-tools 36), kotlinc/, jdk/ (Java 17 o più nuovo) e le librerie; in ANDROID_NDK_HOME l'NDK r30.
import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { chmodSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { homedir, tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
const A = resolve('android'), T = join(A, 'strumenti'), O = mkdtempSync(join(tmpdir(), 'plancia-apk-')), bt = join(T, 'bt'), jar = join(T, 'android.jar'), libs = ['jsch-2.28.9.jar', 'bcprov-jdk18on-1.87.jar', 'bctls-jdk18on-1.87.jar', 'bcutil-jdk18on-1.87.jar'].map(f => join(T, f)), std = join(T, 'kotlinc/lib/kotlin-stdlib.jar')
const prova = process.argv[2] === 'prova', java = join(T, 'jdk/bin/java'), run = (c, ...a) => execFileSync(c, a, { stdio: ['ignore', 'pipe', 'inherit'], maxBuffer: 1 << 28 }), leggi = f => readFileSync(f, 'utf8')
// Stessa versione del PC. Le prove (0.5.0-prova.3 → 50003) si aggiornano da sole alla definitiva (0.5.0 → 50099).
const version = /^version = "(\d+\.\d+\.\d+(?:-prova\.\d+)?)"/m.exec(leggi('engine/Cargo.toml'))[1], [base, test] = version.split('-prova.'), code = base.split('.').reduce((n, x) => n * 100 + Number(x), 0) * 100 + Number(test ?? 99)
const engine = join(T, 'libvpn.so'); if (!existsSync(engine)) throw new Error('Manca il motore VPN: node scripts/strumenti.mjs android'); const ovpn = join(T, 'libopenvpn.so'); if (!existsSync(ovpn)) throw new Error('Manca OpenVPN: android/vpn/openvpn.sh'); const mesh = join(T, 'libheadscale.so'); if (!existsSync(mesh)) throw new Error('Manca il motore Headscale: node scripts/strumenti.mjs android')
try {
  for (const d of ['assets', 'gen', 'classi', 'dex', 'lib']) mkdirSync(join(O, d))
  // Il motore comune, per i telefoni a 64 bit. Pagine da 16 KB: le vogliono i telefoni nuovi. Nel file non devono restare i percorsi di questo PC.
  const tre = 'aarch64-linux-android', M = resolve('engine/android'), N = join(process.env.ANDROID_NDK_HOME ?? join(homedir(), '.cache/plancia-ndk/ndk'), '.'), bin = existsSync(join(N, 'toolchains')) ? join(N, 'toolchains/llvm/prebuilt/linux-x86_64/bin') : join(N, 'bin'), cc = join(bin, tre + '26-clang'); if (!existsSync(cc)) throw new Error('Manca l\'NDK: ' + cc)
  execFileSync('cargo', ['build', '--release', '--locked', '--target', tre], { cwd: M, stdio: 'inherit', env: { ...process.env, CARGO_TARGET_DIR: resolve('engine/target'), CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER: cc, CC_aarch64_linux_android: cc, AR_aarch64_linux_android: join(bin, 'llvm-ar'), CARGO_ENCODED_RUSTFLAGS: ['-Clink-arg=-Wl,-z,max-page-size=16384', ...[[homedir(), '/casa'], [process.cwd(), '/plancia']].map(([a, b]) => `--remap-path-prefix=${a}=${b}`)].join('\x1f') } })
  for (const [da, a] of [[resolve('engine/target', tre, 'release/libmotore.so'), 'libmotore.so'], [engine, 'libvpn.so'], [ovpn, 'libopenvpn.so'], [mesh, 'libheadscale.so']]) copyFileSync(da, join(O, 'lib', a))

  // Licenze: crate Rust, Kotlin, librerie Java e programmi per la VPN. Lo stesso testo compare una volta sola, con l'elenco di chi lo usa.
  const line = '='.repeat(70), info = leggi('engine/data/info.json'), { anno, titolare } = JSON.parse(info), dalJar = f => run('python3', '-I', '-c', 'import sys,zipfile\nz=zipfile.ZipFile(sys.argv[1])\nprint("\\n\\n".join(z.read(n).decode() for n in sorted(z.namelist()) if n.startswith("META-INF/LICENSE")))', f).toString().trim()
  const meta = JSON.parse(run('cargo', 'metadata', '--format-version', '1', '--locked', '--filter-platform', tre, '--manifest-path', join(M, 'Cargo.toml'))), nodi = new Map(meta.resolve.nodes.map(n => [n.id, n])), usati = new Set(), segui = id => { if (usati.has(id)) return; usati.add(id); for (const d of nodi.get(id).deps) if (d.dep_kinds.some(k => k.kind === null)) segui(d.pkg) }; segui(meta.resolve.root)
  // Alcuni crate non portano con sé il testo: sta in licenses/crates, con i nomi nella prima riga. Se ne manca uno nuovo ci si ferma qui.
  const C = join(A, 'licenses/crates'), altri = new Map(readdirSync(C).flatMap(f => { const [nomi, ...t] = leggi(join(C, f)).split(/\r?\n/); return nomi.split(' ').map(n => [n, t.join('\n').trim()]) }))
  const testi = new Map(); for (const p of meta.packages) { if (!usati.has(p.id) || p.name.startsWith('plancia')) continue; const d = dirname(p.manifest_path), l = readdirSync(d).filter(f => /^(licen[sc]e|notice|copying|unlicense)/i.test(f) && statSync(join(d, f)).isFile()).map(f => leggi(join(d, f)).trim()); if (!l.length) { if (!altri.has(p.name)) throw new Error(`Senza licenza: ${p.name}. Il testo va messo in android/licenses/crates`); l.push(altri.get(p.name)) } for (const t of l) testi.set(t, [...testi.get(t) ?? [], `${p.name} ${p.version} (${p.license ?? '?'}) ${p.repository ?? ''}`]) }
  writeFileSync(join(O, 'assets/licenze.txt'), [`Plancia ${version}\n© ${anno} ${titolare}\n\n@@\n`, ...[...testi].map(([t, n]) => `${line}\n${n.sort().join('\n')}\n\n${t}`), `${line}\nJSch 2.28.9\n\n${dalJar(libs[0])}`, `${line}\nBouncy Castle 1.87\n\n${dalJar(libs[1])}`, `${line}\nKotlin (Apache-2.0)\nhttps://kotlinlang.org\n\n${leggi(join(T, 'kotlinc/license/LICENSE.txt')).trim()}`, leggi(join(A, 'licenses/licenses-vpn.txt')).trim(), leggi(join(A, 'licenses/licenses-openvpn.txt')).trim(), leggi(join(T, 'libheadscale.txt')).trim()].join('\n\n') + '\n')
  for (const f of ['tmux.sh', 'linux.sh', 'windows.ps1']) copyFileSync(join('engine/data', f), join(O, 'assets', f))

  run(join(bt, 'aapt2'), 'compile', '--dir', join(A, 'res'), '-o', join(O, 'res.zip'))
  run(join(bt, 'aapt2'), 'link', '-o', join(O, 'base.apk'), '-I', jar, '--manifest', join(A, 'AndroidManifest.xml'), '--java', join(O, 'gen'), '--proguard', join(O, 'manifesto.pro'), '-A', join(O, 'assets'), '--version-code', String(code), '--version-name', version, '--replace-version', '--auto-add-overlay', join(O, 'res.zip'))
  { const c = JSON.parse(leggi('android/channel.json')); writeFileSync(join(O, 'gen/it/plancia/app/Canale.java'), `package it.plancia.app;\nfinal class Canale { static final String BASE = ${JSON.stringify(c.indirizzo && !prova ? c.indirizzo + '/releases' : '')}, KEY = ${JSON.stringify(c.chiave)}; }\n`) }
  // Kotlin legge i sorgenti Java, poi javac compila vedendo le classi Kotlin: si usano a vicenda.
  run(java, '-Xmx1500m', '-cp', join(T, 'kotlinc/lib') + '/*', 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-jdk', '-no-stdlib', '-no-reflect', '-jvm-target', '11', '-Xno-param-assertions', '-Xno-call-assertions', '-Xno-receiver-assertions', '-cp', [jar, std, ...libs].join(':'), '-d', join(O, 'classi'), join(A, 'kotlin'), join(A, 'java'), join(O, 'gen'))
  const src = join(A, 'java/it/plancia/app'); run(join(T, 'jdk/bin/javac'), '-nowarn', '-Xlint:-options', '-source', '11', '-target', '11', '-encoding', 'UTF-8', '-cp', [jar, std, ...libs, join(O, 'classi')].join(':'), '-d', join(O, 'classi'), join(O, 'gen/it/plancia/app/R.java'), join(O, 'gen/it/plancia/app/Canale.java'), ...readdirSync(src).map(f => join(src, f)))
  // R8 toglie quello che non si usa. I nomi restano: così un errore si capisce, e il motore trova le sue funzioni. JSch e Bouncy Castle caricano le loro classi per nome: restano intere.
  writeFileSync(join(O, 'r8.pro'), '-dontobfuscate\n-keep class it.plancia.app.** { *; }\n-keep class com.jcraft.jsch.** { *; }\n-keep class org.bouncycastle.** { *; }\n-keepattributes InnerClasses,EnclosingMethod,Signature\n-dontwarn **\n-assumenosideeffects class kotlin.jvm.internal.Intrinsics { static void check*(...); }\n' + (prova ? '-keep class kotlin.** { *; }\n' : ''))
  run('python3', '-I', '-c', "import sys,os,zipfile\nz=zipfile.ZipFile(sys.argv[1],'w')\nfor r,_,f in os.walk(sys.argv[2]):\n for x in f:\n  if x.endswith('.class'): z.write(os.path.join(r,x),os.path.relpath(os.path.join(r,x),sys.argv[2]))", join(O, 'app.jar'), join(O, 'classi'))
  run(java, '-Xmx2g', '-cp', join(bt, 'lib/d8.jar'), 'com.android.tools.r8.R8', '--release', ...prova ? ['--classfile'] : ['--min-api', '26'], '--lib', jar, '--pg-conf', join(O, 'r8.pro'), '--pg-conf', join(O, 'manifesto.pro'), '--output', prova ? (mkdirSync('uscita', { recursive: true }), resolve('uscita/prova.jar')) : join(O, 'dex'), join(O, 'app.jar'), std, ...libs)
  if (prova) process.exitCode = 0; else {
  // Bouncy Castle legge alcune tabelle dal suo jar: vanno copiate nell'APK, altrimenti mancano quando servono.
  run('python3', '-I', '-c', `
import sys,os,zipfile
out=zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED)
for f in sorted(os.listdir(sys.argv[2])): out.write(os.path.join(sys.argv[2],f),'lib/arm64-v8a/'+f)
for f in sorted(os.listdir(sys.argv[3])):
  if f.endswith('.dex'): out.write(os.path.join(sys.argv[3],f),f)
seen=set(out.namelist())
for j in sys.argv[4:]:
  z=zipfile.ZipFile(j)
  for n in z.namelist():
    if n.endswith(('/','.class','.SF','.RSA','.DSA','MANIFEST.MF')) or n.startswith('META-INF/') or n in seen: continue
    seen.add(n); out.writestr(n,z.read(n))
`, join(O, 'base.apk'), join(O, 'lib'), join(O, 'dex'), ...libs)
  run(join(bt, 'zipalign'), '-P', '16', '-f', '4', join(O, 'base.apk'), join(O, 'ok.apk'))
  // La firma va conservata: senza la stessa chiave gli aggiornamenti non si installano sopra.
  const F = join(A, 'firma'), ks = join(F, 'plancia.p12'), pw = join(F, 'password.txt'); if (!existsSync(ks)) { if (process.env.CI) throw new Error('Manca la chiave in android/firma'); mkdirSync(F, { recursive: true, mode: 0o700 }); writeFileSync(pw, randomBytes(24).toString('hex'), { mode: 0o600 }); run(join(T, 'jdk/bin/keytool'), '-genkeypair', '-keystore', ks, '-storetype', 'PKCS12', '-storepass:file', pw, '-alias', 'plancia', '-keyalg', 'RSA', '-keysize', '4096', '-validity', '10950', '-dname', 'CN=Plancia'); chmodSync(ks, 0o600) }
  mkdirSync('uscita', { recursive: true }); const apk = `uscita/Plancia-${version}.apk`
  run(java, '-jar', join(bt, 'lib/apksigner.jar'), 'sign', '--ks', ks, '--ks-pass', 'file:' + pw, '--ks-key-alias', 'plancia', '--v4-signing-enabled', 'false', '--out', apk, join(O, 'ok.apk'))
  console.log(run(java, '-jar', join(bt, 'lib/apksigner.jar'), 'verify', '--verbose', '--min-sdk-version', '26', apk).toString().split('\n').slice(0, 5).join('\n')); console.log(apk, (statSync(apk).size / 1e6).toFixed(1) + ' MB')
  }
} finally { rmSync(O, { recursive: true, force: true }) }
