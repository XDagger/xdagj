#!/bin/sh
set -eu

# Generate SHA256SUMS for the artifacts produced by `mvn package`. Run from any directory.
ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT_DIR"

JAR="target/xdagj-1.0.0-executable.jar"
ZIP="target/xdagj-1.0.0-distribution.zip"

for artifact in "$JAR" "$ZIP"; do
    if [ ! -f "$artifact" ]; then
        echo "missing release artifact: $artifact (run 'mvn clean package' first)" >&2
        exit 1
    fi
done

(
    cd target
    sha256sum "xdagj-1.0.0-executable.jar" "xdagj-1.0.0-distribution.zip" > SHA256SUMS
)

echo "wrote target/SHA256SUMS"
