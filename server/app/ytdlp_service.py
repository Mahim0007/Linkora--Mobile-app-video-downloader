"""yt-dlp integration via subprocess (never a shell).

Security notes:
- Arguments are always a list; user input can never become a shell command.
- The URL has already passed the platform allowlist + SSRF checks.
- format_id values coming back from clients are validated against a strict
  pattern before they reach the command line, and a "--" separator keeps a
  hostile value from being parsed as a flag.
- Every subprocess has a hard timeout and runs in its own process group so
  it can be killed cleanly (yt-dlp spawns ffmpeg children).
"""
from __future__ import annotations

import asyncio
import json
import os
import re
import shutil
import signal
import sys
from pathlib import Path
from typing import Any, Awaitable, Callable
from urllib.parse import parse_qs, urlsplit

_FORMAT_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._+\-]{0,63}$")
_PROGRESS_RE = re.compile(r"\[download\]\s+(\d+(?:\.\d+)?)%")

# Synthetic audio choices offered alongside the source's native audio.
AUDIO_MP3_320 = "audio-mp3-320"
AUDIO_MP3_128 = "audio-mp3-128"
AUDIO_M4A = "audio-m4a-best"
AUDIO_FORMAT_IDS = {AUDIO_MP3_320, AUDIO_MP3_128, AUDIO_M4A}


class ResolveError(RuntimeError):
    pass


def valid_format_id(format_id: str) -> bool:
    return format_id in AUDIO_FORMAT_IDS or bool(_FORMAT_ID_RE.match(format_id))


def _ytdlp_command() -> list[str]:
    binary = shutil.which("yt-dlp")
    if binary:
        return [binary]
    return [sys.executable, "-m", "yt_dlp"]


