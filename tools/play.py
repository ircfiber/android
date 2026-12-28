"""Codemagic Play signing and optional internal testing release."""

import argparse
import base64
import os
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET


PACKAGE = "com.kevinpostal.fiberirc"
SIGNER = "C4:67:18:70:CE:AD:06:41:CA:61:78:FB:6D:BD:03:83:EC:00:32:84:3B:6B:2E:35:39:A0:80:7F:8F:3E:2A:FE"
BUNDLE = Path("app/build/outputs/bundle/play/app-play.aab")
ARTIFACT = Path("app/build/verified/app-play.aab")


def firebase_properties(raw):
    required = {"fiberirc.fcmSenderId", "fiberirc.fcmApiKey", "fiberirc.fcmAppId", "fiberirc.fcmProjectId"}
    properties = []
    for line in raw.splitlines():
        if not line.strip():
            continue
        key, _, value = (part.strip() for part in line.partition("="))
        if key not in required or not re.fullmatch(r"[A-Za-z0-9:_-]+", value):
            raise SystemExit("Invalid or duplicate Firebase property")
        required.remove(key)
        properties.append(f"{key}={value}\n")
    if required:
        raise SystemExit("Missing Firebase properties")
    return "".join(properties)


def build(code):
    key = os.environ.pop("CM_ANDROID_KEYSTORE")
    properties = firebase_properties(os.environ.pop("CM_FIREBASE_PROPERTIES"))
    sdkmanager = Path(os.environ["ANDROID_HOME"]) / "cmdline-tools/latest/bin/sdkmanager"
    subprocess.run([sdkmanager, "platforms;android-37.2", "build-tools;36.0.0"], check=True)

    with tempfile.TemporaryDirectory() as gradle_home:
        env = dict(os.environ, GRADLE_USER_HOME=gradle_home)
        gradle = ["./gradlew", "--no-daemon"]
        subprocess.run([*gradle, ":app:testDebugUnitTest"], env=env, check=True)

        # Only the Play build needs the Firebase configuration and release keystore.
        Path(gradle_home, "gradle.properties").write_text(properties)
        keystore = Path.home() / ".android/fiberirc-release.jks"
        keystore.parent.mkdir(exist_ok=True)
        with keystore.open("xb") as store:
            try:
                store.write(base64.b64decode("".join(key.split()), validate=True))
                store.flush()
                if code:
                    gradle.append(f"-Pfiberirc.playVersionCode={code}")
                subprocess.run([*gradle, ":app:bundlePlay"], env=env, check=True)
            finally:
                keystore.unlink()


def verify():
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
    android = "{http://schemas.android.com/apk/res/android}"
    if manifest.get("package") != PACKAGE:
        raise SystemExit("Unexpected Play application ID")
    forbidden = {"android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
                 "android.permission.RECEIVE_BOOT_COMPLETED"}
    for node in manifest.iter():
        name = node.get(android + "name", "")
        if name in forbidden or name.startswith((PACKAGE + ".data.update.", ".data.update.")):
            raise SystemExit(f"Unexpected sideload manifest entry: {name}")
    code = int(manifest.attrib[android + "versionCode"])
    print(f"Verified {PACKAGE} {manifest.attrib[android + 'versionName']} ({code}), SHA256 {SIGNER}", flush=True)
    return code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version_code", type=int)
    parser.add_argument("confirm_internal_version_code", nargs="?", type=int, default=0)
    args = parser.parse_args()
    code, confirm = args.version_code, args.confirm_internal_version_code
    if (os.getenv("CM_TRIGGER_SOURCE") != "api" or os.getenv("CM_PULL_REQUEST") != "false"
            or os.getenv("CM_BRANCH") not in {"main", "ci/codemagic-debug"} or os.getenv("CM_TAG")):
        parser.error("Start a manual build of main or the Codemagic setup branch")
    if not 0 <= code <= 2_100_000_000:
        parser.error("Specify a valid Play versionCode or 0 for the checked-in code")
    credentials = os.environ.pop("GOOGLE_PLAY_SERVICE_ACCOUNT_CREDENTIALS", None)
    if confirm and (confirm != code or os.getenv("CM_BRANCH") != "main" or not credentials):
        parser.error("Internal release requires main, Play credentials and matching explicit version codes")

    os.umask(0o077)
    build(code)
    actual = verify()
    if code and code != actual:
        raise SystemExit(f"AAB versionCode {actual} differs from requested {code}")
    ARTIFACT.parent.mkdir(exist_ok=True)
    BUNDLE.rename(ARTIFACT)
    if confirm:
        subprocess.run(
            ["google-play", "bundles", "publish", "--bundle", ARTIFACT, "--track", "internal"],
            env=dict(os.environ, GOOGLE_PLAY_SERVICE_ACCOUNT_CREDENTIALS=credentials),
            check=True,
        )
        print(f"Released {PACKAGE} ({actual}) to Google Play internal testing")


if __name__ == "__main__":
    main()
