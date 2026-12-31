#!/bin/bash

# Keeps the navia part of THIRD_PARTY_NOTICES.md in step with the navia release this app pins.
#
# navia publishes THIRD_PARTY_NOTICES.md with every release. The text of it from "Rust crates of
# navia" to the end of "Go modules of go-pt" is copied into THIRD_PARTY_NOTICES.md between
# <!-- navia:begin --> and <!-- navia:end -->. The licence texts of those Go modules, which BSD, MIT and
# Apache-2.0 ask for with every copy of the binary, are the release's go-pt-LICENSE-TEXTS.txt: they go
# between <!-- navia-go-texts:begin --> and <!-- navia-go-texts:end -->, with the spaces at line ends
# cut as spotless cuts them. The rest of the file is written by hand.
# The pin is `navia` in gradle/libs.versions.toml; the release is the tag v<pin> of NAVIA_REPO.
#
# Modes:
#   --write   replace the text between each pair of markers
#   --check   fail when the text between the markers differs from the release (CI)
#
# Usage: scripts/notices/sync-navia.sh --write|--check
#
# NAVIA_REPO (default nyxchat-co/navia) and NAVIA_RELEASE_BASE (default the GitHub releases
# download URL; holds <tag>/<asset>, may be a file:// directory) say where the release is.
# NAVIA_RELEASES_TOKEN, while the repository is private, reads the release through the API
# and needs jq.

set -euo pipefail

case "${1:-}" in
    --write|--check) MODE="${1#--}" ;;
    --help|-h)
        sed -n '3,/^set -euo/p' "${BASH_SOURCE[0]}" | sed '$d' | sed 's/^# \{0,1\}//'
        exit 0
        ;;
    *)
        echo "usage: $0 --write|--check" >&2
        exit 2
        ;;
esac

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
NAVIA_REPO="${NAVIA_REPO:-nyxchat-co/navia}"
NAVIA_RELEASE_BASE="${NAVIA_RELEASE_BASE:-https://github.com/$NAVIA_REPO/releases/download}"

fail() {
    echo "sync-navia: $*" >&2
    exit 1
}

VERSION="$(sed -n 's/^navia = "\([0-9][0-9.]*\)"$/\1/p' "$ROOT/gradle/libs.versions.toml")"
[ -n "$VERSION" ] || fail "no navia version in gradle/libs.versions.toml"
TAG="v$VERSION"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# download <asset> <file>
download() {
    if [ -n "${NAVIA_RELEASES_TOKEN:-}" ] && [ "$NAVIA_RELEASE_BASE" = "https://github.com/$NAVIA_REPO/releases/download" ]; then
        command -v jq > /dev/null 2>&1 || fail "jq not found (needed with NAVIA_RELEASES_TOKEN)"
        local auth id
        auth="$(printf 'header = "Authorization: Bearer %s"\n' "$NAVIA_RELEASES_TOKEN")"
        id="$(curl -q -fsSL --retry 3 --config - -H "Accept: application/vnd.github+json" \
            "https://api.github.com/repos/$NAVIA_REPO/releases/tags/$TAG" <<< "$auth" \
            | jq -r --arg name "$1" '.assets[] | select(.name == $name) | .id')"
        [ -n "$id" ] || fail "release $TAG of $NAVIA_REPO has no asset $1"
        curl -q -fsSL --retry 3 --config - -H "Accept: application/octet-stream" -o "$2" \
            "https://api.github.com/repos/$NAVIA_REPO/releases/assets/$id" <<< "$auth" \
            || fail "cannot download $1 of $NAVIA_REPO $TAG"
    else
        curl -fsSL --retry 3 -o "$2" "$NAVIA_RELEASE_BASE/$TAG/$1" \
            || fail "release $TAG of $NAVIA_REPO has no asset $1"
    fi
}

download THIRD_PARTY_NOTICES.md "$WORK/navia.md"
download go-pt-LICENSE-TEXTS.txt "$WORK/go-texts.txt"

python3 -I - "$MODE" "$ROOT/THIRD_PARTY_NOTICES.md" "$WORK/navia.md" "$WORK/go-texts.txt" "$TAG" <<'PY'
import re
import sys

mode, target, source, go_texts, tag = sys.argv[1:6]

src = open(source, encoding="utf-8").read()
start = src.index("## Rust crates of navia\n")
go = src.index("## Go modules of go-pt\n")
nxt = re.compile(r"^## ", re.M).search(src, go + 1)
block = src[start:nxt.start() if nxt else len(src)].rstrip("\n") + "\n\n"

lines = [line.rstrip() for line in open(go_texts, encoding="utf-8").read().rstrip().split("\n")]
if any(line.lstrip().startswith("```") for line in lines):
    sys.exit("sync-navia: the licence texts of the Go modules hold a code fence")
texts = "## Licence texts of the Go modules\n\n```text\n" + "\n".join(lines) + "\n```\n"

old = open(target, encoding="utf-8").read()
new = old
for name, content in (("navia", block), ("navia-go-texts", texts)):
    begin, end = f"<!-- {name}:begin -->\n", f"<!-- {name}:end -->\n"
    if new.count(begin) != 1 or new.count(end) != 1:
        sys.exit(f"sync-navia: THIRD_PARTY_NOTICES.md needs one <!-- {name}:begin --> and one <!-- {name}:end -->")
    head, rest = new.split(begin)
    _, tail = rest.split(end)
    new = head + begin + content + end + tail

if mode == "check":
    if old != new:
        sys.exit(f"sync-navia: THIRD_PARTY_NOTICES.md differs from the notices of navia {tag}; run scripts/notices/sync-navia.sh --write")
    print(f"sync-navia: THIRD_PARTY_NOTICES.md matches navia {tag}")
else:
    open(target, "w", encoding="utf-8").write(new)
    print(f"sync-navia: THIRD_PARTY_NOTICES.md written from navia {tag}")
PY
