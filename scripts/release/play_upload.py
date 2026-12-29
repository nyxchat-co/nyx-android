#!/usr/bin/env python3
"""Uploads a signed bundle to a Google Play track, with the texts of release-notes/.

Usage: PLAY_SERVICE_ACCOUNT_JSON=... play_upload.py <bundle.aab> <version name> <track>

Nothing changes on Google Play before the last request, the commit. While managed publishing is on in the
Play Console, a production release waits there for a person's Publish. Needs only Python and openssl, so no
third-party action ever holds the account's key.
"""

import base64
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

PACKAGE = "com.nyx.nyxchat"
API = "https://androidpublisher.googleapis.com"
SCOPE = "https://www.googleapis.com/auth/androidpublisher"
NOTES_LIMIT = 500


def base64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def access_token(account):
    now = int(time.time())
    claims = {"iss": account["client_email"], "scope": SCOPE, "aud": account["token_uri"], "iat": now, "exp": now + 3600}
    unsigned = base64url(b'{"alg":"RS256","typ":"JWT"}') + "." + base64url(json.dumps(claims).encode())
    with tempfile.NamedTemporaryFile() as key:
        key.write(account["private_key"].encode())
        key.flush()
        signature = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", key.name], input=unsigned.encode(), capture_output=True, check=True
        ).stdout
    form = {"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": f"{unsigned}.{base64url(signature)}"}
    with urllib.request.urlopen(account["token_uri"], urllib.parse.urlencode(form).encode(), timeout=30) as answer:
        return json.load(answer)["access_token"]


def release_notes(folder):
    notes = []
    for file in sorted(folder.glob("*.txt")):
        text = file.read_text(encoding="utf-8").strip()
        if not text or len(text) > NOTES_LIMIT:
            sys.exit(f"{file} has {len(text)} characters; Google Play takes 1 to {NOTES_LIMIT}")
        notes.append({"language": file.stem, "text": text})
    if not notes:
        sys.exit(f"no texts in {folder}")
    return notes


class Play:
    def __init__(self, token):
        self.token = token

    def call(self, method, path, body=None, upload=None):
        url = f"{API}/{'upload/' if upload else ''}androidpublisher/v3/applications/{PACKAGE}/edits{path}"
        kind = "application/octet-stream" if upload else "application/json"
        data = upload or (json.dumps(body).encode() if body is not None else b"" if method == "POST" else None)
        headers = {"Authorization": f"Bearer {self.token}", "Content-Type": kind}
        request = urllib.request.Request(url, data=data, method=method, headers=headers)
        try:
            with urllib.request.urlopen(request, timeout=900 if upload else 60) as answer:
                return json.loads(answer.read() or b"{}")
        except urllib.error.HTTPError as error:
            sys.exit(f"Google Play answered {error.code} to {method} {path.rpartition('/')[2]}: {error.read().decode()[:1000]}")


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    bundle, version, track = pathlib.Path(sys.argv[1]), sys.argv[2], sys.argv[3]
    notes = release_notes(pathlib.Path(__file__).resolve().parents[2] / "release-notes")
    play = Play(access_token(json.loads(os.environ["PLAY_SERVICE_ACCOUNT_JSON"])))

    edit = play.call("POST", "")["id"]
    code = play.call("POST", f"/{edit}/bundles?uploadType=media", upload=bundle.read_bytes())["versionCode"]
    release = {"name": f"{version} ({code})", "versionCodes": [str(code)], "status": "completed", "releaseNotes": notes}
    play.call("PUT", f"/{edit}/tracks/{track}", {"track": track, "releases": [release]})
    play.call("POST", f"/{edit}:validate")
    play.call("POST", f"/{edit}:commit")
    print(f"{version} ({code}) is on the {track} track")


if __name__ == "__main__":
    main()
