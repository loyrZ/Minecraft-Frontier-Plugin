#!/usr/bin/env bash
# Makes MagicAbilities only work while the player holds a blaze rod (the wand),
# so magic and bending never fire at the same time.
#
# MagicAbilities isn't part of this repo, so this patches your own copy:
#
#   bash patch.sh MagicAbilities-0.4.5.jar /path/to/your/server
#
# The server folder is only used to find the Paper API (start it once first).
# Needs JDK 25. Writes MagicAbilities-0.4.5-wand.jar next to this script.
# Replace the normal MagicAbilities jar in plugins/ with it.
set -euo pipefail

JAR="${1:?usage: bash patch.sh MagicAbilities-0.4.5.jar /path/to/server}"
SERVER="${2:?usage: bash patch.sh MagicAbilities-0.4.5.jar /path/to/server}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR="$(cd "$(dirname "$JAR")" && pwd)/$(basename "$JAR")"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

CP=$(find "$SERVER/libraries" "$SERVER/versions" -name '*.jar' 2>/dev/null | paste -sd: -)
[ -n "$CP" ] || { echo "No Paper jars found in $SERVER. Start the server once first."; exit 1; }

cd "$WORK"
mkdir x && (cd x && jar xf "$JAR")
TARGET=x/net/pullolo/magicabilities/events/ExecutionEvents.class
[ -f "$TARGET" ] || { echo "This doesn't look like MagicAbilities 0.4.5 (no ExecutionEvents.class)."; exit 1; }

java "$HERE/MagicPatcher.java" "$TARGET"
javac --release 21 -nowarn -cp "$CP" -d x "$HERE/WandGate.java"

OUT="$HERE/MagicAbilities-0.4.5-wand.jar"
rm -f "$OUT"
(cd x && jar --create --file "$OUT" --manifest META-INF/MANIFEST.MF $(ls -A | grep -v '^META-INF$') META-INF)
echo "Wrote $OUT"