async def _run(args: list[str], timeout: int) -> tuple[int, bytes, bytes]:
    process = await asyncio.create_subprocess_exec(
        *args,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
        start_new_session=True,  # own process group -> clean kill on timeout
    )
    try:
        stdout, stderr = await asyncio.wait_for(process.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        await _reap(process)
        raise ResolveError("Timed out while contacting the platform.") from None
    except asyncio.CancelledError:
        await _reap(process)  # kill+reap or the transport leaks past loop close
        raise
    return process.returncode or 0, stdout, stderr


async def _reap(process: asyncio.subprocess.Process) -> None:
    """Kill the process group and wait for exit, even while cancelling.

    Shielded so the wait completes after CancelledError was delivered;
    an unreaped subprocess transport raises "Event loop is closed"
    from __del__ once the loop shuts down.
    """
    if process.returncode is None:
        _kill_group(process)
    await asyncio.shield(process.wait())


def _kill_group(process: asyncio.subprocess.Process) -> None:
    if hasattr(os, "killpg"):
        try:
            os.killpg(os.getpgid(process.pid), signal.SIGKILL)
            return
        except (ProcessLookupError, PermissionError):
            pass
    try:
        process.kill()
    except ProcessLookupError:
        pass


def is_playlist_url(url: str) -> bool:
    """Heuristic: does this URL point at a playlist/collection?

    A YouTube watch URL that also carries ``list=`` is treated as the single
    video (that is what the user tapped share on); a bare playlist URL, or
    any URL whose path names a playlist/collection, is a playlist. If
    yt-dlp still returns entries for a non-playlist URL, resolve() shapes
    them as a playlist too.
    """
    parts = urlsplit(url)
    path = parts.path.lower()
    query = parse_qs(parts.query)
    if "/playlist" in path or path.rstrip("/").endswith("/playlists"):
        return True
    if "list" in query and "v" not in query:
        return True
    return False


async def _run_json(args: list[str], timeout: int) -> dict[str, Any]:
    returncode, stdout, stderr = await _run(args, timeout)
    if returncode != 0 or not stdout:
        message = stderr.decode(errors="replace").strip().splitlines()
        detail = message[-1] if message else "Could not read that link."
        # Do not echo raw extractor errors verbatim to clients beyond a
        # short, sanitized hint; full text stays in server logs if needed.
        if "private" in detail.lower() or "sign in" in detail.lower():
            detail = "This content is private or requires sign-in on the platform."
        elif "unavailable" in detail.lower() or "removed" in detail.lower():
            detail = "This content is unavailable or was removed."
        else:
            detail = "Could not read that link. It may be private, removed, or unsupported."
        raise ResolveError(detail)
    try:
        info = json.loads(stdout)
    except json.JSONDecodeError:
        raise ResolveError("Unexpected response from the platform.") from None
    if not isinstance(info, dict):
        raise ResolveError("Unexpected response from the platform.")
    return info


async def resolve(
    url: str, platform: str, timeout: int, playlist_limit: int = 50
) -> dict[str, Any]:
    """Fetch metadata + formats for a validated URL, or a playlist listing.

    Playlist URLs use --flat-playlist (fast, no per-video extraction) capped
    at ``playlist_limit`` items (50 signed-in / 20 guest, decided by the
    caller). Single videos keep the original response shape plus
    ``type: "video"``.
    """
    playlist_limit = max(1, min(int(playlist_limit), 50))
    if is_playlist_url(url):
        args = _ytdlp_command() + [
            "--dump-single-json",
            "--flat-playlist",
            "--playlist-end", str(playlist_limit),
            "--no-warnings",
            "--skip-download",
            "--socket-timeout", "15",
            "--retries", "2",
            "--", url,
        ]
        info = await _run_json(args, timeout)
        return _shape_playlist(info, platform, playlist_limit)
    args = _ytdlp_command() + [
        "--dump-single-json",
        "--no-playlist",
        "--no-warnings",
        "--skip-download",
        "--socket-timeout", "15",
        "--retries", "2",
        "--", url,
    ]
    info = await _run_json(args, timeout)
    if info.get("entries"):
        return _shape_playlist(info, platform, playlist_limit)
    return _shape_metadata(info, platform)


def _entry_url(entry: dict[str, Any], platform: str) -> str | None:
    url = entry.get("webpage_url") or entry.get("url")
    if isinstance(url, str) and url.startswith(("http://", "https://")):
        return url
    video_id = entry.get("id")
    if platform == "youtube" and video_id:
        return f"https://www.youtube.com/watch?v={video_id}"
    return url if isinstance(url, str) and url else None


def _entry_thumbnail(entry: dict[str, Any]) -> str | None:
    if entry.get("thumbnail"):
        return entry["thumbnail"]
    thumbnails = entry.get("thumbnails") or []
    for thumb in reversed(thumbnails):  # last is usually the largest
        if isinstance(thumb, dict) and thumb.get("url"):
            return thumb["url"]
    return None


def _shape_entry(entry: dict[str, Any], platform: str) -> dict[str, Any] | None:
    url = _entry_url(entry, platform)
    if not url:
        return None
    duration = entry.get("duration")
    return {
        "title": entry.get("title") or "Untitled",
        "url": url,
        "duration_seconds": int(duration) if duration else None,
        "thumbnail": _entry_thumbnail(entry),
        "uploader": entry.get("uploader") or entry.get("channel"),
    }


def _shape_playlist(
    info: dict[str, Any], platform: str, limit: int
) -> dict[str, Any]:
    items = []
    for entry in info.get("entries") or []:
        if not isinstance(entry, dict):
            continue
        shaped = _shape_entry(entry, platform)
        if shaped is not None:
            items.append(shaped)
        if len(items) >= limit:
            break
    return {
        "type": "playlist",
        "platform": platform,
        "title": info.get("title") or "Playlist",
        "uploader": info.get("uploader") or info.get("channel"),
        "count": len(items),
        "items": items,
    }


async def search(query: str, limit: int, timeout: int) -> dict[str, Any]:
    """YouTube search via yt-dlp's ytsearch extractor (flat, no download).

    The query rides inside a single ``ytsearchN:<query>`` argument after
    ``--``, so it can never be parsed as a flag or a shell command.
    """
    limit = max(1, min(int(limit), 20))
    args = _ytdlp_command() + [
        "--dump-single-json",
        "--flat-playlist",
        "--playlist-end", str(limit),
        "--no-warnings",
        "--skip-download",
        "--socket-timeout", "15",
        "--retries", "2",
        "--", f"ytsearch{limit}:{query}",
    ]
    info = await _run_json(args, timeout)
    items = []
    for entry in info.get("entries") or []:
        if not isinstance(entry, dict):
            continue
        shaped = _shape_entry(entry, "youtube")
        if shaped is not None:
            items.append(shaped)
        if len(items) >= limit:
            break
    return {"query": query, "count": len(items), "items": items}


def _shape_metadata(info: dict[str, Any], platform: str) -> dict[str, Any]:
    duration = info.get("duration")
    formats = info.get("formats") or []

    # Video: best format per height, preferring mp4 and formats that already
    # include audio (smaller merge work, faster delivery).
    by_height: dict[int, dict[str, Any]] = {}
    best_audio_size: int | None = None
    for fmt in formats:
        vcodec = fmt.get("vcodec") or "none"
        acodec = fmt.get("acodec") or "none"
        size = fmt.get("filesize") or fmt.get("filesize_approx")
        if vcodec == "none" and acodec != "none":
            if size and (best_audio_size is None or size > best_audio_size):
                best_audio_size = int(size)
            continue
        height = fmt.get("height")
        if vcodec == "none" or not height:
            continue
        candidate = {
            "format_id": str(fmt.get("format_id")),
            "kind": "video",
            "label": _video_label(int(height)),
            "height": int(height),
            "width": fmt.get("width"),
            "fps": fmt.get("fps"),
            "ext": fmt.get("ext") or "mp4",
            "filesize": int(size) if size else None,
            "has_audio": acodec != "none",
            "_score": (1 if fmt.get("ext") == "mp4" else 0)
            + (1 if acodec != "none" else 0)
            + (fmt.get("tbr") or 0) / 100000,
        }
        current = by_height.get(int(height))
        if current is None or candidate["_score"] > current["_score"]:
            by_height[int(height)] = candidate

    video_formats = sorted(by_height.values(), key=lambda f: -f["height"])
    for fmt in video_formats:
        fmt.pop("_score", None)
        # Estimate merged size when the chosen stream has no audio track.
        if not fmt["has_audio"] and fmt["filesize"] and best_audio_size:
            fmt["filesize"] += best_audio_size
        fmt["recommended"] = fmt["height"] == 1080 or (
            not any(f["height"] == 1080 for f in video_formats)
            and fmt is video_formats[len(video_formats) // 2]
        ) if video_formats else False

    # Audio: MP3 conversions are produced server-side with ffmpeg; sizes are
    # estimated from duration so the UI can show them before downloading.
    def mp3_size(kbps: int) -> int | None:
        return int(duration * kbps * 1000 / 8) if duration else None

    audio_formats = [
        {
            "format_id": AUDIO_MP3_320, "kind": "audio", "label": "MP3 · 320 kbps",
            "ext": "mp3", "bitrate_kbps": 320, "filesize": mp3_size(320),
            "recommended": True,
        },
        {
            "format_id": AUDIO_MP3_128, "kind": "audio", "label": "MP3 · 128 kbps",
            "ext": "mp3", "bitrate_kbps": 128, "filesize": mp3_size(128),
            "recommended": False,
        },
        {
            "format_id": AUDIO_M4A, "kind": "audio", "label": "M4A · Original audio",
            "ext": "m4a", "bitrate_kbps": None, "filesize": best_audio_size,
            "recommended": False,
        },
    ]

    return {
        "type": "video",
        "platform": platform,
        "title": info.get("title") or "Untitled",
        "uploader": info.get("uploader") or info.get("channel"),
        "duration_seconds": duration,
        "thumbnail": info.get("thumbnail"),
        "webpage_url": info.get("webpage_url"),
        "video_formats": video_formats,
        "audio_formats": audio_formats,
    }


def _video_label(height: int) -> str:
    return {
        2160: "4K Ultra HD", 1440: "2K QHD", 1080: "Full HD",
        720: "HD", 480: "SD", 360: "Low data", 240: "Very low data",
    }.get(height, f"{height}p")


async def download(
    url: str,
    format_id: str,
    kind: str,
    output_dir: Path,
    timeout: int,
    max_bytes: int,
    on_progress: Callable[[float], Awaitable[None]] | None = None,
) -> Path:
    """Download (and if needed convert/merge) into output_dir; return file."""
    output_dir.mkdir(parents=True, exist_ok=True)
    template = str(output_dir / "media.%(ext)s")
    args = _ytdlp_command() + [
        "--no-playlist",
        "--no-warnings",
        "--newline",
        "--socket-timeout", "20",
        "--retries", "3",
        "--max-filesize", str(max_bytes),
        "-o", template,
    ]
    if kind == "audio":
        if format_id == AUDIO_M4A:
            args += ["-f", "bestaudio[ext=m4a]/bestaudio"]
        else:
            quality = "320" if format_id == AUDIO_MP3_320 else "128"
            args += [
                "-f", "bestaudio/best",
                "--extract-audio", "--audio-format", "mp3",
                "--audio-quality", f"{quality}K",
            ]
    else:
        # Merge the chosen video stream with the best audio; fall back to a
        # combined format. Output is mp4 for maximum phone compatibility.
        args += [
            "-f", f"{format_id}+bestaudio/{format_id}/best",
            "--merge-output-format", "mp4",
        ]
    args += ["--", url]

    process = await asyncio.create_subprocess_exec(
        *args,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.STDOUT,
        start_new_session=True,
    )
    tail: list[str] = []
    try:
        assert process.stdout is not None
        async with asyncio.timeout(timeout):
            async for raw_line in process.stdout:
                line = raw_line.decode(errors="replace").strip()
                if line:
                    tail.append(line)
                    tail = tail[-20:]
                match = _PROGRESS_RE.search(line)
                if match and on_progress is not None:
                    await on_progress(min(99.0, float(match.group(1))))
        await process.wait()
    except TimeoutError:
        await _reap(process)
        raise ResolveError("Download timed out.") from None
    except asyncio.CancelledError:
        await _reap(process)
        raise

    if process.returncode != 0:
        raise ResolveError("Download failed. The content may be unavailable.")
    files = [p for p in output_dir.iterdir() if p.is_file() and not p.name.endswith(".part")]
    if not files:
        raise ResolveError("Download produced no file.")
    result = max(files, key=lambda p: p.stat().st_size)
    if result.stat().st_size > max_bytes:
        result.unlink(missing_ok=True)
        raise ResolveError("File exceeds the maximum allowed size.")
    return result
