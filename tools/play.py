"""Codemagic Play signing and optional internal testing release."""

import argparse
import base64
import os
from pathlib import Path
import re
import subprocess
import tempfile

from release import BUNDLE, MAX_CODE, PACKAGE, build_release, reserve_code, verify_bundle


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


def build(expected, channel):
    key = os.environ.pop("CM_ANDROID_KEYSTORE")
    properties = firebase_properties(os.environ.pop("CM_FIREBASE_PROPERTIES"))
    code = reserve_code(channel, expected)
    sdkmanager = Path(os.environ["ANDROID_HOME"]) / "cmdline-tools/latest/bin/sdkmanager"
    subprocess.run([sdkmanager, "platforms;android-37.2", "build-tools;36.0.0"], check=True)

    with tempfile.TemporaryDirectory() as gradle_home:
        env = dict(os.environ, GRADLE_USER_HOME=gradle_home)
        subprocess.run(["./gradlew", "--no-daemon", ":app:testDebugUnitTest"], env=env, check=True)

        # Only the Play build needs the Firebase configuration and release keystore.
        Path(gradle_home, "gradle.properties").write_text(properties)
        keystore = Path.home() / ".android/fiberirc-release.jks"
        keystore.parent.mkdir(exist_ok=True)
        with keystore.open("xb") as store:
            try:
                store.write(base64.b64decode("".join(key.split()), validate=True))
                store.flush()
                build_release(code, "play", env=env)
            finally:
                keystore.unlink()
    return code


def version_code(value):
    if not re.fullmatch(r"0|[1-9][0-9]{0,9}", value) or int(value) > MAX_CODE:
        raise argparse.ArgumentTypeError(f"Specify 0 for automatic numbering or a versionCode in 1..{MAX_CODE}")
    return int(value)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version_code", nargs="?", type=version_code, default=0)
    parser.add_argument("confirm_internal_version_code", nargs="?", type=version_code, default=0)
    args = parser.parse_args()
    code, confirm = args.version_code, args.confirm_internal_version_code
    if (os.getenv("CM_TRIGGER_SOURCE") != "api" or os.getenv("CM_PULL_REQUEST") != "false"
            or os.getenv("CM_BRANCH") not in {"main", "ci/codemagic-debug"} or os.getenv("CM_TAG")):
        parser.error("Start a manual build of main or the Codemagic setup branch")
    credentials = os.environ.pop("GOOGLE_PLAY_SERVICE_ACCOUNT_CREDENTIALS", None)
    if confirm and (confirm != code or os.getenv("CM_BRANCH") != "main" or not credentials):
        parser.error("Internal release requires main, Play credentials and matching explicit version codes")

    os.umask(0o077)
    reserved = build(code, "play-internal" if confirm else "play-sign")
    verify_bundle(reserved)
    ARTIFACT.parent.mkdir(exist_ok=True)
    BUNDLE.rename(ARTIFACT)
    if confirm:
        subprocess.run(
            ["google-play", "bundles", "publish", "--bundle", ARTIFACT, "--track", "internal"],
            env=dict(os.environ, GOOGLE_PLAY_SERVICE_ACCOUNT_CREDENTIALS=credentials),
            check=True,
        )
        print(f"Released {PACKAGE} ({reserved}) to Google Play internal testing")


if __name__ == "__main__":
    main()
