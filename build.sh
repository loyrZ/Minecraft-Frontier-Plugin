#!/usr/bin/env bash
# Builds BendingBooks and KorraPack from source.
#
# You need JDK 25 and a Paper 26.3 server folder that has been started once
# (so its libraries/ folder exists) with the Bending jar in plugins/.
#
#   bash build.sh /path/to/your/server
#
# Jars land in out/. Set CP yourself instead of passing a folder if you
# want to build against something else: CP="a.jar:b.jar" bash build.sh
set -euo pipefail

BOOKS_VERSION=$(grep -E '^version:' plugins/BendingBooks/resources/paper-plugin.yml | sed -E "s/version: *'?([^']*)'?/\1/")
KORRA_VERSION=2.4.1

if [ -z "${CP:-}" ]; then
  SERVER="${1:?usage: bash build.sh /path/to/server   (see the top of this file)}"
  [ -d "$SERVER/libraries" ] || { echo "No libraries/ in $SERVER. Start the server once first."; exit 1; }
  BENDING=$(ls "$SERVER"/plugins/bending-paper-*.jar "$SERVER"/plugins/Bending*.jar 2>/dev/null | head -1 || true)
  [ -n "$BENDING" ] || { echo "Put bending-paper-3.17.0.jar in $SERVER/plugins first."; exit 1; }
  CP=$( { find "$SERVER/libraries" "$SERVER/versions" -name '*.jar' 2>/dev/null; echo "$BENDING"; } | paste -sd: - )
fi

rm -rf out && mkdir -p out/classes/books out/classes/korra

echo "Building BendingBooks $BOOKS_VERSION"
javac --release 21 -nowarn -encoding UTF-8 -cp "$CP" -d out/classes/books \
  $(find plugins/BendingBooks/src -name '*.java')
cp plugins/BendingBooks/resources/* out/classes/books/
jar --create --file "out/BendingBooks-$BOOKS_VERSION.jar" -C out/classes/books .

echo "Building KorraPack $KORRA_VERSION"
javac --release 21 -nowarn -encoding UTF-8 -cp "$CP" -d out/classes/korra \
  $(find plugins/KorraPack/src -name '*.java')
cp -r plugins/KorraPack/resources/. out/classes/korra/
jar --create --file "out/KorraPack-$KORRA_VERSION.jar" -C out/classes/korra .

echo
echo "Done:"
echo "  out/BendingBooks-$BOOKS_VERSION.jar  -> server/plugins/"
echo "  out/KorraPack-$KORRA_VERSION.jar     -> server/plugins/Bending/addons/"
