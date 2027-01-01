#!/bin/bash
# The app's tests on the PC (Robolectric) with the real engine, without a phone. Usage: android/tests/test.sh [Class…]
# PLANCIA_TIGERVNC=folder with Xtigervnc: tests the desktop against a real VNC server too.
# PLANCIA_FOTO=folder: leaves the pictures of the screens there.
# PLANCIA_RDP=address:port of a test RDP server: connection, and pause when the app is behind (something must move on
# the server).
# PLANCIA_STEPCA=folder with step-ca, step and dex: certificates from a real CA, see stepca.mjs.
# First: node scripts/strumenti.mjs android prove, npm ci, and cargo build --release in engine/android.
set -euo pipefail
cd "$(dirname "$0")/../.."
T=$(cd android/strumenti && pwd); M=$PWD/engine/android/target/release; O=$(mktemp -d); trap 'rm -rf "$O"' EXIT
[ -f "$M/libmotore.so" ] || { echo 'Manca libmotore.so: cd engine/android && cargo build --release' >&2; exit 1; }
mkdir "$O/assets"; cp engine/data/{tmux.sh,linux.sh,windows.ps1} "$O/assets/"; printf 'Plancia\n\n@@\n' > "$O/assets/licenze.txt"
"$T/bt/aapt2" compile --dir android/res -o "$O/res.zip"
"$T/bt/aapt2" link -o "$O/x.apk" -I "$T/android.jar" --manifest android/AndroidManifest.xml --java "$O/gen" --auto-add-overlay -A "$O/assets" "$O/res.zip"
echo 'package it.plancia.app; final class Canale { static final String BASE = "", KEY = ""; }' > "$O/gen/it/plancia/app/Canale.java"
L=$(ls "$T"/*.jar | grep -v '/android.jar$' | paste -sd:); R=$(paste -sd: "$T/robolectric/lista.txt"); S=$T/kotlinc/lib/kotlin-stdlib.jar
# Kotlin reads the Java sources, then javac compiles seeing the Kotlin classes: they use each other.
"$T/jdk/bin/java" -Xmx1500m -cp "$T/kotlinc/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-jdk -no-stdlib -no-reflect -jvm-target 17 -cp "$T/android.jar:$S:$L:$R" -d "$O/classi" android/kotlin android/tests android/java "$O/gen"
"$T/jdk/bin/javac" -nowarn -Xlint:-options -encoding UTF-8 -cp "$T/android.jar:$S:$L:$O/classi" -d "$O/classi" $(find android/java "$O/gen" -name '*.java')
PLANCIA_CASI=$O/casi.json; export PLANCIA_CASI
# In the shared code the PC version works out the cases; in the app's own repository they are ready made.
if [ -f test/fakes.cjs ]; then node android/tests/cases.mjs "$PLANCIA_CASI"; else cp android/tests/cases.json "$PLANCIA_CASI"; fi
mkdir -p "$O/classi/com/android/tools"
printf 'android_resource_apk=%s\nandroid_merged_manifest=%s\nandroid_custom_package=it.plancia.app\n' "$O/x.apk" "$PWD/android/AndroidManifest.xml" > "$O/classi/com/android/tools/test_config.properties"
# The classes already reduced by R8 in place of the whole ones and of the libraries: if it removed too much, it shows
# here.
if [ -n "${PLANCIA_RIDOTTO:-}" ]; then L=$(realpath "$PLANCIA_RIDOTTO"); find "$O/classi/it/plancia/app" -name "*.class" ! -name "*Test*" -delete; fi
C=("$@"); [ $# -gt 0 ] || C=($(cd android/tests && ls ./*Test.kt | sed 's#^\./##; s#\.kt$##'))
# Each class in a process of its own: the engine's library is loaded only once.
E=0; for x in "${C[@]}"; do node android/tests/server.mjs "$T/jdk/bin/java" -Xmx2g --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$M" -Drobolectric.offline=true -Drobolectric.dependency.dir="$T/robolectric/jar" -cp "$O/classi:$L:$S:$R:$T/android.jar" org.junit.runner.JUnitCore "it.plancia.app.$x" || E=1; done
# A test left out must not look like one that passed.
[[ -n "${PLANCIA_STEPCA:-}" || " ${C[*]} " != *" StepCaTest "* ]] || echo "${GITHUB_ACTIONS:+::warning::}StepCaTest NON eseguito: serve PLANCIA_STEPCA"
exit $E
