#!/usr/bin/env python3
"""Check the actual Play bundle, its generated APKs, and their native libraries."""

import argparse
from dataclasses import dataclass
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ANDROID = "{http://schemas.android.com/apk/res/android}"
MIN_PLAY_TARGET = 36
PAGE_SIZE = 16 * 1024
NATIVE_ENTRY = re.compile(r"(?:[^/]+/)?lib/([^/]+)/([^/]+\.so)$")
DEX_ENTRY = re.compile(r"(?:[^/]+/dex/)?classes\d*\.dex$")
UPDATER_TYPES = (
    b"Lcom/phonetts/app/update/ApkInstaller;",
    b"Lcom/phonetts/app/update/ApkUpdateDownloader;",
    b"Lcom/phonetts/app/speech/GitHubAppUpdateController;",
)
PLAY_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.VIBRATE",
    # AndroidX receiver registration on older Android versions, protected by the app certificate.
    "{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}

EXPORTED_COMPONENTS = {
    "com.phonetts.app.MainActivity",
    "com.phonetts.app.automation.TtsAutomationActivity",
    "androidx.media.session.MediaButtonReceiver",
    "com.phonetts.app.playback.PlaybackWidgetProvider",
    "com.phonetts.app.playback.ResumeTileService",
    "androidx.profileinstaller.ProfileInstallReceiver",
}


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def check_play_manifest(manifest_xml):
    manifest = ET.fromstring(manifest_xml)
    package = manifest.attrib["package"]
    permissions = {
        node.attrib[f"{ANDROID}name"]
        for node in manifest
        if node.tag.startswith("uses-permission")
    }
    unexpected = permissions - {value.format(package=package) for value in PLAY_PERMISSIONS}
    if unexpected:
        raise ValueError(f"Unexpected Play manifest permissions: {sorted(unexpected)}")
    sdk = manifest.find("uses-sdk")
    if sdk is None or int(sdk.attrib[f"{ANDROID}targetSdkVersion"]) < MIN_PLAY_TARGET:
        raise ValueError(f"Play target SDK must be at least {MIN_PLAY_TARGET}")
    app = manifest.find("application")
    if app is None or app.get(f"{ANDROID}debuggable") == "true":
        raise ValueError("Expected a release application")
    exported = {
        component.get(f"{ANDROID}name")
        for component in app
        if component.get(f"{ANDROID}exported") == "true"
    }
    if exported - EXPORTED_COMPONENTS:
        raise ValueError(f"Unexpected Play exported components: {sorted(exported - EXPORTED_COMPONENTS)}")
    if any(node.get(f"{ANDROID}name", "").startswith("backend:") for node in app.findall(".//meta-data")):
        raise ValueError("Play manifest registers a remote telemetry backend")
    for provider in app.findall("provider"):
        if provider.get(f"{ANDROID}authorities") == f"{package}.fileprovider":
            raise ValueError("Play manifest contains the APK updater FileProvider")
    for service in app.findall("service"):
        if service.get(f"{ANDROID}name", "").endswith(".playback.PlaybackService"):
            if service.get(f"{ANDROID}foregroundServiceType") not in {"mediaPlayback", "0x00000002", "2"}:
                raise ValueError("PlaybackService must declare a media playback foreground service")
            break
    else:
        raise ValueError("PlaybackService is missing")
    print(f"Manifest {package}: {', '.join(sorted(permissions))}")
    return int(sdk.get(f"{ANDROID}minSdkVersion", "1"))


def check_no_updater(archive):
    for entry in archive.namelist():
        if DEX_ENTRY.fullmatch(entry):
            dex = archive.read(entry)
            for descriptor in UPDATER_TYPES:
                if descriptor in dex:
                    raise ValueError(f"Play archive contains {descriptor.decode()} in {entry}")


@dataclass(frozen=True)
class Library:
    abi: str
    name: str
    entry: str


def libraries(archive):
    for entry in archive.namelist():
        match = NATIVE_ENTRY.fullmatch(entry)
        if match:
            yield Library(*match.groups(), entry)


