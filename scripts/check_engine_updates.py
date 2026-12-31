#!/usr/bin/env python3
"""Check compatible stable updates for Linkora's Android engines.

Checks:
  1. NewPipeExtractor (GitHub releases + JitPack build/POM Kotlin check)
  2. youtubedl-android (Maven Central maven-metadata.xml)

Usage:
  python3 scripts/check_engine_updates.py            # dry-run JSON report
  python3 scripts/check_engine_updates.py --apply    # patch app/build.gradle.kts if compatible updates exist
  python3 scripts/check_engine_updates.py --self-test
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP_GRADLE = ROOT / "app" / "build.gradle.kts"
ROOT_GRADLE = ROOT / "build.gradle.kts"

NEWPIPE_RELEASES_API = "https://api.github.com/repos/TeamNewPipe/NewPipeExtractor/releases/latest"
NEWPIPE_JITPACK_BUILD = "https://jitpack.io/api/builds/com.github.TeamNewPipe/NewPipeExtractor/{tag}"
NEWPIPE_JITPACK_POM = "https://jitpack.io/com/github/TeamNewPipe/NewPipeExtractor/{tag}/NewPipeExtractor-{tag}.pom"
YTDLP_ANDROID_META = (
    "https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android/library/maven-metadata.xml"
)
YTDLP_FFMPEG_META = (
    "https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android/ffmpeg/maven-metadata.xml"
)

VERSION_CODE_RE = re.compile(r"(versionCode\s*=\s*)(\d+)")
VERSION_NAME_RE = re.compile(r'(versionName\s*=\s*")([^"]+)(")')
NEWPIPE_DEP_RE = re.compile(r'(com\.github\.TeamNewPipe:NewPipeExtractor:)([^"\s]+)')
YTDLP_LIB_RE = re.compile(r'(io\.github\.junkfood02\.youtubedl-android:library:)([^"\s]+)')
YTDLP_FFMPEG_RE = re.compile(r'(io\.github\.junkfood02\.youtubedl-android:ffmpeg:)([^"\s]+)')
KOTLIN_PLUGIN_RE = re.compile(r'id\("org\.jetbrains\.kotlin\.android"\)\s+version\s+"([^"]+)"')


def _parse_ver(raw: str) -> tuple[int, ...]:
    cleaned = raw.strip().lstrip("vV").split("-", 1)[0]
    parts = [int(p) for p in re.findall(r"\d+", cleaned)]
    return tuple(parts) if parts else (0,)


def _is_stable_tag(tag: str) -> bool:
    lower = tag.lower()
    return not any(tok in lower for tok in ("alpha", "beta", "rc", "snapshot", "pre", "dev"))


def _is_newer(candidate: str, current: str) -> bool:
    c, cur = _parse_ver(candidate), _parse_ver(current)
    width = max(len(c), len(cur))
    return c + (0,) * (width - len(c)) > cur + (0,) * (width - len(cur))


def _bump_patch(version_name: str) -> str:
    nums = [int(p) for p in version_name.split(".") if p.isdigit()]
    if len(nums) >= 3:
        nums[2] += 1
        return ".".join(str(n) for n in nums[:3])
    return f"{version_name}.1"


def _fetch_text(url: str, timeout: int = 20) -> str:
    headers = {"User-Agent": "Linkora-AutoUpdater/1.0"}
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if token and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {token}"
        headers["Accept"] = "application/vnd.github+json"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="replace")


def _extract_kotlin_stdlib_version(pom_xml: str) -> str | None:
    try:
        root = ET.fromstring(pom_xml)
    except ET.ParseError:
        return None
    for elem in root.iter():
        if elem.tag.endswith("dependency"):
            group = artifact = version = ""
            for child in elem:
                tag = child.tag.split("}")[-1]
                if tag == "groupId" and child.text:
                    group = child.text.strip()
                elif tag == "artifactId" and child.text:
                    artifact = child.text.strip()
                elif tag == "version" and child.text:
                    version = child.text.strip()
            if group == "org.jetbrains.kotlin" and artifact == "kotlin-stdlib" and version:
                return version
    return None


def _is_kotlin_compatible(required_stdlib: str | None, project_kotlin: str) -> bool:
    if not required_stdlib:
        return True
    req = _parse_ver(required_stdlib)
    proj = _parse_ver(project_kotlin)
    # Require same major and required minor <= project minor + 1 (Kotlin metadata compatibility window).
    if req[0] != proj[0]:
        return False
    req_minor = req[1] if len(req) > 1 else 0
    proj_minor = proj[1] if len(proj) > 1 else 0
    return req_minor <= proj_minor + 1


def _maven_latest_release(url: str) -> str | None:
    xml_text = _fetch_text(url)
    root = ET.fromstring(xml_text)
    versioning = root.find("versioning")
    if versioning is None:
        return None
    release = versioning.findtext("release")
    if release and _is_stable_tag(release):
        return release.strip()
    return None


def read_current_state(app_gradle: str, root_gradle: str) -> dict[str, str]:
    vc = VERSION_CODE_RE.search(app_gradle)
    vn = VERSION_NAME_RE.search(app_gradle)
    np = NEWPIPE_DEP_RE.search(app_gradle)
    yt = YTDLP_LIB_RE.search(app_gradle)
    kt = KOTLIN_PLUGIN_RE.search(root_gradle)
    return {
        "version_code": vc.group(2) if vc else "0",
        "version_name": vn.group(2) if vn else "0.0.0",
        "newpipe": np.group(2) if np else "",
        "youtubedl_android": yt.group(2) if yt else "",
        "kotlin": kt.group(1) if kt else "2.0.21",
    }


def apply_updates(
    app_gradle: str,
    newpipe_ver: str | None,
    ytdlp_android_ver: str | None,
) -> tuple[str, int, str]:
    out = app_gradle
    if newpipe_ver:
        out = NEWPIPE_DEP_RE.sub(lambda m: f"{m.group(1)}{newpipe_ver}", out, count=1)
    if ytdlp_android_ver:
        out = YTDLP_LIB_RE.sub(lambda m: f"{m.group(1)}{ytdlp_android_ver}", out, count=1)
        out = YTDLP_FFMPEG_RE.sub(lambda m: f"{m.group(1)}{ytdlp_android_ver}", out, count=1)

    vc_match = VERSION_CODE_RE.search(out)
    vn_match = VERSION_NAME_RE.search(out)
    if not vc_match or not vn_match:
        raise RuntimeError("Could not locate versionCode/versionName in app/build.gradle.kts")

    new_code = int(vc_match.group(2)) + 1
    new_name = _bump_patch(vn_match.group(2))
    out = VERSION_CODE_RE.sub(lambda m: f"{m.group(1)}{new_code}", out, count=1)
    out = VERSION_NAME_RE.sub(lambda m: f"{m.group(1)}{new_name}{m.group(3)}", out, count=1)
    return out, new_code, new_name


def run_self_test() -> int:
    sample_app = '''
        versionCode = 31
        versionName = "1.5.0"
        implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
        implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
        implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    '''
    sample_root = 'id("org.jetbrains.kotlin.android") version "2.0.21" apply false'
    state = read_current_state(sample_app, sample_root)
    assert state == {
        "version_code": "31",
        "version_name": "1.5.0",
        "newpipe": "v0.27.1",
        "youtubedl_android": "0.18.1",
        "kotlin": "2.0.21",
    }, state
    assert _is_newer("v0.27.2", "v0.27.1")
    assert not _is_newer("0.18.1", "0.18.1")
    assert not _is_stable_tag("0.19.0-alpha1")
    assert _is_kotlin_compatible("2.1.0", "2.0.21")
    assert not _is_kotlin_compatible("2.5.0", "2.0.21")
    assert _extract_kotlin_stdlib_version(
        "<project><dependencies><dependency><groupId>org.jetbrains.kotlin</groupId>"
        "<artifactId>kotlin-stdlib</artifactId><version>2.5.0</version></dependency>"
        "</dependencies></project>"
    ) == "2.5.0"
    patched, code, name = apply_updates(sample_app, "v0.27.2", "0.18.2")
    assert code == 32 and name == "1.5.1"
    assert "NewPipeExtractor:v0.27.2" in patched
    assert "library:0.18.2" in patched and "ffmpeg:0.18.2" in patched
    print("self-test passed")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true", help="Write compatible updates to app/build.gradle.kts")
    parser.add_argument("--self-test", action="store_true", help="Run offline unit checks")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    app_text = APP_GRADLE.read_text(encoding="utf-8")
    root_text = ROOT_GRADLE.read_text(encoding="utf-8")
    state = read_current_state(app_text, root_text)

    updates: dict[str, dict[str, str]] = {}
    incompatible: list[dict[str, str]] = []
    errors: list[str] = []

    # 1. Check NewPipeExtractor
    try:
        data = json.loads(_fetch_text(NEWPIPE_RELEASES_API))
        latest_np = str(data.get("tag_name") or "").strip()
        if (
            latest_np
            and not data.get("draft")
            and not data.get("prerelease")
            and _is_stable_tag(latest_np)
            and _is_newer(latest_np, state["newpipe"])
        ):
            build_info = json.loads(_fetch_text(NEWPIPE_JITPACK_BUILD.format(tag=latest_np)))
            if build_info.get("status") != "ok":
                incompatible.append({
                    "name": "NewPipeExtractor",
                    "from": state["newpipe"],
                    "to": latest_np,
                    "reason": f"JitPack build status is '{build_info.get('status')}'",
                })
            else:
                pom = _fetch_text(NEWPIPE_JITPACK_POM.format(tag=latest_np))
                req_kt = _extract_kotlin_stdlib_version(pom)
                if not _is_kotlin_compatible(req_kt, state["kotlin"]):
                    incompatible.append({
                        "name": "NewPipeExtractor",
                        "from": state["newpipe"],
                        "to": latest_np,
                        "reason": (
                            f"Requires kotlin-stdlib {req_kt}, project uses Kotlin {state['kotlin']} "
                            "(needs manual Gradle/Kotlin upgrade)"
                        ),
                    })
                else:
                    updates["newpipe"] = {"from": state["newpipe"], "to": latest_np}
    except (urllib.error.URLError, json.JSONDecodeError, TimeoutError) as exc:
        errors.append(f"NewPipeExtractor check failed: {exc}")

    # 2. Check youtubedl-android (both library & ffmpeg must exist at the same version)
    try:
        latest_lib = _maven_latest_release(YTDLP_ANDROID_META)
        latest_ff = _maven_latest_release(YTDLP_FFMPEG_META)
        if latest_lib and latest_ff and latest_lib == latest_ff and _is_newer(latest_lib, state["youtubedl_android"]):
            updates["youtubedl_android"] = {"from": state["youtubedl_android"], "to": latest_lib}
    except (urllib.error.URLError, ET.ParseError, TimeoutError) as exc:
        errors.append(f"youtubedl-android check failed: {exc}")

    result: dict[str, object] = {
        "current": state,
        "has_updates": bool(updates),
        "updates": updates,
        "incompatible": incompatible,
        "errors": errors,
    }

    if args.apply and updates:
        patched, new_code, new_name = apply_updates(
            app_text,
            updates.get("newpipe", {}).get("to"),
            updates.get("youtubedl_android", {}).get("to"),
        )
        APP_GRADLE.write_text(patched, encoding="utf-8")
        result["new_version_code"] = new_code
        result["new_version_name"] = new_name
        summary_parts = [f"{k}: {v['from']} -> {v['to']}" for k, v in updates.items()]
        result["summary"] = ", ".join(summary_parts)

    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
