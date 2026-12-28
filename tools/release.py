"""Sign and verify a local Android release without publishing it."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

from release_number import reserve


MAX_CODE = 2_100_000_000
PACKAGE = "com.kevinpostal.fiberirc"
SIGNER = "C4:67:18:70:CE:AD:06:41:CA:61:78:FB:6D:BD:03:83:EC:00:32:84:3B:6B:2E:35:39:A0:80:7F:8F:3E:2A:FE"
ANDROID = "{http://schemas.android.com/apk/res/android}"
APK = Path("app/build/outputs/apk/release/app-release.apk")
UPDATE = Path("app/build/outputs/updates/android-update.json")
BUNDLE = Path("app/build/outputs/bundle/play/app-play.aab")
TASKS = {
    "apk": (":app:writeUpdateManifest",),
    "play": (":app:bundlePlay",),
    "both": (":app:writeUpdateManifest", ":app:bundlePlay"),
}


def reserve_code(channel, expected=0, *, beta_tag=None):
    code = reserve("android", channel, expected=expected, beta_tag=beta_tag)
    print(f"Reserved Android versionCode {code} ({channel})", flush=True)
    return code


def build_release(code, target, *, env=None):
    subprocess.run(
        ["./gradlew", "--no-daemon", f"-Pfiberirc.releaseVersionCode={code}", *TASKS[target]],
        env=env, check=True,
    )


def verify_apk(code):
    sdk = Path(os.environ["ANDROID_HOME"])
    signer = sdk / "build-tools/36.0.0/apksigner"
    analyzer = sdk / "cmdline-tools/latest/bin/apkanalyzer"
    cert = subprocess.check_output([signer, "verify", "--print-certs", APK], text=True)
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$", cert, re.M)
    if len(digests) != 1 or digests[0].upper() != SIGNER.replace(":", ""):
        raise SystemExit("Unexpected APK signer")

    manifest = ET.fromstring(subprocess.check_output([analyzer, "manifest", "print", APK]))
    if manifest.get("package") != PACKAGE or manifest.get(ANDROID + "versionCode") != str(code):
        raise SystemExit(f"Expected APK for {PACKAGE} with versionCode {code}")
    update = json.loads(UPDATE.read_text())
    if update != {
        "applicationId": PACKAGE,
        "versionCode": code,
        "versionName": manifest.attrib[ANDROID + "versionName"],
        "minSdk": int(manifest.find("uses-sdk").attrib[ANDROID + "minSdkVersion"]),
    }:
        raise SystemExit(f"{UPDATE} does not match the signed APK")
    print(f"Verified {APK} and {UPDATE} ({code}), SHA256 {SIGNER}", flush=True)


def verify_bundle(reserved):
    # Strict mode rejects unsigned entries. Android upload keys are self-signed
    # (untrusted chain, exit bit 4), so pin the actual JAR signer independently.
    result = subprocess.run(["jarsigner", "-verify", "-strict", BUNDLE], stdout=subprocess.DEVNULL)
    if result.returncode not in (0, 4):
        raise SystemExit(f"Play bundle signature verification failed ({result.returncode})")
    cert = subprocess.check_output(["keytool", "-J-Duser.language=en", "-printcert", "-jarfile", BUNDLE], text=True)
    if re.findall(r"SHA256:\s*([0-9A-F:]+)", cert) != [SIGNER]:
        raise SystemExit("Unexpected Play bundle signer")

    dump = subprocess.check_output(
        ["android-app-bundle", "dump", "manifest", "--bundle", BUNDLE, "--no-color"],
        stderr=subprocess.STDOUT, text=True,
    )
    # The CLI can include status lines around bundletool's XML.
    manifest = ET.fromstring(dump[dump.index("<manifest"):dump.index("</manifest>") + len("</manifest>")])
    if manifest.get("package") != PACKAGE:
        raise SystemExit("Unexpected Play application ID")
    forbidden = {"android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
                 "android.permission.RECEIVE_BOOT_COMPLETED"}
    for node in manifest.iter():
        name = node.get(ANDROID + "name", "")
        if name in forbidden or name.startswith((PACKAGE + ".data.update.", ".data.update.")):
            raise SystemExit(f"Unexpected sideload manifest entry: {name}")
    code = int(manifest.attrib[ANDROID + "versionCode"])
    if code != reserved:
        raise SystemExit(f"AAB versionCode {code} differs from reservation {reserved}")
    print(f"Verified {PACKAGE} {manifest.attrib[ANDROID + 'versionName']} ({code}), SHA256 {SIGNER}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=TASKS)
    target = parser.parse_args().target
    code = reserve_code(f"local-{target}")
    build_release(code, target)
    if target in ("apk", "both"):
        verify_apk(code)
    if target in ("play", "both"):
        verify_bundle(code)


if __name__ == "__main__":
    main()