def check_elf(archive, library, work):
    extracted = work / library.name
    extracted.write_bytes(archive.read(library.entry))
    elf = output("readelf", "-lW", str(extracted))
    segments = [line.split() for line in elf.splitlines() if line.strip().startswith("LOAD ")]
    if not segments:
        raise ValueError(f"No ELF LOAD segments in {library.entry}")
    alignments = [int(segment[-1], 16) for segment in segments]
    print(f"{library.entry}: {', '.join(hex(size) for size in alignments)}")
    if library.abi in {"arm64-v8a", "x86_64"} and any(size < PAGE_SIZE for size in alignments):
        raise ValueError(f"{library.entry} has a LOAD segment aligned below 16 KB")


def check_native_bundle(archive, work):
    native_libraries = list(libraries(archive))
    arm64 = {library.name for library in native_libraries if library.abi == "arm64-v8a"}
    armv7 = {library.name for library in native_libraries if library.abi == "armeabi-v7a"}
    if not arm64 or armv7 - arm64:
        raise ValueError(f"Missing ARM64 native libraries: {sorted(armv7 - arm64)}")
    if "libphonetts_espeak.so" not in arm64 or not any(
        name.startswith("base/assets/espeak-ng-data/") for name in archive.namelist()
    ):
        raise ValueError("The eSpeak native bridge and phoneme data are required for this release")
    for library in native_libraries:
        check_elf(archive, library, work)


def check_split_apks(apks, zipalign, min_sdk, work):
    apksigner = str(Path(zipalign).with_name("apksigner"))
    with ZipFile(apks) as archive:
        entries = [name for name in archive.namelist() if name.endswith(".apk")]
        if not entries:
            raise ValueError("No APKs generated from the bundle")
        for name in entries:
            print(f"APK {name}", flush=True)
            path = work / "split.apk"
            path.write_bytes(archive.read(name))
            subprocess.run([zipalign, "-c", "-P", "16", "4", str(path)], check=True)
            subprocess.run([apksigner, "verify", "--min-sdk-version", str(min_sdk), str(path)], check=True)
            with ZipFile(path) as apk:
                check_no_updater(apk)


def verify(args, work):
    bundletool = ("java", "-jar", args.bundletool)
    bundle = f"--bundle={args.bundle}"
    print(output(*bundletool, "validate", bundle))
    min_sdk = check_play_manifest(output(*bundletool, "dump", "manifest", bundle))
    config = output(*bundletool, "dump", "config", bundle)
    if "PAGE_ALIGNMENT_16K" not in config:
        raise ValueError("Bundle does not request 16 KB APK packaging alignment")
    if args.signed:
        report = output("jarsigner", "-verify", str(args.bundle))
        if "jar verified." not in report or "jar is unsigned" in report:
            raise ValueError("A signed AAB is required")
    with ZipFile(args.bundle) as archive:
        check_no_updater(archive)
        check_native_bundle(archive, work)
    apks = work / "generated.apks"
    # Local split verification uses an ephemeral key. Google Play signs delivered APKs separately.
    split_key = work / "apk-check.p12"
    subprocess.run(
        [
            "keytool", "-genkeypair", "-storetype", "PKCS12", "-keystore", str(split_key),
            "-storepass", "apk-check-only", "-alias", "apk-check", "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "2", "-dname", "CN=PhoneTTS split verification",
        ],
        check=True,
    )
    print(output(
        *bundletool, "build-apks", bundle, f"--output={apks}", f"--ks={split_key}",
        "--ks-pass=pass:apk-check-only", "--ks-key-alias=apk-check",
    ))
    check_split_apks(apks, args.zipalign, min_sdk, work)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("bundle", type=Path)
    cli.add_argument("--bundletool", required=True)
    cli.add_argument("--zipalign", required=True)
    cli.add_argument("--signed", action="store_true")
    args = cli.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        verify(args, Path(tmp))


if __name__ == "__main__":
    main()
