#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

mapfile -t android < <(python3 - <<'PY'
import tomllib
with open('gradle/libs.versions.toml', 'rb') as catalog:
    versions = tomllib.load(catalog)['versions']
for key in ('android-sdk', 'android-build-tools', 'android-ndk'):
    print(versions[key])
PY
)
sdkmanager "platforms;android-${android[0]}" "build-tools;${android[1]}" "ndk;${android[2]}" 'cmake;3.22.1'
sh scripts/fetch-espeak-ng.sh

source_dir=app/src/main/cpp/espeak-ng
cmake -S "$source_dir" -B "$source_dir/build-native" \
    -DUSE_ASYNC=OFF -DUSE_KLATT=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF \
    -DUSE_LIBPCAUDIO=OFF -DBUILD_SHARED_LIBS=ON
cmake --build "$source_dir/build-native" --target data --parallel "${PHONETTS_BUILD_JOBS:-$(nproc)}"
mkdir -p app/src/main/assets/espeak-ng-data
cp -R "$source_dir/build-native/espeak-ng-data/." app/src/main/assets/espeak-ng-data/
