#!/bin/sh
# Usage: sh rebuild-oracle.sh /path/to/soar-c12ae96.tar.gz /new/temp/directory
# Archive: https://codeload.github.com/XiaoMi/soar/tar.gz/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b
set -eu
test "$(go version)" = "go version go1.26.6 darwin/arm64"
test "$(shasum -a 256 "$1" | cut -d' ' -f1)" = 6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6
mkdir -m 700 "$2"
export GOPATH="$(cd "$2" && pwd -P)" GO111MODULE=off CGO_ENABLED=0 GOARCH=amd64
export GOCACHE="$GOPATH/go-cache"
dir="$GOPATH/src/github.com/XiaoMi/soar"
mkdir -p "$dir"
tar xzf "$1" -C "$dir" --strip-components=1
cd "$dir"
# Same fields as upstream genver.sh, without host paths or a wall-clock timestamp.
cat >common/version.go <<'GO'
package common
const (
 Version = "c12ae96ca63adac5eda38ca07b6d0fdf33a8552b"
 Branch = "archive"
 Compile = "go1.26.6 darwin/amd64"
 GitDirty = 0
 DevPath = ""
)
GO
go build -trimpath -o "$GOPATH/soar" ./cmd/soar
test "$(shasum -a 256 "$GOPATH/soar" | cut -d' ' -f1)" = 2efbeb651897daae038f73f126c28c5a128c5eb1905b6799b3ea3ecc35891d5d
echo "Use MPA_SOAR_BUILD=archive-c12ae96-go1266 and MPA_SOAR_ORACLE=$GOPATH/soar"
