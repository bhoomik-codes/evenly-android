#!/usr/bin/env bash
# Run once with an empty private directory, not inside a Git repository.
set -euo pipefail
if [[ $# != 1 ]]; then
  echo 'Usage: bash scripts/create-release-signing.sh /private/path/to/new-backup-directory' >&2
  exit 2
fi
umask 077
mkdir -- "$1"
cd -- "$1"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo 'The key backup must be outside every Git working tree.' >&2
  exit 2
fi
export EVENLY_KEY_PASSWORD="$(openssl rand -hex 32)"
keytool -genkeypair -storetype PKCS12 -keystore evenly-release.p12 -alias evenly -keyalg RSA -keysize 3072 \
  -validity 10950 -dname 'CN=Evenly Android' -storepass:env EVENLY_KEY_PASSWORD -keypass:env EVENLY_KEY_PASSWORD
keytool -exportcert -storetype PKCS12 -keystore evenly-release.p12 -alias evenly -storepass:env EVENLY_KEY_PASSWORD -file evenly-release.der
openssl dgst -sha256 -r evenly-release.der | cut -d ' ' -f 1 > certificate-sha256.txt
python3 - <<'PY'
import base64,json,os
from pathlib import Path
key=base64.b64encode(Path('evenly-release.p12').read_bytes()).decode('ascii')
Path('actions-secret.json').write_text(json.dumps({'pkcs12':key,'password':os.environ['EVENLY_KEY_PASSWORD']},separators=(',',':')),encoding='ascii')
PY
unset EVENLY_KEY_PASSWORD
printf '%s\n' 'Keep the backup private. Only certificate-sha256.txt and the DER public certificate can be shared.'
