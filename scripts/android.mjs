// Builds the APK without Gradle: cargo → aapt2 → kotlinc → javac → R8 → zipalign → apksigner.
// `prova` stops after R8 and leaves the reduced classes in uscita/prova.jar, to run the tests again on those:
// PLANCIA_RIDOTTO=uscita/prova.jar android/tests/test.sh
// android/strumenti must hold android.jar (the SDK's platforms/android-36), bt/ (build-tools 36), kotlinc/, jdk/ (Java
// 17 or newer) and the libraries; ANDROID_NDK_HOME points to NDK r30.
import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs'
import { homedir, tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
const A = resolve('android'),
  T = join(A, 'strumenti'),
  O = mkdtempSync(join(tmpdir(), 'plancia-apk-')),
  bt = join(T, 'bt'),
  jar = join(T, 'android.jar'),
  libs = ['jsch-2.28.9.jar', 'bcprov-jdk18on-1.87.jar', 'bctls-jdk18on-1.87.jar', 'bcutil-jdk18on-1.87.jar'].map(f =>
    join(T, f),
  ),
  std = join(T, 'kotlinc/lib/kotlin-stdlib.jar')
const tryOut = process.argv[2] === 'prova',
  java = join(T, 'jdk/bin/java'),
  run = (c, ...a) => execFileSync(c, a, { stdio: ['ignore', 'pipe', 'inherit'], maxBuffer: 1 << 28 }),
  read = f => readFileSync(f, 'utf8')
// The same version as the PC. Test builds (0.5.0-prova.3 → 50003) update by themselves to the final one (0.5.0 →
// 50099).
const version = /^version = "(\d+\.\d+\.\d+(?:-prova\.\d+)?)"/m.exec(read('engine/Cargo.toml'))[1],
  [base, test] = version.split('-prova.'),
  code = base.split('.').reduce((n, x) => n * 100 + Number(x), 0) * 100 + Number(test ?? 99)
const engine = join(T, 'libvpn.so')
if (!existsSync(engine)) throw new Error('Manca il motore VPN: node scripts/strumenti.mjs android')
const ovpn = join(T, 'libopenvpn.so')
if (!existsSync(ovpn)) throw new Error('Manca OpenVPN: android/vpn/openvpn.sh')
const mesh = join(T, 'libheadscale.so')
if (!existsSync(mesh)) throw new Error('Manca il motore Headscale: node scripts/strumenti.mjs android')
try {
  for (const d of ['assets', 'gen', 'classi', 'dex', 'lib']) mkdirSync(join(O, d))
  // The shared engine, for 64-bit phones. 16 KB pages: the new phones want them. This PC's paths must not stay in the
  // file.
  const three = 'aarch64-linux-android',
    M = resolve('engine/android'),
    N = join(process.env.ANDROID_NDK_HOME ?? join(homedir(), '.cache/plancia-ndk/ndk'), '.'),
    bin = existsSync(join(N, 'toolchains')) ? join(N, 'toolchains/llvm/prebuilt/linux-x86_64/bin') : join(N, 'bin'),
    cc = join(bin, three + '26-clang')
  if (!existsSync(cc)) throw new Error("Manca l'NDK: " + cc)
  execFileSync('cargo', ['build', '--release', '--locked', '--target', three], {
    cwd: M,
    stdio: 'inherit',
    env: {
      ...process.env,
      CARGO_TARGET_DIR: resolve('engine/target'),
      CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER: cc,
      CC_aarch64_linux_android: cc,
      AR_aarch64_linux_android: join(bin, 'llvm-ar'),
      CARGO_ENCODED_RUSTFLAGS: [
        '-Clink-arg=-Wl,-z,max-page-size=16384',
        ...[
          [homedir(), '/casa'],
          [process.cwd(), '/plancia'],
        ].map(([a, b]) => `--remap-path-prefix=${a}=${b}`),
      ].join('\x1f'),
    },
  })
  for (const [from, to] of [
    [resolve('engine/target', three, 'release/libmotore.so'), 'libmotore.so'],
    [engine, 'libvpn.so'],
    [ovpn, 'libopenvpn.so'],
    [mesh, 'libheadscale.so'],
  ])
    copyFileSync(from, join(O, 'lib', to))

  // Licences: Rust crates, Kotlin, Java libraries and programs for the VPN. The same text appears only once, with the
  // list of who uses it.
  const line = '='.repeat(70),
    info = read('engine/data/info.json'),
    { anno: year, titolare: holder } = JSON.parse(info),
    fromJar = f =>
      run(
        'python3',
        '-I',
        '-c',
        'import sys,zipfile\nz=zipfile.ZipFile(sys.argv[1])\nprint("\\n\\n".join(z.read(n).decode() for n in sorted(z.namelist()) if n.startswith("META-INF/LICENSE")))',
        f,
      )
        .toString()
        .trim()
  const meta = JSON.parse(
      run(
        'cargo',
        'metadata',
        '--format-version',
        '1',
        '--locked',
        '--filter-platform',
        three,
        '--manifest-path',
        join(M, 'Cargo.toml'),
      ),
    ),
    nodes = new Map(meta.resolve.nodes.map(n => [n.id, n])),
    used = new Set(),
    follow = id => {
      if (used.has(id)) return
      used.add(id)
      for (const d of nodes.get(id).deps) if (d.dep_kinds.some(k => k.kind === null)) follow(d.pkg)
    }
  follow(meta.resolve.root)
  // Some crates don't carry their text: it is in licenses/crates, with the names on the first line. If a new one is
  // missing it stops here.
  const C = join(A, 'licenses/crates'),
    others = new Map(
      readdirSync(C).flatMap(f => {
        const [names, ...t] = read(join(C, f)).split(/\r?\n/)
        return names.split(' ').map(n => [n, t.join('\n').trim()])
      }),
    )
  const texts = new Map()
  for (const p of meta.packages) {
    if (!used.has(p.id) || p.name.startsWith('plancia')) continue
    const d = dirname(p.manifest_path),
      l = readdirSync(d)
        .filter(f => /^(licen[sc]e|notice|copying|unlicense)/i.test(f) && statSync(join(d, f)).isFile())
        .map(f => read(join(d, f)).trim())
    if (!l.length) {
      if (!others.has(p.name)) throw new Error(`Senza licenza: ${p.name}. Il testo va messo in android/licenses/crates`)
      l.push(others.get(p.name))
    }
    for (const t of l)
      texts.set(t, [...(texts.get(t) ?? []), `${p.name} ${p.version} (${p.license ?? '?'}) ${p.repository ?? ''}`])
  }
  writeFileSync(
    join(O, 'assets/licenze.txt'),
    [
      `Plancia ${version}\n© ${year} ${holder}\n\n@@\n`,
      ...[...texts].map(([t, n]) => `${line}\n${n.sort().join('\n')}\n\n${t}`),
      `${line}\nJSch 2.28.9\n\n${fromJar(libs[0])}`,
      `${line}\nBouncy Castle 1.87\n\n${fromJar(libs[1])}`,
      `${line}\nKotlin (Apache-2.0)\nhttps://kotlinlang.org\n\n${read(join(T, 'kotlinc/license/LICENSE.txt')).trim()}`,
      read(join(A, 'licenses/licenses-vpn.txt')).trim(),
      read(join(A, 'licenses/licenses-openvpn.txt')).trim(),
      read(join(T, 'libheadscale.txt')).trim(),
    ].join('\n\n') + '\n',
  )
  for (const f of ['tmux.sh', 'linux.sh', 'windows.ps1']) copyFileSync(join('engine/data', f), join(O, 'assets', f))

  run(join(bt, 'aapt2'), 'compile', '--dir', join(A, 'res'), '-o', join(O, 'res.zip'))
  run(
    join(bt, 'aapt2'),
    'link',
    '-o',
    join(O, 'base.apk'),
    '-I',
    jar,
    '--manifest',
    join(A, 'AndroidManifest.xml'),
    '--java',
    join(O, 'gen'),
    '--proguard',
    join(O, 'manifesto.pro'),
    '-A',
    join(O, 'assets'),
    '--version-code',
    String(code),
    '--version-name',
    version,
    '--replace-version',
    '--auto-add-overlay',
    join(O, 'res.zip'),
  )
  {
    const c = JSON.parse(read('android/channel.json'))
    writeFileSync(
      join(O, 'gen/it/plancia/app/Canale.java'),
      `package it.plancia.app;\nfinal class Canale { static final String BASE = ${JSON.stringify(c.indirizzo && !tryOut ? c.indirizzo + '/releases' : '')}, KEY = ${JSON.stringify(c.chiave)}; }\n`,
    )
  }
  // Kotlin reads the Java sources, then javac compiles seeing the Kotlin classes: they use each other.
  run(
    java,
    '-Xmx1500m',
    '-cp',
    join(T, 'kotlinc/lib') + '/*',
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-nowarn',
    '-no-jdk',
    '-no-stdlib',
    '-no-reflect',
    '-jvm-target',
    '11',
    '-Xno-param-assertions',
    '-Xno-call-assertions',
    '-Xno-receiver-assertions',
    '-cp',
    [jar, std, ...libs].join(':'),
    '-d',
    join(O, 'classi'),
    join(A, 'kotlin'),
    join(A, 'java'),
    join(O, 'gen'),
  )
  const src = join(A, 'java/it/plancia/app')
  run(
    join(T, 'jdk/bin/javac'),
    '-nowarn',
    '-Xlint:-options',
    '-source',
    '11',
    '-target',
    '11',
    '-encoding',
    'UTF-8',
    '-cp',
    [jar, std, ...libs, join(O, 'classi')].join(':'),
    '-d',
    join(O, 'classi'),
    join(O, 'gen/it/plancia/app/R.java'),
    join(O, 'gen/it/plancia/app/Canale.java'),
    ...readdirSync(src).map(f => join(src, f)),
  )
  // R8 removes what isn't used. The names stay: this way an error can be understood, and the engine finds its
  // functions. JSch and Bouncy Castle load their classes by name: they stay whole.
  writeFileSync(
    join(O, 'r8.pro'),
    '-dontobfuscate\n-keep class it.plancia.app.** { *; }\n-keep class com.jcraft.jsch.** { *; }\n-keep class org.bouncycastle.** { *; }\n-keepattributes InnerClasses,EnclosingMethod,Signature\n-dontwarn **\n-assumenosideeffects class kotlin.jvm.internal.Intrinsics { static void check*(...); }\n' +
      (tryOut ? '-keep class kotlin.** { *; }\n' : ''),
  )
  run(
    'python3',
    '-I',
    '-c',
    "import sys,os,zipfile\nz=zipfile.ZipFile(sys.argv[1],'w')\nfor r,_,f in os.walk(sys.argv[2]):\n for x in f:\n  if x.endswith('.class'): z.write(os.path.join(r,x),os.path.relpath(os.path.join(r,x),sys.argv[2]))",
    join(O, 'app.jar'),
    join(O, 'classi'),
  )
  run(
    java,
    '-Xmx2g',
    '-cp',
    join(bt, 'lib/d8.jar'),
    'com.android.tools.r8.R8',
    '--release',
    ...(tryOut ? ['--classfile'] : ['--min-api', '26']),
    '--lib',
    jar,
    '--pg-conf',
    join(O, 'r8.pro'),
    '--pg-conf',
    join(O, 'manifesto.pro'),
    '--output',
    tryOut ? (mkdirSync('uscita', { recursive: true }), resolve('uscita/prova.jar')) : join(O, 'dex'),
    join(O, 'app.jar'),
    std,
    ...libs,
  )
  if (tryOut) process.exitCode = 0
  else {
    // Bouncy Castle reads some tables from its jar: they have to be copied into the APK, otherwise they are missing
    // when needed.
    run(
      'python3',
      '-I',
      '-c',
      `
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
`,
      join(O, 'base.apk'),
      join(O, 'lib'),
      join(O, 'dex'),
      ...libs,
    )
    run(join(bt, 'zipalign'), '-P', '16', '-f', '4', join(O, 'base.apk'), join(O, 'ok.apk'))
    // The signing key must be kept: without the same key updates don't install on top.
    const F = join(A, 'firma'),
      ks = join(F, 'plancia.p12'),
      pw = join(F, 'password.txt')
    if (!existsSync(ks)) {
      if (process.env.CI) throw new Error('Manca la chiave in android/firma')
      mkdirSync(F, { recursive: true, mode: 0o700 })
      writeFileSync(pw, randomBytes(24).toString('hex'), { mode: 0o600 })
      run(
        join(T, 'jdk/bin/keytool'),
        '-genkeypair',
        '-keystore',
        ks,
        '-storetype',
        'PKCS12',
        '-storepass:file',
        pw,
        '-alias',
        'plancia',
        '-keyalg',
        'RSA',
        '-keysize',
        '4096',
        '-validity',
        '10950',
        '-dname',
        'CN=Plancia',
      )
      chmodSync(ks, 0o600)
    }
    mkdirSync('uscita', { recursive: true })
    const apk = `uscita/Plancia-${version}.apk`
    run(
      java,
      '-jar',
      join(bt, 'lib/apksigner.jar'),
      'sign',
      '--ks',
      ks,
      '--ks-pass',
      'file:' + pw,
      '--ks-key-alias',
      'plancia',
      '--v4-signing-enabled',
      'false',
      '--out',
      apk,
      join(O, 'ok.apk'),
    )
    console.log(
      run(java, '-jar', join(bt, 'lib/apksigner.jar'), 'verify', '--verbose', '--min-sdk-version', '26', apk)
        .toString()
        .split('\n')
        .slice(0, 5)
        .join('\n'),
    )
    console.log(apk, (statSync(apk).size / 1e6).toFixed(1) + ' MB')
  }
} finally {
  rmSync(O, { recursive: true, force: true })
}
