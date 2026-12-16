#!/bin/zsh
# Builds YnovCampus.jar with the bundled JDK, against the local Paper server jar and its libraries.
# (Temporary build: a Gradle build with paper-api can replace this later.)
set -e
cd "${0:A:h}"
ROOT="${PWD:h:h}"
JDK="$ROOT/tools/jdk/Contents/Home/bin"
CP="$ROOT/survival/plugins/worldedit-bukkit-7.4.6.jar:$ROOT/survival/versions/26.3/paper-26.3.jar:$(find "$ROOT/survival/libraries" -name '*.jar' | tr '\n' ':')"
rm -rf build && mkdir -p build/classes
"$JDK/javac" --release 25 -encoding UTF-8 -Xlint:deprecation -cp "$CP" -d build/classes $(find src/main/java -name '*.java')
cp src/main/resources/* build/classes/
"$JDK/jar" --create --file build/YnovCampus.jar -C build/classes .
echo "Built: $PWD/build/YnovCampus.jar"
