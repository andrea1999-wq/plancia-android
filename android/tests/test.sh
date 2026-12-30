#!/bin/bash
# Prove dell'app sul PC (Robolectric) con il motore vero, senza telefono. Uso: android/tests/test.sh [Classe…]
# PLANCIA_TIGERVNC=cartella con Xtigervnc: prova il desktop anche contro un server VNC vero. PLANCIA_FOTO=cartella: ci lascia le foto delle schermate.
# PLANCIA_RDP=indirizzo:porta di un server RDP di prova: collegamento, e pausa quando l'app è dietro (sul server deve muoversi qualcosa).
# Prima: node scripts/strumenti.mjs android prove, npm ci, e cargo build --release in engine/android.
set -euo pipefail
cd "$(dirname "$0")/../.."
T=$(cd android/strumenti && pwd); M=$PWD/engine/android/target/release; O=$(mktemp -d); trap 'rm -rf "$O"' EXIT
[ -f "$M/libmotore.so" ] || { echo 'Manca libmotore.so: cd engine/android && cargo build --release' >&2; exit 1; }
mkdir "$O/assets"; cp engine/data/{tmux.sh,linux.sh,windows.ps1} "$O/assets/"; printf 'Plancia\n\n@@\n' > "$O/assets/licenze.txt"
"$T/bt/aapt2" compile --dir android/res -o "$O/res.zip"
"$T/bt/aapt2" link -o "$O/x.apk" -I "$T/android.jar" --manifest android/AndroidManifest.xml --java "$O/gen" --auto-add-overlay -A "$O/assets" "$O/res.zip"
echo 'package it.plancia.app; final class Canale { static final String BASE = "", KEY = ""; }' > "$O/gen/it/plancia/app/Canale.java"
L=$(ls "$T"/*.jar | grep -v '/android.jar$' | paste -sd:); R=$(paste -sd: "$T/robolectric/lista.txt"); S=$T/kotlinc/lib/kotlin-stdlib.jar
# Kotlin legge i sorgenti Java, poi javac compila vedendo le classi Kotlin: si usano a vicenda.
"$T/jdk/bin/java" -Xmx1500m -cp "$T/kotlinc/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-jdk -no-stdlib -no-reflect -jvm-target 17 -cp "$T/android.jar:$S:$L:$R" -d "$O/classi" android/kotlin android/tests android/java "$O/gen"
"$T/jdk/bin/javac" -nowarn -Xlint:-options -encoding UTF-8 -cp "$T/android.jar:$S:$L:$O/classi" -d "$O/classi" $(find android/java "$O/gen" -name '*.java')
PLANCIA_CASI=$O/casi.json; export PLANCIA_CASI
# Nel codice comune i casi li calcola la versione PC; nel repo della sola app sono già pronti.
if [ -f test/fakes.cjs ]; then node android/tests/cases.mjs "$PLANCIA_CASI"; else cp android/tests/cases.json "$PLANCIA_CASI"; fi
mkdir -p "$O/classi/com/android/tools"
printf 'android_resource_apk=%s\nandroid_merged_manifest=%s\nandroid_custom_package=it.plancia.app\n' "$O/x.apk" "$PWD/android/AndroidManifest.xml" > "$O/classi/com/android/tools/test_config.properties"
# Le classi già ridotte da R8 al posto di quelle intere e delle librerie: se ha tolto troppo, qui si vede.
if [ -n "${PLANCIA_RIDOTTO:-}" ]; then L=$(realpath "$PLANCIA_RIDOTTO"); find "$O/classi/it/plancia/app" -name "*.class" ! -name "*Test*" -delete; fi
C=("$@"); [ $# -gt 0 ] || C=($(cd android/tests && ls ./*Test.kt | sed 's#^\./##; s#\.kt$##'))
# Ogni classe in un processo suo: la libreria del motore si carica una volta sola.
E=0; for x in "${C[@]}"; do node android/tests/server.mjs "$T/jdk/bin/java" -Xmx2g --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$M" -Drobolectric.offline=true -Drobolectric.dependency.dir="$T/robolectric/jar" -cp "$O/classi:$L:$S:$R:$T/android.jar" org.junit.runner.JUnitCore "it.plancia.app.$x" || E=1; done; exit $E
