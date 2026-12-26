# Plancia per Android

[English](README.md) · **Italiano**

L'app Android di [Plancia](https://github.com/andrea1999-wq/plancia-windows), il client per collegarsi ai propri server. Nativa, scritta in Kotlin, con lo stesso motore in Rust del PC. Android 8 o più nuovo, telefoni ARM a 64 bit. In italiano, inglese e tedesco.

**[Scarica l'APK](https://github.com/andrea1999-wq/plancia-android/releases/latest)**, permetti al browser di installare app e aprila. Scrivi la password principale del PC, poi scegli `archivio.plancia` dal drive che usi già (Google Drive, OneDrive, Dropbox, Nextcloud, kDrive…).

- SSH, SFTP, RDP, VNC, FTP/FTPS, S3 e Telnet, con i server, i gruppi e i colori del PC
- WireGuard e OpenVPN dentro l'app, per ogni server e solo per Plancia
- Stato dei server, container, Proxmox e dischi dalla connessione SSH già aperta
- Terminale con la barra dei tasti, comandi salvati, desktop remoto con tocco, tastiera e appunti
- Archivio cifrato (scrypt + AES-256-GCM), sblocco con l'impronta, schermate vietate se non le permetti
- Aggiornamenti firmati da questa pagina: nessun account, nessuna telemetria, niente servizi Google

## Compilarla da sé
Su Linux con Node.js 22 o più nuovo, `unzip`, `python3`, [Rust](https://rustup.rs) e, la prima volta, `build-essential perl pkg-config` per i motori VPN:

```sh
git clone --recurse-submodules https://github.com/andrea1999-wq/plancia-android.git && cd plancia-android
rustup target add aarch64-linux-android
node scripts/strumenti.mjs android        # piattaforma Android, Kotlin, Java, NDK e motori VPN, controllati con l'impronta
node scripts/android.mjs                  # uscita/Plancia-….apk, senza Gradle
```
La prima compilazione crea una chiave di firma in `android/firma/`, che git ignora: tienila al sicuro, senza gli aggiornamenti non si installano sopra la versione vecchia. Gli aggiornamenti arrivano dalla pagina scritta in `android/canale.json`: metti la tua con la tua chiave pubblica, o lascia vuoto `indirizzo` per non averne.

Prove, senza telefono: `npm ci && node scripts/strumenti.mjs prove && (cd motore/android && cargo build --release) && android/prove/prova.sh`

## Da sapere
- Seriale, WSL, XDMCP e RSH ci sono solo sul PC; le sessioni Mosh si aprono come SSH.

## Sicurezza e licenza
Come protegge i tuoi server e come segnalare un problema: [SECURITY.md](SECURITY.md#italiano). Il codice si può leggere, compilare, modificare, condividere e usare gratis, anche per lavoro. Non si può rivendere. Vedi [LICENSE](LICENSE).
