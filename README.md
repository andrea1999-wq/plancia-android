<div align="center">

<img src="docs/icon.png" width="96" alt="">

# Plancia for Android

**Your servers on the phone, in a native Android app.**

[![Latest release](https://img.shields.io/github/v/release/andrea1999-wq/plancia-android?label=release&color=0a64f0)](https://github.com/andrea1999-wq/plancia-android/releases/latest)
[![Tests](https://github.com/andrea1999-wq/plancia-android/actions/workflows/tests.yml/badge.svg)](https://github.com/andrea1999-wq/plancia-android/actions/workflows/tests.yml)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84)
![Kotlin](https://img.shields.io/badge/Kotlin-native-7f52ff)
![Rust](https://img.shields.io/badge/engine-Rust-b7410e)
![English, German, Italian](https://img.shields.io/badge/languages-EN%20%C2%B7%20DE%20%C2%B7%20IT-2e7d32)
[![PolyForm Noncommercial 1.0.0](https://img.shields.io/badge/license-PolyForm%20Noncommercial-lightgrey)](LICENSE)

**English** · [Italiano](#plancia-per-android)

<img src="docs/servers.png" width="200" alt="The list of servers in coloured groups"> <img src="docs/terminal.png" width="200" alt="A terminal with the key bar"> <img src="docs/status.png" width="200" alt="The status of a server"> <img src="docs/proxmox.png" width="200" alt="The Proxmox panel">

<sub>The servers in the pictures are invented.</sub>

</div>

## Install

You need [Plancia on a PC](https://github.com/andrea1999-wq/plancia-windows#install) first: the phone opens the vault created there, it can't create one. Android 8 or newer, 64-bit ARM phones.

1. On the PC, keep the vault on a drive the phone can reach (Google Drive, OneDrive, Dropbox, Nextcloud, kDrive…).
1. **[Download the APK](https://github.com/andrea1999-wq/plancia-android/releases/latest)** and allow your browser to install apps.
1. Open it, type the main password of the PC and pick `archivio.plancia` from that drive.

Releases built on GitHub carry a proof that the file comes from this public code. To check one, use the [GitHub CLI](https://cli.github.com): `gh attestation verify FILE -R andrea1999-wq/plancia-android`. If it finds nothing, that release was built on the author's PC.

| The family | |
|---|---|
| [plancia-windows](https://github.com/andrea1999-wq/plancia-windows) | the program for Windows and Linux · [download](https://github.com/andrea1999-wq/plancia-windows/releases/latest) |
| **plancia-android** | the app for Android, on the same vault (this one) · [download](https://github.com/andrea1999-wq/plancia-android/releases/latest) |
| [plancia-api](https://github.com/andrea1999-wq/plancia-api) | the shared engine: a library, there is no server |

## What it does

| | |
|---|---|
| 🖥️ **Sessions** | SSH, SFTP, RDP, VNC, FTP/FTPS, S3 and Telnet, with the servers, groups and colours you have on the PC |
| ⌨️ **Terminal** | a bar with Esc, Tab, Ctrl, Alt and arrows, and your saved commands |
| 🪟 **Remote desktop** | with touch, keyboard and clipboard |
| 🔀 **Built-in VPN** | WireGuard, Headscale and OpenVPN inside the app (added on the PC, synced with the vault), per server and only for Plancia |
| 📊 **Server status** | processor, memory, temperature, network and disks, over the SSH connection you already have |
| 📦 **Panels** | Proxmox machines and snapshots, containers, disk health |
| 🔒 **Locked** | encrypted vault (scrypt + AES-256-GCM), fingerprint unlock from Android 11, screenshots forbidden unless you allow them |

- **Private**: no account, no telemetry, no Google services.
- **Up to date**: it updates from this page and installs only what is signed with this project's key.
- **Only on the PC**: serial, WSL, XDMCP and RSH. Mosh sessions open as SSH.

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

Where things are:

| Folder | What it holds |
|---|---|
| `android/kotlin/it/plancia/app/` | the app, one screen or one subject per file |
| `android/java/it/plancia/app/` | the network: SSH, FTP, S3, Telnet, RDP, VPN |
| `android/vpn/`, `headscale/` | the VPN engines |
| `android/tests/` | tests, without a phone or in an emulator |
| `engine/` | the vault and the rules shared with the PC: [plancia-api](https://github.com/andrea1999-wq/plancia-api); `engine/android` is the bridge to the app |

Names and comments in the code are in English; script messages are in Italian.

## License

[PolyForm Noncommercial 1.0.0](LICENSE): source-available, **not** open source. Free to read, build, modify, share and use for any noncommercial purpose; commercial use isn't allowed.
How it protects your servers: [SECURITY.md](SECURITY.md). Found a security problem? [Report it privately](https://github.com/andrea1999-wq/plancia-android/security/advisories/new).

---

<div align="center">

<img src="docs/icon.png" width="96" alt="">

# Plancia per Android

**I tuoi server sul telefono, in un’app Android nativa.**

[![Latest release](https://img.shields.io/github/v/release/andrea1999-wq/plancia-android?label=release&color=0a64f0)](https://github.com/andrea1999-wq/plancia-android/releases/latest)
[![Tests](https://github.com/andrea1999-wq/plancia-android/actions/workflows/tests.yml/badge.svg)](https://github.com/andrea1999-wq/plancia-android/actions/workflows/tests.yml)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84)
![Kotlin](https://img.shields.io/badge/Kotlin-native-7f52ff)
![Rust](https://img.shields.io/badge/engine-Rust-b7410e)
![English, German, Italian](https://img.shields.io/badge/languages-EN%20%C2%B7%20DE%20%C2%B7%20IT-2e7d32)
[![PolyForm Noncommercial 1.0.0](https://img.shields.io/badge/license-PolyForm%20Noncommercial-lightgrey)](LICENSE)

[English](#plancia-for-android) · **Italiano**

<img src="docs/servers.png" width="200" alt="L’elenco dei server in gruppi colorati"> <img src="docs/terminal.png" width="200" alt="Un terminale con la barra dei tasti"> <img src="docs/status.png" width="200" alt="Lo stato di un server"> <img src="docs/proxmox.png" width="200" alt="Il pannello Proxmox">

<sub>I server nelle immagini sono inventati.</sub>

</div>

## Installazione

Prima serve [Plancia su un PC](https://github.com/andrea1999-wq/plancia-windows#installazione): il telefono apre l'archivio creato lì, non può crearne uno. Android 8 o più nuovo, telefoni ARM a 64 bit.

1. Sul PC tieni l'archivio su un drive che il telefono raggiunge (Google Drive, OneDrive, Dropbox, Nextcloud, kDrive…).
1. **[Scarica l'APK](https://github.com/andrea1999-wq/plancia-android/releases/latest)** e permetti al browser di installare app.
1. Aprila, scrivi la password principale del PC e scegli `archivio.plancia` da quel drive.

Le versioni compilate su GitHub portano la prova che il file viene da questo codice pubblico. Per controllarne una c'è la [GitHub CLI](https://cli.github.com): `gh attestation verify FILE -R andrea1999-wq/plancia-android`. Se non trova niente, quella versione è stata compilata sul PC dell'autore.

| La famiglia | |
|---|---|
| [plancia-windows](https://github.com/andrea1999-wq/plancia-windows) | il programma per Windows e Linux · [scarica](https://github.com/andrea1999-wq/plancia-windows/releases/latest) |
| **plancia-android** | l’app per Android, sullo stesso archivio (questo) · [scarica](https://github.com/andrea1999-wq/plancia-android/releases/latest) |
| [plancia-api](https://github.com/andrea1999-wq/plancia-api) | il motore comune: una libreria, non c’è un server |

## Che cosa fa

| | |
|---|---|
| 🖥️ **Sessioni** | SSH, SFTP, RDP, VNC, FTP/FTPS, S3 e Telnet, con i server, i gruppi e i colori del PC |
| ⌨️ **Terminale** | una barra con Esc, Tab, Ctrl, Alt e frecce, e i tuoi comandi salvati |
| 🪟 **Desktop remoto** | con tocco, tastiera e appunti |
| 🔀 **VPN inclusa** | WireGuard, Headscale e OpenVPN dentro l'app (si aggiungono dal PC e arrivano con l'archivio), per ogni server e solo per Plancia |
| 📊 **Stato dei server** | processore, memoria, temperatura, rete e dischi, dalla connessione SSH già aperta |
| 📦 **Pannelli** | macchine e snapshot di Proxmox, container, salute dei dischi |
| 🔒 **Chiusa a chiave** | archivio cifrato (scrypt + AES-256-GCM), sblocco con l'impronta da Android 11, schermate vietate se non le permetti |

- **Privata**: nessun account, nessuna telemetria, niente servizi Google.
- **Aggiornata**: si aggiorna da questa pagina e installa solo ciò che è firmato con la chiave di questo progetto.
- **Solo sul PC**: seriale, WSL, XDMCP e RSH. Le sessioni Mosh si aprono come SSH.

## Compilarla da sé

Su Linux con Node.js 22 o più nuovo, `python3`, [Rust](https://rustup.rs) e, la prima volta, `build-essential perl pkg-config` per i motori VPN:

```sh
git clone --recurse-submodules https://github.com/andrea1999-wq/plancia-android.git && cd plancia-android
rustup target add aarch64-linux-android
node scripts/strumenti.mjs android        # piattaforma Android, Kotlin, Java, NDK e motori VPN, controllati con l'impronta
node scripts/android.mjs                  # uscita/Plancia-….apk, senza Gradle
```
La prima compilazione crea una chiave di firma in `android/firma/`, che git ignora: tienila al sicuro, senza gli aggiornamenti non si installano sopra la versione vecchia. Gli aggiornamenti arrivano dalla pagina scritta in `android/channel.json`: metti la tua con la tua chiave pubblica, o lascia vuoto `indirizzo` per non averne.

Prove, senza telefono: `npm ci && node scripts/strumenti.mjs prove && (cd engine/android && cargo build --release) && android/tests/test.sh`

Dove si trova che cosa:

| Cartella | Che cosa contiene |
|---|---|
| `android/kotlin/it/plancia/app/` | l'app, una schermata o un argomento per file |
| `android/java/it/plancia/app/` | la rete: SSH, FTP, S3, Telnet, RDP, VPN |
| `android/vpn/`, `headscale/` | i motori delle VPN |
| `android/tests/` | le prove, senza telefono o in un emulatore |
| `engine/` | l'archivio e le regole in comune con il PC: [plancia-api](https://github.com/andrea1999-wq/plancia-api); `engine/android` è il ponte verso l'app |

Nel codice nomi e commenti sono in inglese; i messaggi degli script sono in italiano.

## Licenza

[PolyForm Noncommercial 1.0.0](LICENSE): il codice si può leggere, compilare, modificare, condividere e usare gratis, ma non per scopi commerciali.
Come protegge i tuoi server: [SECURITY.md](SECURITY.md#italiano). Un problema di sicurezza? [Segnalazione privata](https://github.com/andrea1999-wq/plancia-android/security/advisories/new).
