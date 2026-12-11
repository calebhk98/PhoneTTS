#!/usr/bin/env bash
set -euo pipefail

destination=$(realpath -m "${1:?Specify the output .tar.gz path}")
cd "$(git rev-parse --show-toplevel)"
workspace=$(mktemp -d)
trap 'rm -rf "$workspace"' EXIT
espeak=app/src/main/cpp/espeak-ng
sonic=$espeak/build-native/_deps/sonic-git-src

git archive --format=tar --prefix=PhoneTTS/ HEAD | tar -x -C "$workspace"
git -C "$espeak" archive --format=tar --prefix=PhoneTTS/$espeak/ HEAD | tar -x -C "$workspace"
{
    printf 'PhoneTTS %s\n' "$(git rev-parse HEAD)"
    printf 'eSpeak NG %s\n' "$(git -C "$espeak" rev-parse HEAD)"
    if [[ -d "$sonic/.git" ]]; then
        git -C "$sonic" archive --format=tar --prefix=PhoneTTS/native-dependencies/sonic/ HEAD | tar -x -C "$workspace"
        printf 'Sonic %s\n' "$(git -C "$sonic" rev-parse HEAD)"
    else
        printf 'Host Sonic source checkout unavailable; check the eSpeak build dependency record.\n'
    fi
    printf 'Build instructions: docs/BUILDING.md, docs/espeak-ng-integration.md and .github/workflows.\n'
} > "$workspace/PhoneTTS/RELEASE-SOURCE.txt"
tar -czf "$destination" -C "$workspace" PhoneTTS
