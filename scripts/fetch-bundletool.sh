#!/usr/bin/env bash
set -euo pipefail
version=1.18.3
checksum=a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29
destination=${1:?Specify the destination JAR path}
curl --fail --silent --show-error --location \
    "https://github.com/google/bundletool/releases/download/$version/bundletool-all-$version.jar" \
    --output "$destination"
printf '%s  %s\n' "$checksum" "$destination" | sha256sum --check -
