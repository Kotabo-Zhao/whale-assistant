#!/usr/bin/env python3
"""Check a legacy Whale APK before replacing it. Read-only unless --install is supplied."""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

PACKAGE = "io.deepseekharness.mobile"


def run(*command: str | Path, timeout: int = 180) -> str:
    process = subprocess.run(command, capture_output=True, text=True, encoding="utf-8",
                             errors="replace", timeout=timeout, check=False)
    if process.returncode:
        reason = (process.stderr or process.stdout).strip()[-350:]
        raise RuntimeError(f"{Path(command[0]).name} failed. {reason}")
    return process.stdout.strip()


def find_tools() -> tuple[Path, Path, Path, Path]:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        raise RuntimeError("Set ANDROID_HOME to the Android SDK directory.")
    root = Path(sdk)
    suffix = ".exe" if os.name == "nt" else ""
    adb = root / "platform-tools" / ("adb" + suffix)
    java = Path(os.environ["JAVA_HOME"]) / "bin" / ("java" + suffix) if os.environ.get("JAVA_HOME") else Path("java")
    versions = [p for p in (root / "build-tools").glob("*") if re.fullmatch(r"\d+(\.\d+)*", p.name)]
    for version in sorted(versions, key=lambda p: tuple(map(int, p.name.split("."))), reverse=True):
        aapt = version / ("aapt" + suffix)
        signer = version / "lib" / "apksigner.jar"
        if adb.is_file() and aapt.is_file() and signer.is_file():
            return adb, aapt, java, signer
    raise RuntimeError("Install Android SDK platform-tools and build-tools.")


@dataclass(frozen=True)
class Identity:
    version: int
    signer: str


def inspect(apk: Path, aapt: Path, java: Path, signer: Path) -> Identity:
    metadata = run(aapt, "dump", "badging", apk)
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)'", metadata, re.M)
    if not match or match[1] != PACKAGE:
        raise RuntimeError(f"Expected {PACKAGE}. A .personal build is a separate application.")
    certs = run(java, "-jar", signer, "verify", "--print-certs", apk)
    hashes = re.findall(r"^Signer #\d+ certificate SHA-256 digest:\s*([a-fA-F0-9]{64})\s*$", certs, re.M)
    if len(hashes) != 1:
        raise RuntimeError("Expected exactly one verified APK signer.")
    return Identity(int(match[2]), hashes[0].lower())


def require_upgrade(old: Identity, new: Identity) -> None:
    if old.signer != new.signer:
        raise RuntimeError("Signing certificates differ. Use the original signing key. Keep the installed app and its data.")
    if new.version <= old.version:
        raise RuntimeError(f"Build with a versionCode greater than {old.version}.")


def installed_info(dump: str) -> tuple[str, str, int]:
    uid = re.search(r"^\s*(?:appId|userId)=(\d+)", dump, re.M)
    first = re.search(r"^\s*firstInstallTime=([^\r\n]+)", dump, re.M)
    version = re.search(r"^\s*versionCode=(\d+)", dump, re.M)
    if not uid or not first or not version:
        raise RuntimeError("Cannot verify the existing installation on this device.")
    return uid[1], first[1].strip(), int(version[1])


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, help="candidate upgrade APK")
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--serial", help="specific adb device, never auto-selected")
    source.add_argument("--previous", type=Path, help="offline comparison with an older APK")
    parser.add_argument("--install", action="store_true", help="perform adb install -r only after all checks")
    args = parser.parse_args()
    if args.install and not args.serial:
        parser.error("--install requires an explicit --serial")
    if args.serial is not None and (not args.serial.strip() or args.serial.startswith("-")):
        parser.error("invalid device serial")
    adb, *tools = find_tools()
    candidate = args.apk.resolve(strict=True)
    new = inspect(candidate, *tools)

    def device(*cmd: str) -> str:
        return run(adb, "-s", args.serial, *cmd)

    def identity() -> tuple[str, str, int]:
        return installed_info(device("shell", "dumpsys", "package", PACKAGE))

    if args.previous:
        old = inspect(args.previous.resolve(strict=True), *tools)
    else:
        before = identity()
        paths = device("shell", "pm", "path", PACKAGE).splitlines()
        if len(paths) != 1 or not paths[0].startswith("package:/") or not paths[0].endswith("/base.apk"):
            raise RuntimeError("Expected a single installed base APK. Split installs need manual verification.")
        # Copy the public APK only. No app-private files, backups or credentials.
        with tempfile.TemporaryDirectory(prefix="whale-verify-") as temp:
            base = Path(temp) / "previous.apk"
            device("pull", paths[0][8:].strip(), str(base))
            old = inspect(base, *tools)
        if before[2] != old.version or before != identity():
            raise RuntimeError("Device installation changed during verification. Run the check again.")
    require_upgrade(old, new)
    print(f"{PACKAGE} {old.version} -> {new.version}, same certificate SHA-256 {new.signer}")
    if not args.install:
        print("Check passed. Nothing was installed.")
        return
    output = device("install", "-r", str(candidate))
    if "Success" not in output.splitlines():
        raise RuntimeError("Android did not report success. Check the installed version before retrying.")
    after = identity()
    if before[:2] != after[:2] or after[2] != new.version:
        raise RuntimeError("Install returned success, but the app identity or version could not be verified.")
    print("Upgrade verified. App ID and first install time retained. Check your reminders and settings in the app.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.SubprocessError) as failure:
        sys.exit(str(failure))
