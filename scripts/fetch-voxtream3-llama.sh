#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
dest="$root/app/src/main/cpp/voxtream3/llama.cpp"
# llama-cpp-python v0.3.32's submodule. Matches the embedding and KV API used here.
revision=b3fed31b99f9bd37725833674252bccb429bb183
if [ -d "$dest/.git" ] && [ "$(git -C "$dest" rev-parse HEAD)" = "$revision" ]; then
    exit 0
fi
if [ -e "$dest" ]; then
    printf 'Refusing to overwrite existing llama.cpp checkout at %s\n' "$dest" >&2
    exit 1
fi
git init "$dest"
git -C "$dest" fetch --depth 1 https://github.com/ggml-org/llama.cpp.git "$revision"
git -C "$dest" checkout --detach FETCH_HEAD
