// Builds the phone's Java part and tests it on this PC against real servers. SERVER = folder with the programs, S3GW =
// versitygw,
// CONSCRYPT = conscrypt-openjdk-uber.jar (Android's TLS), OPENVPN = openvpn 2.7 for this PC (android/vpn/openvpn.sh),
// BANCO = folder with `headscale` and `peer` (headscale/test, built), SOLO=ssh,vpn,ovpn,mesh,telnet,ftp,s3,desk.
const { spawn, execFileSync } = require('node:child_process'),
  fs = require('node:fs'),
  os = require('node:os'),
  path = require('node:path'),
  net = require('node:net'),
  http = require('node:http'),
  tls = require('node:tls'),
  crypto = require('node:crypto')
const T = fs.mkdtempSync(path.join(os.tmpdir(), 'plancia-tel-')),
  S = process.env.SERVER,
  J = 'android/strumenti',
  kids = [],
  env = { ...process.env, LD_LIBRARY_PATH: `${S}/usr/lib/x86_64-linux-gnu` },
  run = (c, a, o = {}) => {
    const k = spawn(c, a, { stdio: 'ignore', ...o })
    kids.push(k)
    return k
  },
  sleep = n => new Promise(r => setTimeout(r, n)),
  only = process.env.SOLO?.split(','),
  want = n => !only || only.includes(n)
