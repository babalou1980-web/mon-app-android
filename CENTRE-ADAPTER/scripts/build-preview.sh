#!/usr/bin/env bash
# Utiliser un trousseau personnel distinct, conservé en dehors du Git.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?}" "${GRADLE_BIN:?}" "${LEO_AGENDA_KEYSTORE:?}" "${LEO_AGENDA_PASS_FILE:?}"
test -f "$LEO_AGENDA_KEYSTORE"; test -f "$LEO_AGENDA_PASS_FILE"
"$GRADLE_BIN" assembleRelease "$@"
bt="$ANDROID_HOME/build-tools/35.0.0"
apk="$PWD/app/build/outputs/apk/release/app-release-unsigned.apk"
out="$PWD/app/build/outputs/apk/release/Apercu-Agenda-0.1.0.apk"
temp="$(mktemp -d)"; trap 'rm -rf "$temp"' EXIT
"$bt/zipalign" -f 4 "$apk" "$temp/aligned.apk"
"$bt/apksigner" sign --ks "$LEO_AGENDA_KEYSTORE" --ks-key-alias leo-agenda-preview \
  --ks-pass "file:$LEO_AGENDA_PASS_FILE" --out "$out" "$temp/aligned.apk"
cert_report=$("$bt/apksigner" verify --print-certs "$out")
printf '%s\n' "$cert_report" | grep -Fx 'Signer #1 certificate SHA-256 digest: f4989771a87b4fa179066abc98d4ba81e30b980239e69e10f460242b74591898'
metadata=$("$bt/aapt2" dump badging "$out")
printf '%s\n' "$metadata" | grep -F "package: name='ca.leo.agenda.essai' versionCode='1' versionName='0.1.0'"
"$bt/aapt2" dump badging "$out" | awk '/^package:|^application-label:|^launchable-activity:|^uses-permission/'
"$bt/zipalign" -c 4 "$out"
echo "$out"
