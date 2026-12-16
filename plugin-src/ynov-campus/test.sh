#!/bin/sh
# Unit tests of the Bukkit-free classes (student verification). Needs any JDK 17+ (java and javac on the PATH).
set -e
cd "$(dirname "$0")"
out="build/test-classes"
rm -rf "$out" && mkdir -p "$out"
javac --release 17 -d "$out" src/main/java/fr/ynov/campus/VerificationCodes.java \
  src/main/java/fr/ynov/campus/Mailer.java src/test/java/fr/ynov/campus/VerificationTest.java
java -cp "$out" fr.ynov.campus.VerificationTest