const port = async p => {
  for (let i = 0; i < 100; i++) {
    if (
      await new Promise(y => {
        const c = net
          .connect(p, '127.0.0.1', () => {
            c.destroy()
            y(true)
          })
          .on('error', () => y(false))
      })
    )
      return
    await sleep(100)
  }
  throw new Error('porta ' + p)
}
;(async () => {
  let code = 1
  try {
    const jars = fs
        .readdirSync(J)
        .filter(f => f.endsWith('.jar'))
        .map(f => path.resolve(J, f)),
      out = T + '/classi',
      src = 'android/java/it/plancia/app'
    execFileSync(
      J + '/jdk/bin/javac',
      [
        '-nowarn',
        '-Xlint:-options',
        '-encoding',
        'UTF-8',
        '-source',
        '11',
        '-target',
        '11',
        '-cp',
        jars.join(':'),
        '-d',
        out,
        ...fs
          .readdirSync(src)
          .filter(f => !/^(KeepAlive|Finger|Update)/.test(f))
          .map(f => `${src}/${f}`),
        'test/Phone.java',
      ],
      { stdio: ['ignore', 'inherit', 'ignore'] },
    )
    for (const f of ['id', 'ca', 'idc'])
      execFileSync('ssh-keygen', ['-q', '-t', 'ed25519', '-N', '', '-f', `${T}/${f}`])
    // This key opens only with its certificate.
    execFileSync('ssh-keygen', ['-q', '-s', T + '/ca', '-I', 'io', '-n', os.userInfo().username, T + '/idc.pub'])
    for (const p of [22942, 22944]) {
      execFileSync('ssh-keygen', ['-q', '-t', 'ed25519', '-N', '', '-f', T + '/host' + p])
      execFileSync('ssh-keygen', ['-q', '-s', T + '/ca', '-I', 'srv', '-h', '-n', '127.0.0.1', `${T}/host${p}.pub`])
      fs.writeFileSync(
        `${T}/sshd${p}`,
        `Port ${p}\nListenAddress 127.0.0.1\nHostKey ${T}/host${p}\nHostCertificate ${T}/host${p}-cert.pub\nTrustedUserCAKeys ${T}/ca.pub\nAuthorizedKeysFile ${T}/id.pub\nPasswordAuthentication no\nUsePAM no\nPidFile none\nStrictModes no\nSubsystem sftp internal-sftp\nAllowTcpForwarding yes\nMaxStartups 50\n${p === 22944 ? 'KexAlgorithms sntrup761x25519-sha512@openssh.com\n' : ''}`,
      )
      run('/usr/sbin/sshd', ['-D', '-e', '-f', `${T}/sshd${p}`])
      await port(p)
    }
    if (want('vpn')) {
      const key = () => {
          const k = crypto.generateKeyPairSync('x25519')
          return {
            priv: k.privateKey.export({ format: 'der', type: 'pkcs8' }).subarray(-32),
            pub: k.publicKey.export({ format: 'der', type: 'spki' }).subarray(-32),
          }
        },
        me = key(),
        srv = key(),
        b = k => k.toString('base64')
      fs.writeFileSync(
        T + '/wg.conf',
        `[Interface]\nPrivateKey = ${b(srv.priv)}\nAddress = 10.77.0.1/32\nListenPort = 51881\n\n[Peer]\nPublicKey = ${b(me.pub)}\nAllowedIPs = 10.77.0.2/32\n\n[TCPServerTunnel]\nListenPort = 2222\nTarget = 127.0.0.1:22942\n`,
      )
      run(process.env.WIREPROXY ?? 'build/linux/wireproxy/wireproxy', ['-s', '-c', T + '/wg.conf'])
      // The profile goes through the same code that runs on the phone.
      const engineConf = input =>
        execFileSync(
          'cargo',
          ['run', '-q', '--locked', '--manifest-path', 'engine/Cargo.toml', '--example', 'wireguard'],
          { input },
        )
      for (const [f, k] of [
        ['tel', srv.pub],
        ['rotta', key().pub],
      ])
        fs.writeFileSync(
          `${T}/${f}.conf`,
          engineConf(
            `[Interface]\nPrivateKey = ${b(me.priv)}\nAddress = 10.77.0.2/24\n[Peer]\nPublicKey = ${b(k)}\nAllowedIPs = 10.77.0.0/24\nEndpoint = localhost:51881\n`,
          ),
        )
    }
    if (want('ovpn')) {
      // A real OpenVPN server without administrator permissions: its network too lives inside a program
      // (android/vpn/test).
      const O = process.env.OPENVPN,
        D = T + '/ov',
        q = (...a) => execFileSync('openssl', a, { cwd: D, stdio: 'ignore' }),
        read = f => fs.readFileSync(`${D}/${f}`, 'utf8').trim()
      fs.mkdirSync(D)
      q(
        'req',
        '-x509',
        '-newkey',
        'rsa:2048',
        '-nodes',
        '-keyout',
        'ca.key',
        '-out',
        'ca.crt',
        '-days',
        '9',
        '-subj',
        '/CN=ca',
      )
      fs.writeFileSync(D + '/ext', 'extendedKeyUsage=serverAuth\nkeyUsage=digitalSignature,keyEncipherment\n')
      q('req', '-newkey', 'rsa:2048', '-nodes', '-keyout', 's.key', '-out', 's.csr', '-subj', '/CN=srv')
      q(
        'x509',
        '-req',
        '-in',
        's.csr',
        '-CA',
        'ca.crt',
        '-CAkey',
        'ca.key',
        '-CAcreateserial',
        '-out',
        's.crt',
        '-days',
        '9',
        '-extfile',
        'ext',
      )
      q(
        'req',
        '-newkey',
        'rsa:2048',
        '-passout',
        'pass:giu sta"1',
        '-keyout',
        'c.key',
        '-out',
        'c.csr',
        '-subj',
        '/CN=mario',
      )
      q(
        'x509',
        '-req',
        '-in',
        'c.csr',
        '-CA',
        'ca.crt',
        '-CAkey',
        'ca.key',
        '-CAcreateserial',
        '-out',
        'c.crt',
        '-days',
        '9',
      )
      execFileSync(O, ['--genkey', 'tls-crypt', D + '/tc.key'])
      fs.writeFileSync(
        D + '/chi',
        '#!/bin/bash\n{ read -r u; read -r p; } < "$1"\ncase "$u:$p" in\n  "bob:se \\"gre\\\\ta") exit 0;;\n  otp:SCRV1:*) IFS=: read -r _ a b <<< "$p"; [ "$(base64 -d <<< "$a"):$(base64 -d <<< "$b")" = "x:123456" ] && exit 0;;\n  due:primo) echo "CRV1:R:stato9:$(echo -n due | base64):Codice arrivato via SMS" > "$auth_failed_reason_file"; exit 1;;\n  due:CRV1::stato9::777) exit 0;;\nesac\nexit 1\n',
        { mode: 0o755 },
      )
      const srv = `dev tun\ndev-node unix:${path.resolve(J, 'rete-prova')}\nscript-security 3\nsetenv PROVA_PORTA 22942\ntopology subnet\nserver 10.9.0.0 255.255.255.0\npush "dhcp-option DNS 10.9.0.1"\npush "dhcp-option DOMAIN lan.test"\npush "route 10.99.0.0 255.255.255.0"\nproto udp\nlocal 127.0.0.1\nca ca.crt\ncert s.crt\nkey s.key\ndh none\ntls-crypt tc.key\nkeepalive 2 6\npersist-tun\npersist-key\nroute-noexec\ndns-updown disable\nverb 3\ntmp-dir ${D}\n`
      const tel = p =>
        `client\ndev tun\nproto udp\nremote localhost ${p}\nnobind\nremote-cert-tls server\nblock-outside-dns\n<ca>\n${read('ca.crt')}\n</ca>\n<tls-crypt>\n${read('tc.key')}\n</tls-crypt>\n`
      fs.writeFileSync(
        D + '/tel.ovpn',
        `${tel(51895)}<cert>\n${read('c.crt')}\n</cert>\n<key>\n${read('c.key')}\n</key>\n`,
      )
      fs.writeFileSync(D + '/login.ovpn', 'auth-user-pass\n' + tel(51896))
      for (const [p, more] of [
        [51895, ''],
        [51896, `verify-client-cert none\nusername-as-common-name\nauth-user-pass-verify ${D}/chi via-file\n`],
      ]) {
        fs.writeFileSync(`${D}/srv${p}`, `port ${p}\n${srv}${more}`)
        run(O, ['--config', `srv${p}`], { cwd: D, stdio: ['ignore', fs.openSync(`${D}/log${p}`, 'w'), 'ignore'] })
      }
      await sleep(1200)
      // When the test asks for it the server goes quiet for 9 seconds, longer than the phone waits before reconnecting.
      let still
      setInterval(() => {
        if (still || !fs.existsSync(T + '/cadi')) return
        still = true
        const k = kids.find(k => k.spawnargs.includes('srv51895'))
        k.kill('SIGSTOP')
        setTimeout(() => {
          k.kill('SIGCONT')
          fs.rmSync(T + '/cadi', { force: true })
        }, 9000)
      }, 300)
    }
    if (want('mesh')) {
      const B = process.env.BANCO,
        y = `${T}/hs.yaml`,
        H = 'http://127.0.0.1:18080'
      fs.writeFileSync(
        y,
        `server_url: ${H}\nlisten_addr: 127.0.0.1:18080\ngrpc_listen_addr: 127.0.0.1:18081\nnoise: {private_key_path: ${T}/noise.key}\nprefixes: {v4: 100.99.0.0/24, allocation: sequential}\nderp: {server: {enabled: true, region_id: 999, region_code: prova, region_name: prova, stun_listen_addr: "127.0.0.1:13478", private_key_path: ${T}/derp.key, automatically_add_embedded_derp_region: true, ipv4: 127.0.0.1}, urls: [], paths: [], auto_update_enabled: false}\ndatabase: {type: sqlite, sqlite: {path: ${T}/db.sqlite}}\ndns: {magic_dns: true, base_domain: prova.internal, override_local_dns: false, nameservers: {global: []}}\nunix_socket: ${T}/hs.sock\n`,
      )
      run(B + '/headscale', ['-c', y, 'serve'])
      const hs = (...a) =>
        execFileSync(B + '/headscale', ['-c', y, ...a], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })
      for (let i = 0; ; i++) {
        try {
          hs('users', 'list')
          break
        } catch (e) {
          if (i > 50) throw e
          await sleep(200)
        }
      }
      hs('users', 'create', 'a')
      const key = JSON.parse(hs('preauthkeys', 'create', '--user', '1', '--reusable', '-o', 'json')).key,
        far = run(B + '/peer', [H, key, T + '/peer', '2222', '127.0.0.1:22942'], {
          stdio: ['ignore', 'pipe', 'ignore'],
        })
      await new Promise((y, n) => {
        far.stdout.on('data', d => /pronto/.test(d) && y())
        setTimeout(() => n(new Error('banco non pronto')), 25000)
      })
      // The profile goes through the same code that runs on the phone. When the test opens the approval page, it is
      // approved here.
      for (const [f, k] of [
        ['hs-nuovo', ''],
        ['hs-chiave', key],
        ['hs-errata', 'tskey-sbagliata'],
      ])
        fs.writeFileSync(
          `${T}/${f}`,
          execFileSync('cargo', [
            'run',
            '-q',
            '--locked',
            '--manifest-path',
            'engine/Cargo.toml',
            '--example',
            'headscale',
            H,
            '07'.repeat(32),
            k,
            'Telefono di prova',
          ]),
        )
      setInterval(() => {
        if (fs.existsSync(T + '/approva')) {
          const u = fs.readFileSync(T + '/approva', 'utf8')
          fs.rmSync(T + '/approva')
          hs('auth', 'register', '--auth-id', u.split('/').pop(), '--user', 'a')
        }
        if (fs.existsSync(T + '/togli')) {
          fs.rmSync(T + '/togli')
          for (const n of JSON.parse(hs('nodes', 'list', '-o', 'json')))
            if (n.given_name !== 'banco') hs('nodes', 'delete', '-i', String(n.id), '--force')
        }
      }, 200)
    }
    if (want('telnet')) {
      fs.writeFileSync(
        T + '/entra',
        '#!/bin/bash\nread -p "srv login: " u; read -s -p "Password: " p; echo; [ "$u:$p" = "bob:segreta" ] && PS1="dentro$ " exec bash --norc -i || echo NO\n',
        { mode: 0o755 },
      )
      run(
        S + '/usr/bin/socat',
        ['TCP-LISTEN:22924,bind=127.0.0.1,reuseaddr,fork', `EXEC:${S}/usr/sbin/telnetd -h -E ${T}/entra,nofork`],
        { env },
      )
      await port(22924)
      http.createServer((q, r) => r.end('ciao da ' + q.url)).listen(22951, '127.0.0.1')
    }
    if (want('ftp')) {
      fs.mkdirSync(T + '/r-ftp')
      run(
        'python3',
        [
          '-c',
          `import sys\nfrom pyftpdlib.authorizers import DummyAuthorizer as A\nfrom pyftpdlib.handlers import FTPHandler as H\nfrom pyftpdlib.servers import FTPServer as S\na=A();a.add_user('bob','se greta',sys.argv[1],perm='elradfmwMT');H.authorizer=a;H.permit_foreign_addresses=True;S(('127.0.0.1',22921),H).serve_forever()`,
          T + '/r-ftp',
        ],
        { env: { ...process.env, PYTHONPATH: S + '/usr/lib/python3/dist-packages' } },
      )
      await port(22921)
      execFileSync(
        'openssl',
        [
          'req',
          '-x509',
          '-newkey',
          'rsa:2048',
          '-nodes',
          '-keyout',
          T + '/f.pem',
          '-out',
          T + '/f.crt',
          '-days',
          '9',
          '-subj',
          '/CN=ftp',
        ],
        { stdio: 'ignore' },
      )
      fs.appendFileSync(T + '/f.pem', fs.readFileSync(T + '/f.crt'))
      fs.mkdirSync(T + '/vuota')
      fs.mkdirSync(T + '/r-vs')
      for (const [p, more] of [
        [22922, ''],
        [22923, 'implicit_ssl=YES\n'],
      ]) {
        const f = `${T}/vs${p}`
        fs.writeFileSync(
          f,
          `listen=YES\nlisten_address=127.0.0.1\nlisten_port=${p}\nrun_as_launching_user=YES\nanonymous_enable=YES\nlocal_enable=NO\nwrite_enable=YES\nanon_root=${T}/r-vs\nanon_upload_enable=YES\nanon_mkdir_write_enable=YES\nanon_other_write_enable=YES\nanon_umask=022\nsecure_chroot_dir=${T}/vuota\nseccomp_sandbox=NO\nbackground=NO\nftp_username=${os.userInfo().username}\nssl_enable=YES\nallow_anon_ssl=YES\nforce_anon_logins_ssl=YES\nforce_anon_data_ssl=YES\nssl_tlsv1=YES\nrequire_ssl_reuse=YES\nssl_ciphers=HIGH\nrsa_cert_file=${T}/f.pem\nxferlog_enable=NO\n${more}`,
        )
        fs.chmodSync(f, 0o600)
        run(S + '/usr/sbin/vsftpd', [f], { env })
        await port(p)
      }
    }
    if (want('s3')) {
      fs.mkdirSync(T + '/s3/dati', { recursive: true })
      run(process.env.S3GW, [
        '--access',
        'chiave',
        '--secret',
        'segreto/+x',
        '--port',
        '127.0.0.1:22930',
        '--region',
        'eu-central-1',
        'posix',
        T + '/s3',
      ])
      await port(22930)
      execFileSync(
        'openssl',
        [
          'req',
          '-x509',
          '-newkey',
          'rsa:2048',
          '-nodes',
          '-keyout',
          T + '/s.key',
          '-out',
          T + '/s.crt',
          '-days',
          '9',
          '-subj',
          '/CN=s3',
        ],
        { stdio: 'ignore' },
      )
      tls
        .createServer({ key: fs.readFileSync(T + '/s.key'), cert: fs.readFileSync(T + '/s.crt') })
        .on('tlsClientError', () => {})
        .listen(22931, '127.0.0.1')
    }
    if (want('desk')) {
      execFileSync(
        'openssl',
        'req -x509 -newkey rsa:2048 -nodes -days 9 -subj /CN=rdp'
          .split(' ')
          .concat('-keyout', T + '/d.key', '-out', T + '/d.crt'),
        { stdio: 'ignore' },
      )
      // Only the start of an RDP server: greeting, TLS, then it says what was negotiated.
      const desk = async (p, o) => {
        let seen = 0
        const secureContext = tls.createSecureContext({
          key: fs.readFileSync(T + '/d.key'),
          cert: fs.readFileSync(T + '/d.crt'),
          honorCipherOrder: true,
          ...o,
        })
        net
          .createServer(c => {
            c.on('error', () => {})
            c.once('data', () => {
              c.write(Buffer.from('030000130ed000001234000200080002000000', 'hex'))
              const s = new tls.TLSSocket(c, { isServer: true, secureContext })
              s.on('error', () => {})
              s.on('secure', () =>
                o.stumbles && s.getProtocol() === 'TLSv1.3' && !(o.stumbles === 'once' && seen++)
                  ? c.destroy()
                  : s.write(s.getProtocol() + ' ' + s.getCipher().name),
              )
            })
          })
          .listen(p, '127.0.0.1')
        await port(p)
      }
      // A Windows that prefers the old key exchange, one up to 2008 R2, a current one.
      await desk(22961, { maxVersion: 'TLSv1.2', ciphers: 'AES256-GCM-SHA384:ECDHE-RSA-AES256-GCM-SHA384' })
      await desk(22962, { minVersion: 'TLSv1', maxVersion: 'TLSv1', ciphers: 'AES256-SHA@SECLEVEL=0' })
      await desk(22963, {})
      // One that knows better but prefers the old exchange, and one that accepts TLS 1.3 and then hangs up.
      await desk(22964, {
        minVersion: 'TLSv1',
        maxVersion: 'TLSv1',
        ciphers: 'AES256-SHA:ECDHE-RSA-AES256-SHA@SECLEVEL=0',
      })
      await desk(22965, { stumbles: true })
      await desk(22966, { stumbles: 'once', minVersion: 'TLSv1.3' })
    }
    const rdp = await new Promise(y => {
      const c = net
        .connect(3389, '127.0.0.1', () => {
          c.destroy()
          y(true)
        })
        .on('error', () => y(false))
    })
    code = await new Promise(y => {
      const k = spawn(
        J + '/jdk/bin/java',
        [
          '-Djdk.tls.client.enableSessionTicketExtension=false',
          '-cp',
          [
            out,
            ...(process.env.CONSCRYPT ? [process.env.CONSCRYPT] : []),
            ...jars.filter(j => !/android\.jar$/.test(j)),
          ].join(':'),
          'it.plancia.app.Phone',
          T,
          only?.join(',') ?? 'ssh,vpn,ovpn,mesh,telnet,ftp,s3,desk',
          path.resolve(J, 'vpn-linux'),
          ...(rdp ? ['rdp'] : []),
        ],
        { stdio: ['ignore', 'inherit', 'inherit'], env: { ...process.env, LC_ALL: 'C.UTF-8' } },
      )
      kids.push(k)
      k.on('close', y)
    })
  } catch (e) {
    console.error('FALLITO', e)
  }
  for (const k of kids) k.kill()
  await sleep(200)
  fs.rmSync(T, { recursive: true, force: true })
  process.exit(code)
})()
