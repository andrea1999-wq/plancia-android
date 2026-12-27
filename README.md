# Plancia for Android

**English** · [Italiano](README.it.md)

The Android app of [Plancia](https://github.com/andrea1999-wq/plancia-windows), a remote client for your servers. Native, written in Kotlin, on the same Rust engine as the PC. Android 8 or newer, 64-bit ARM phones. In English, German and Italian.

**[Download the APK](https://github.com/andrea1999-wq/plancia-android/releases/latest)**, allow your browser to install apps and open it. Type the main password of your PC, then pick `archivio.plancia` from the drive you already use (Google Drive, OneDrive, Dropbox, Nextcloud, kDrive…).

- SSH, SFTP, RDP, VNC, FTP/FTPS, S3 and Telnet, with the servers, groups and colours you have on the PC
- WireGuard and OpenVPN inside the app, per server and only for Plancia
- Server status, containers, Proxmox and disks over the SSH connection you already have
- Terminal with a key bar, saved commands, remote desktop with touch, keyboard and clipboard
- Encrypted vault (scrypt + AES-256-GCM), fingerprint unlock, screenshots forbidden unless you allow them
- Signed updates from this page: no account, no telemetry, no Google services

## Building your own
On Linux with Node.js 22 or newer, `python3`, [Rust](https://rustup.rs) and, the first time, `build-essential perl pkg-config` for the VPN engines:

```sh
git clone --recurse-submodules https://github.com/andrea1999-wq/plancia-android.git && cd plancia-android
rustup target add aarch64-linux-android
node scripts/strumenti.mjs android        # Android platform, Kotlin, Java, NDK and VPN engines, checked by hash
node scripts/android.mjs                  # uscita/Plancia-….apk, without Gradle
```
The first build creates a signing key in `android/firma/`, which git ignores: keep it safe, without it updates can't be installed over the old version. Updates come from the page in `android/channel.json`: write yours there with your public key, or leave `indirizzo` empty for none.

Tests, without a phone: `npm ci && node scripts/strumenti.mjs prove && (cd engine/android && cargo build --release) && android/tests/test.sh`

## Good to know
- Serial, WSL, XDMCP and RSH exist only on the PC; Mosh sessions open as SSH.
- Code comments and script messages are in Italian.

## Security and licence
How it protects your servers, and how to report a problem: [SECURITY.md](SECURITY.md). [PolyForm Noncommercial 1.0.0](LICENSE): source-available, **not** open source. Free to read, build, modify, share and use for any noncommercial purpose; commercial use isn't allowed.
