#!/bin/bash

# Repository hygiene checks for pull requests:
#
#   paths     no tracked file that belongs to local tooling or holds credentials (see DENIED below)
#   messages  no commit message in BASE..HEAD carries a tool trailer or footer
#   schema    the launch's exported schema is untouched, and a newer version has a migration for every step from it
#   exported  a build left the exported schemas as they are committed
#
# Usage: scripts/ci-hygiene.sh paths
#        scripts/ci-hygiene.sh messages <base-ref> [head-ref]
#        scripts/ci-hygiene.sh schema | exported
#
# Prints file names or commit ids only, never matched text.

set -euo pipefail

DENIED='(^|/)(\.claude|\.cursor|\.codebase-memory|\.idea|\.session-artifact[s]|lessons|xcuserdata)(/|$)|(^|/)(CLAUDE\.md|HANDOF[F][^/]*|\.env|local\.properties|keystore\.properties|signing\.properties|google-services\.json|GoogleService-Info\.plist|processing-register\.md|\.DS_Store)$|\.(jks|keystore|p8|p12|mobileprovision)$'

paths() {
    local hits
    hits="$(git ls-files | grep -E "$DENIED" || true)"
    if [ -n "$hits" ]; then
        echo "FAIL: tracked files that must not be in the repository:" >&2
        echo "$hits" >&2
        return 1
    fi
    echo "OK: no denied paths"
}

messages() {
    local base="$1" head="${2:-HEAD}" bad="" sha
    for sha in $(git rev-list "$base..$head"); do
        if git log -1 --format=%B "$sha" | grep -qiE 'co-authored-b[y]:|claude-sessio[n]|generated wit[h]|anthropi[c]'; then
            bad="$bad$sha"$'\n'
        fi
    done
    if [ -n "$bad" ]; then
        echo "FAIL: commit messages with a tool trailer or footer:" >&2
        echo "$bad" >&2
        return 1
    fi
    echo "OK: commit messages are clean"
}

# The Room version the first public release shipped, and the export of its schema. Neither changes: every install since then
# has data to keep, and Room refuses a file whose schema is not the one its version names.
LAUNCH_SCHEMA=35
LAUNCH_EXPORT=c766bd8895175fe04d3e35226013fe01aaed2c9146abb2ff40b816e7f5b53a58
EXPORTS=app/schemas/com.nyx.nyxchat.data.local.database.AppDatabase
DATABASE=app/src/jvmShared/kotlin/com/nyx/nyxchat/data/local/database/AppDatabase.kt
MIGRATIONS=app/src/jvmShared/kotlin/com/nyx/nyxchat/data/local/database/Migrations.kt
BUILDERS=(
    app/src/main/java/com/nyx/nyxchat/data/crypto/DatabaseEncryptionHelper.kt
    desktopApp/src/desktopMain/kotlin/com/nyx/nyxchat/data/local/DesktopDatabase.kt
)

# A Kotlin file without its comments
code() {
    sed -E -e 's,(^|[[:space:]])//.*,,' -e '/^[[:space:]]*\/?\*/d' "$1"
}

schema() {
    local version from to name steps list file status=0
    version="$(code "$DATABASE" | sed -nE 's/^    version = ([0-9]+),$/\1/p')"
    if ! [[ "$version" =~ ^[0-9]+$ ]] || [ "$version" -lt "$LAUNCH_SCHEMA" ]; then
        echo "FAIL: no schema version of $LAUNCH_SCHEMA or later in $DATABASE" >&2
        return 1
    fi
    if [ "$(shasum -a 256 "$EXPORTS/$LAUNCH_SCHEMA.json" | cut -d' ' -f1)" != "$LAUNCH_EXPORT" ]; then
        echo "FAIL: the exported schema $LAUNCH_SCHEMA is not the released one: raise the version and add a migration" >&2
        status=1
    fi
    steps="$(code "$MIGRATIONS")"
    list="$(awk '/^val MIGRATIONS[: ]/ { on = 1 } on { print } on && /\)$/ { exit }' <<< "$steps")"
    for ((from = LAUNCH_SCHEMA; from < version; from++)); do
        to=$((from + 1)) name="MIGRATION_${from}_$((from + 1))"
        if ! grep -qE "^val $name\b.*[^A-Za-z]Migration\($from, $to\)" <<< "$steps"; then
            echo "FAIL: the schema is at version $version, and $MIGRATIONS has no $name" >&2
            status=1
        elif ! grep -qw "$name" <<< "$list"; then
            echo "FAIL: MIGRATIONS does not list $name" >&2
            status=1
        fi
    done
    for file in "${BUILDERS[@]}"; do
        code "$file" | grep -qF '.addMigrations(*MIGRATIONS)' || { echo "FAIL: $file does not add MIGRATIONS" >&2; status=1; }
    done
    [ "$status" -eq 0 ] && echo "OK: schema version $version can be reached from $LAUNCH_SCHEMA"
    return "$status"
}

# After a build: Room exports the schema of the entities it compiled, so a change no version names shows here
exported() {
    if [ -n "$(git status --porcelain -- app/schemas)" ]; then
        echo "FAIL: the build exported another schema than the committed one: raise the version, add a migration and commit its export" >&2
        git status --porcelain -- app/schemas >&2
        return 1
    fi
    echo "OK: the exported schema is the committed one"
}

case "${1:-}" in
    paths) paths ;;
    schema) schema ;;
    exported) exported ;;
    messages) [ -n "${2:-}" ] || { echo "usage: $0 messages <base-ref> [head-ref]" >&2; exit 2; }; messages "$2" "${3:-HEAD}" ;;
    *) echo "usage: $0 paths | schema | exported | messages <base-ref> [head-ref]" >&2; exit 2 ;;
esac
