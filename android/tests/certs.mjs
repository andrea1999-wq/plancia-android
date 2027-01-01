// Servers and keys for CertTest: a real sshd for each case, with certificates made by ssh-keygen.
// PLANCIA_UTENTE=name:password of a throwaway account, as root: also a server that asks for the password after the key.
import { execFileSync, spawn, spawnSync } from 'node:child_process'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { userInfo } from 'node:os'
import { join } from 'node:path'

export default async function certs(dir, free, children) {
  const d = join(dir, 'cert'),
    f = n => join(d, n),
    read = n => readFileSync(f(n), 'utf8'),
    gen = (...a) => execFileSync('ssh-keygen', ['-q', ...a], { stdio: ['ignore', 'ignore', 'inherit'] }),
    me = userInfo().username,
    account = process.env.PLANCIA_UTENTE,
    // Signs key.pub and keeps the certificate as name-cert.pub.
    sign = (ca, key, name, principals, ...more) => {
      writeFileSync(f(name + '.pub'), read(key + '.pub'))
      gen('-s', f(ca), '-I', name, '-n', principals, ...more, f(name + '.pub'))
    }
  mkdirSync(d)
  for (const [n, t] of Object.entries({
    ca: 'ed25519',
    altra: 'ed25519',
    clienti: 'ecdsa',
    'h-ed': 'ed25519',
    'h-ec': 'ecdsa',
    'h-rsa': 'rsa',
    ed: 'ed25519',
    ec: 'ecdsa',
    rsa: 'rsa',
    estranea: 'ed25519',
  }))
    gen('-t', t, '-N', '', '-C', n, '-f', f(n))
  gen('-t', 'ed25519', '-N', 'segreta', '-C', 'frase', '-f', f('frase'))
  const past = ['-V', '20200101:20200102']
  sign('ca', 'h-ed', 'h-buono', '127.0.0.1,localhost', '-h')
  sign('ca', 'h-ec', 'h-buono-ec', '127.0.0.1', '-h')
  sign('ca', 'h-rsa', 'h-buono-rsa', '127.0.0.1', '-h')
  sign('ca', 'h-ed', 'h-scaduto', '127.0.0.1', '-h', ...past)
  sign('ca', 'h-ed', 'h-nome', 'altro.example.com', '-h')
  sign('altra', 'h-ed', 'h-altra', '127.0.0.1', '-h')
  for (const k of ['ed', 'ec', 'rsa', 'frase']) sign('clienti', k, 'u-' + k, me)
  sign('clienti', 'ed', 'u-scaduto', me, ...past)
  sign('clienti', 'ed', 'u-nome', 'qualcun-altro')
  sign('clienti', 'ed', 'u-utente', account?.split(':')[0] ?? 'nessuno')
  sign('clienti', 'rsa', 'u-rsa-nome', 'qualcun-altro')

  // Since 9.8 sshd keeps away for a while whoever fails to sign in several times in a row, as these tests do on purpose.
  // The earlier ones don't know the setting and wouldn't start.
  const patient = ['-t', '-f', '/dev/null', '-h', f('h-ed'), '-o', 'PerSourcePenalties=no']
  const calm = spawnSync('/usr/sbin/sshd', patient).status === 0 ? 'PerSourcePenalties no\n' : ''
  const ports = {}
  const start = async (name, ...lines) => {
    const p = (ports[name] = await free())
    writeFileSync(
      f('sshd-' + name),
      // The first value counts: those of the case come before the usual ones.
      `${lines.join('\n')}\n${calm}Port ${p}\nListenAddress 127.0.0.1\nTrustedUserCAKeys ${f('clienti.pub')}\nPasswordAuthentication no\nKbdInteractiveAuthentication no\nUsePAM no\nPidFile none\nStrictModes no\nPrintMotd no\nLogLevel VERBOSE\nSubsystem sftp internal-sftp\n`,
    )
    children.push(spawn('/usr/sbin/sshd', ['-D', '-E', f(name + '.log'), '-f', f('sshd-' + name)], { stdio: 'ignore' }))
  }
  const key = n => 'HostKey ' + f(n),
    cert = n => 'HostCertificate ' + f(n + '-cert.pub'),
    // Without this only a certificate opens the door.
    plain = 'AuthorizedKeysFile ' + f('note'),
    onlyCert = 'AuthorizedKeysFile none',
    ed = key('h-ed')
  writeFileSync(f('note'), ['ed', 'ec', 'rsa', 'frase'].map(n => read(n + '.pub')).join(''))
  await start('buono', ed, cert('h-buono'), plain)
  await start('soloCert', ed, cert('h-buono'), onlyCert)
  await start('buonoEc', key('h-ec'), cert('h-buono-ec'), plain)
  await start('buonoRsa', key('h-rsa'), cert('h-buono-rsa'), plain)
  await start('gex', key('h-rsa'), cert('h-buono-rsa'), plain, 'KexAlgorithms diffie-hellman-group-exchange-sha256')
  await start('scaduto', ed, cert('h-scaduto'), plain)
  await start('nome', ed, cert('h-nome'), plain)
  await start('altra', ed, cert('h-altra'), plain)
  await start('senza', ed, plain)
  await start('nuova', key('h-ec'), plain)
  await start('misto', ed, key('h-rsa'), cert('h-buono-rsa'), plain)
  const soloCert = 'HostKeyAlgorithms ssh-ed25519-cert-v01@openssh.com'
  await start('presentaSolo', ed, cert('h-buono'), plain, soloCert)
  await start('presentaScaduto', ed, cert('h-scaduto'), plain, soloCert)
  await start('pochi', ed, plain, 'MaxAuthTries 2')
  await start('pochiSolo', ed, onlyCert, 'MaxAuthTries 2')
  if (account)
    await start(
      'due',
      ed,
      onlyCert,
      'UsePAM yes',
      'KbdInteractiveAuthentication yes',
      'AuthenticationMethods publickey,keyboard-interactive',
    )
  if (account)
    await start(
      'password',
      ed,
      onlyCert,
      'UsePAM yes',
      'KbdInteractiveAuthentication yes',
      'PasswordAuthentication yes',
    )
  await new Promise(r => setTimeout(r, 600))
  const texts = o => Object.fromEntries(o.map(n => [n, read(n)]))
  return {
    dir: d,
    ports,
    me,
    account: account ?? '',
    keys: texts(['ed', 'ec', 'rsa', 'frase', 'estranea']),
    pub: texts(['ca.pub', 'altra.pub', 'h-ed.pub', 'h-ec.pub', 'h-rsa.pub']),
    certs: texts(
      ['u-ed', 'u-ec', 'u-rsa', 'u-frase', 'u-scaduto', 'u-nome', 'u-utente', 'u-rsa-nome', 'h-buono'].map(
        n => n + '-cert.pub',
      ),
    ),
  }
}
