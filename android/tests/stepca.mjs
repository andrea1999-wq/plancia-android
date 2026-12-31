// A real step-ca with its provisioners, dex as the page to sign in, and the sshd that trust it, for StepCaTest.
// PLANCIA_STEPCA=folder with step-ca 0.31, step 0.31, dex 2.46 and dex's folder "web". All passwords are test values.
// WIREPROXY=the program: also a WireGuard network where the CA and "ponte" answer.
import { execFileSync, spawn } from 'node:child_process'
import { generateKeyPairSync } from 'node:crypto'
import { chmodSync, mkdirSync, openSync, readFileSync, writeFileSync } from 'node:fs'
import http from 'node:http'
import https from 'node:https'
import { dirname, join, resolve } from 'node:path'

const PASSWORD = 'prov-pw-test',
  ACCOUNT = process.env.PLANCIA_UTENTE

/** `java` = the one that runs the tests: its keytool makes the list of the authorities it trusts. */
export default async function stepCa(dir, free, children, java) {
  const BIN = process.env.PLANCIA_STEPCA,
    d = join(dir, 'stepca'),
    f = n => join(d, n),
    ca = f('casa'),
    root = join(ca, 'certs/root_ca.crt'),
    env = { ...process.env, STEPPATH: ca, SSL_CERT_FILE: root },
    write = (n, t) => writeFileSync(f(n), t),
    step = (...a) => execFileSync(join(BIN, 'step'), a, { env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }),
    start = (c, a, log) => {
      const o = openSync(f(log), 'a'),
        p = spawn(c, a, { env, stdio: ['ignore', o, o] })
      children.push(p)
      return p
    },
    answers = async url => {
      const agent = new https.Agent({ rejectUnauthorized: false })
      for (let i = 0; i < 100; i++) {
        const ok = await new Promise(r =>
          https.get(url, { agent }, a => r(a.resume().statusCode === 200)).on('error', () => r(false)),
        )
        if (ok) return
        await new Promise(r => setTimeout(r, 100))
      }
      throw new Error('non parte: ' + url)
    }
  // sshd reads the names allowed as the user who signs in.
  chmodSync(dir, 0o711)
  mkdirSync(d)
  const port = await free(),
    dexPort = await free(),
    fixed = await free(),
    url = `https://127.0.0.1:${port}`,
    issuer = `https://127.0.0.1:${dexPort}/dex`
  write('ca-pw', 'ca-pw-test')
  write('pw', PASSWORD)
  write('pw2', 'altra-pw-test')
  // Whatever is requested, the certificate is for this name: that is how a CA for one person can work.
  const extensions = '"extensions":{"permit-pty":"","permit-port-forwarding":""}'
  write('fisso.tpl', `{"type":"user","keyId":{{ toJson .KeyID }},"principals":["svc-test"],${extensions}}`)
  write('no.tpl', '{{ fail "SEGRETO-DELLA-CA" }}')
  step(
    ...[
      'ca',
      'init',
      '--name',
      'T',
      '--dns',
      '127.0.0.1',
      '--dns',
      '10.77.0.1',
      '--address',
      '127.0.0.1:' + port,
      '--ssh',
    ],
    ...['--provisioner', 'primo', '--deployment-type', 'standalone'],
    ...['--password-file', f('ca-pw'), '--provisioner-password-file', f('pw')],
  )
  const leaf = (name, host) =>
    step(
      ...['certificate', 'create', host, f(name + '.crt'), f(name + '.key'), '--profile', 'leaf', '--ca', root],
      ...['--ca-key', join(ca, 'secrets/root_ca_key'), '--ca-password-file', f('ca-pw')],
      ...['--no-password', '--insecure', '--not-after', '48h'],
    )
  leaf('qui', '127.0.0.1')
  leaf('altro', 'altro.example.com')
  leaf('alias', 'localhost')
  write(
    'dex.yaml',
    `issuer: ${issuer}
storage: {type: memory}
web: {https: "127.0.0.1:${dexPort}", tlsCert: ${f('qui.crt')}, tlsKey: ${f('qui.key')}}
frontend: {dir: ${BIN}/web}
oauth2: {skipApprovalScreen: true}
connectors: [{type: mockCallback, id: mock, name: Mock}]
staticClients:
  - {id: libero, name: libero, public: true, redirectURIs: []}
  - {id: fisso, name: fisso, secret: test-secret, redirectURIs: ["http://localhost:${fixed}"]}
`,
  )
  start(join(BIN, 'dex'), ['serve', f('dex.yaml')], 'dex.log')
  await answers(issuer + '/.well-known/openid-configuration')
  const add = (n, ...a) => step('ca', 'provisioner', 'add', n, ...a),
    jwk = (n, pw, ...a) => add(n, '--type', 'JWK', '--create', '--password-file', f(pw), ...a),
    oidc = (n, id, secret, ...a) =>
      add(
        ...[n, '--type', 'OIDC', '--client-id', id, '--client-secret=' + secret, '--ssh'],
        ...['--configuration-endpoint', issuer + '/.well-known/openid-configuration', ...a],
      ),
    template = ['--ssh', '--ssh-template', f('fisso.tpl')]
  jwk('fisso', 'pw', ...template, '--ssh-user-default-dur', '30m', '--ssh-user-max-dur', '1h')
  jwk('corto', 'pw', ...template, '--ssh-user-min-dur', '10s', '--ssh-user-default-dur', '36s')
  jwk('cambia', 'pw', ...template)
  jwk('seconda', 'pw2', ...template)
  jwk('libero', 'pw', '--ssh')
  jwk('rifiuta', 'pw', '--ssh', '--ssh-template', f('no.tpl'))
  jwk('senza-ssh', 'pw', '--ssh=false')
  step(
    ...['crypto', 'jwk', 'create', f('ed.pub'), f('ed.key'), '--kty', 'OKP', '--crv', 'Ed25519'],
    ...['--password-file', f('pw')],
  )
  add(
    ...['eddsa', '--type', 'JWK', '--public-key', f('ed.pub'), '--private-key', f('ed.key')],
    ...['--password-file', f('pw'), ...template],
  )
  oidc('browser', 'libero', '')
  oidc('browser-fisso', 'fisso', 'test-secret', '--listen-address', 'localhost:' + fixed)
  add('acme', '--type', 'ACME')
  const conf = join(ca, 'config/ca.json'),
    before = readFileSync(conf, 'utf8'),
    after = JSON.parse(before),
    by = n => after.authority.provisioners.find(p => p.name === n)
  // Another password for the same provisioner: the CA reads this file again when it gets SIGHUP.
  Object.assign(by('cambia'), { key: by('seconda').key, encryptedKey: by('seconda').encryptedKey })
  write('dopo.json', JSON.stringify(after))
  const p = start(join(BIN, 'step-ca'), ['--password-file', f('ca-pw'), conf], 'ca.log')
  await answers(url + '/health')
  write('cambia.sh', `cp ${f('dopo.json')} ${conf} && kill -HUP ${p.pid}\n`)

  // In front of the CA: with the certificate for another name, or with another time; and somebody else altogether.
  const servers = {}
  const serve = async (name, cert, answer) => {
    const s = https.createServer({ cert: readFileSync(f(cert + '.crt')), key: readFileSync(f(cert + '.key')) }, answer),
      n = (servers[name] = await free())
    await new Promise(r => s.listen(n, '127.0.0.1', r))
  }
  const agent = new https.Agent({ rejectUnauthorized: false }),
    through = more => (q, r) =>
      q.pipe(
        https.request(url + q.url, { method: q.method, agent }, a => {
          r.writeHead(a.statusCode, { ...a.headers, ...more() })
          a.pipe(r)
        }),
      )
  await serve('nome', 'altro', through(Object))
  await serve(
    'ora',
    'qui',
    through(() => ({ date: new Date(Date.now() - 90000).toUTCString() })),
  )
  // The tokens are made out to this address, which isn't that of the CA.
  await serve('alias', 'alias', through(Object))
  const plain = http.createServer((q, r) => r.end('ciao'))
  servers.chiaro = await free()
  await new Promise(r => plain.listen(servers.chiaro, '127.0.0.1', r))
  servers.dex = dexPort
  servers.fisso = fixed

  // ---------- the servers to sign in to ----------
  const ports = {}
  execFileSync('ssh-keygen', ['-q', '-t', 'ed25519', '-N', '', '-f', f('host')])
  write('svc', 'svc-test\nkilgore\n')
  write('altri', 'qualcunaltro\n')
  const sshd = async (name, ...lines) => {
    const n = (ports[name] = await free())
    write(
      'sshd-' + name,
      `${lines.join('\n')}\nPort ${n}\nListenAddress 127.0.0.1\nHostKey ${f('host')}\nTrustedUserCAKeys ${join(ca, 'certs/ssh_user_ca_key.pub')}\nAuthorizedKeysFile none\nPasswordAuthentication no\nKbdInteractiveAuthentication no\nUsePAM no\nPidFile none\nStrictModes no\nPrintMotd no\nLogLevel VERBOSE\nSubsystem sftp internal-sftp\n`,
    )
    children.push(spawn('/usr/sbin/sshd', ['-D', '-E', f(name + '.log'), '-f', f('sshd-' + name)], { stdio: 'ignore' }))
  }
  const names = n => 'AuthorizedPrincipalsFile ' + f(n),
    pam = ['UsePAM yes', 'KbdInteractiveAuthentication yes']
  // Whoever types a password takes longer than this server waits.
  await sshd('fisso', names('svc'), 'LoginGraceTime 3')
  await sshd('ponte', names('svc'))
  await sshd('utente')
  await sshd('altri', names('altri'), ...pam, 'PasswordAuthentication yes')
  await sshd('soloPassword', names('svc'), ...pam, 'PasswordAuthentication yes', 'PubkeyAuthentication no')
  await sshd('due', names('svc'), ...pam, 'AuthenticationMethods publickey,keyboard-interactive')
  await sshd(
    'duePassword',
    names('svc'),
    'UsePAM yes',
    'PasswordAuthentication yes',
    'AuthenticationMethods publickey,password',
  )
  let vpn
  if (process.env.WIREPROXY) {
    const key = () => {
        const k = generateKeyPairSync('x25519')
        return [
          k.privateKey.export({ format: 'der', type: 'pkcs8' }),
          k.publicKey.export({ format: 'der', type: 'spki' }),
        ]
      },
      b64 = b => b.subarray(-32).toString('base64'),
      me = key(),
      there = key(),
      n = await free()
    write(
      'wg.conf',
      `[Interface]\nPrivateKey = ${b64(there[0])}\nAddress = 10.77.0.1/32\nListenPort = ${n}\n\n[Peer]\nPublicKey = ${b64(me[1])}\nAllowedIPs = 10.77.0.2/32\n\n${[port, ports.ponte].map(p => `[TCPServerTunnel]\nListenPort = ${p}\nTarget = 127.0.0.1:${p}\n`).join('\n')}`,
    )
    start(process.env.WIREPROXY, ['-s', '-c', f('wg.conf')], 'wg.log')
    vpn = {
      program: resolve('android/strumenti/vpn-linux'),
      ca: 'https://10.77.0.1:' + port,
      config: `[Interface]\nPrivateKey = ${b64(me[0])}\nAddress = 10.77.0.2/24\n[Peer]\nPublicKey = ${b64(there[1])}\nAllowedIPs = 10.77.0.0/24\nEndpoint = 127.0.0.1:${n}\n`,
    }
  }
  execFileSync(join(dirname(java), 'keytool'), [
    ...['-importcert', '-noprompt', '-alias', 'ca', '-file', root, '-keystore', f('fidati'), '-storepass', 'prova-1'],
  ])
  process.env.JDK_JAVA_OPTIONS = `-Djavax.net.ssl.trustStore=${f('fidati')} -Djavax.net.ssl.trustStorePassword=prova-1`
  await new Promise(r => setTimeout(r, 600))
  return {
    dir: d,
    ports,
    servers,
    vpn,
    url,
    fingerprint: step('certificate', 'fingerprint', root).trim(),
    password: PASSWORD,
    me: execFileSync('id', ['-un'], { encoding: 'utf8' }).trim(),
    account: ACCOUNT ?? '',
  }
}
