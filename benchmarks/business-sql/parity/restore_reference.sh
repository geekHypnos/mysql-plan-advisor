#!/bin/sh
# Reproduce the archived macOS reference executable; never run a database or install a tool.
set -eu
root=${MPA_REFERENCE_BUILD_ROOT:?supply the exact historical build directory, not a personal path}
case "$root" in /*) ;; *) exit 2;; esac
case "$root" in *[!A-Za-z0-9/._-]*) exit 2;; esac
src=$root/src/github.com/XiaoMi/soar
bin=$root/soar
archive=${1:?supply the fixed SOAR source tar.gz}
verify() { printf '%s  %s\n' "$1" "$2" | shasum -a 256 -c - >/dev/null; }
verify 6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6 "$archive"
want=a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c
if [ -f "$bin" ]; then verify "$want" "$bin"; printf '%s\n' "$bin"; exit; fi
[ "$(go version)" = 'go version go1.26.6 darwin/arm64' ] || { echo 'Requires recorded Go toolchain' >&2; exit 1; }
# Go build IDs and SOAR DevPath contain the historical absolute path. Never reuse
# an unknown tree or delete anything already stored there.
umask 077
mkdir "$root" || { echo 'Refusing to overwrite an existing build tree' >&2; exit 1; }
mkdir -p "$src"
tar xzf "$archive" --strip-components=1 -C "$src"
cd "$src"
# genver.sh uses wall clock and local git state. Recreate its recorded output
# for this git-less source archive; no diagnostic source is modified.
cat <<VERSION | gofmt >common/version.go
package common

// -version输出信息
const (
    Version = " "
    Compile = "2026-12-04 23:17:07 +0800 by go version go1.26.6 darwin/arm64"
    Branch = ""
    GitDirty = 0
    DevPath = "$src"
)
VERSION
env GOARCH=amd64 CGO_ENABLED=0 GO111MODULE=off GOPATH="$root" GOCACHE="$root/cache" GOPROXY=off go build -o "$bin" ./cmd/soar
verify "$want" "$bin"
printf '%s\n' "$bin"
