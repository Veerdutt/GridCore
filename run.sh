#!/usr/bin/env bash
set -e
mkdir -p out
javac -cp "lib/*" -d out src/*.java src/warehouse/*.java src/pathfinding/*.java src/routing/*.java src/dispatch/*.java src/db/*.java
java -cp "out:lib/*" Main "$@"
