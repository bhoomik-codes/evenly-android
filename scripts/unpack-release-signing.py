#!/usr/bin/env python3
"""Unpack one GitHub Actions secret into a local keystore and masked shell config."""
import base64
import json
import os
import re
import sys
from pathlib import Path

def main():
    if len(sys.argv) != 3:
        raise ValueError()
    blob = os.environ.get("EVENLY_SIGNING_BUNDLE", "")
    if not 1 <= len(blob) <= 40000:
        raise ValueError()
    fields = json.loads(blob)
    if set(fields) != {"pkcs12", "password"} or not isinstance(fields["password"], str):
        raise ValueError()
    password = fields["password"]
    if not re.fullmatch(r"[0-9a-fA-F]{32,128}", password):
        raise ValueError()
    data = base64.b64decode(fields["pkcs12"], validate=True)
    if not 500 <= len(data) <= 24000:
        raise ValueError()
    keypath, envpath = map(Path, sys.argv[1:])
    os.umask(0o077)
    keypath.write_bytes(data)
    envpath.write_text(
        f"export EVENLY_KEYSTORE_PASSWORD={password}\n"
        f"export EVENLY_KEY_PASSWORD={password}\n"
        "export EVENLY_KEY_ALIAS=evenly\n",
        encoding="ascii",
    )
    print(f"::add-mask::{password}")
    print(f"::add-mask::{fields['pkcs12']}")

if __name__ == "__main__":
    try:
        main()
    except (ValueError, TypeError, KeyError, OSError):
        sys.exit("Invalid release signing secret. No public APK will be published.")
