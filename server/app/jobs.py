"""Download job manager: bounded worker pool, dedupe, admission control.

Scale design (the "100k users must not crash us" requirement):
- Only N downloads run at once (semaphore); the rest wait in a bounded queue.
- When the queue is full, new jobs are rejected fast with 503 + Retry-After
  (admission control) instead of piling up until the process dies.
- Identical (url + format) requests dedupe onto one job/file.
- Finished files auto-expire so disk cannot fill up.

State is in-process for the single-instance free-hosting start. For multiple
instances, move the registry to Redis/Postgres and files to object storage
(R2/S3) + CDN signed URLs — the API shape stays the same.
"""
from __future__ import annotations

import asyncio
import shutil
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path

from . import ytdlp_service
from .config import Settings
from .security import sha256_hex


class QueueFull(RuntimeError):
    pass


@dataclass
class Job:
    id: str
    dedupe_key: str
    url: str
    platform: str
    format_id: str
    kind: str
    owner_key: str  # first creator; kept for logging/debug, never exposed
    owner_keys: set[str] = field(default_factory=set)  # all actors allowed to poll
    status: str = "queued"  # queued|processing|ready|failed|expired
    progress: float = 0.0
    error: str | None = None
    file_path: Path | None = None
    file_size: int | None = None
    filename: str | None = None
    created_at: float = field(default_factory=time.time)
    finished_at: float | None = None
    waiters: int = 1  # how many requests deduped onto this job


class JobManager:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.jobs: dict[str, Job] = {}
        self._by_dedupe: dict[str, str] = {}
        self._semaphore = asyncio.Semaphore(settings.max_concurrent_downloads)
        self._tasks: set[asyncio.Task] = set()
        self._cleanup_task: asyncio.Task | None = None

    # -- lifecycle ---------------------------------------------------------
    def start(self) -> None:
        if self._cleanup_task is None:
            self._cleanup_task = asyncio.create_task(self._cleanup_loop())

    async def stop(self) -> None:
        # Cancel AND await: returning while job tasks still run lets them
        # outlive the event loop, leaking subprocess transports
        # ("Event loop is closed" from BaseSubprocessTransport.__del__).
        tasks = list(self._tasks)
        if self._cleanup_task:
            tasks.append(self._cleanup_task)
            self._cleanup_task = None
        for task in tasks:
            task.cancel()
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)

    # -- creation ----------------------------------------------------------
    def create(
        self, url: str, platform: str, format_id: str, kind: str, owner_key: str
    ) -> Job:
        dedupe_key = sha256_hex(f"{url}|{format_id}|{kind}")
        existing_id = self._by_dedupe.get(dedupe_key)
        if existing_id:
            existing = self.jobs.get(existing_id)
            if existing and existing.status in ("queued", "processing", "ready"):
                existing.waiters += 1
                existing.owner_keys.add(owner_key)
                return existing

        active = sum(1 for j in self.jobs.values() if j.status in ("queued", "processing"))
        if active >= self.settings.max_queued_jobs + self.settings.max_concurrent_downloads:
            raise QueueFull("Server is busy. Please retry shortly.")

        job = Job(
            id=uuid.uuid4().hex,
            dedupe_key=dedupe_key,
            url=url,
            platform=platform,
            format_id=format_id,
            kind=kind,
            owner_key=owner_key,
            owner_keys={owner_key},
        )
        self.jobs[job.id] = job
        self._by_dedupe[dedupe_key] = job.id
        task = asyncio.create_task(self._run(job))
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)
        return job

    def get(self, job_id: str) -> Job | None:
        return self.jobs.get(job_id)

    def queue_position(self, job: Job) -> int:
        if job.status != "queued":
            return 0
        queued = sorted(
            (j for j in self.jobs.values() if j.status == "queued"),
            key=lambda j: j.created_at,
        )
        for index, candidate in enumerate(queued, start=1):
            if candidate.id == job.id:
                return index
        return 0

    # -- worker ------------------------------------------------------------
    async def _run(self, job: Job) -> None:
        async with self._semaphore:
            job.status = "processing"
            output_dir = Path(self.settings.download_dir) / job.id

            async def on_progress(percent: float) -> None:
                job.progress = percent

            try:
                file_path = await ytdlp_service.download(
                    url=job.url,
                    format_id=job.format_id,
                    kind=job.kind,
                    output_dir=output_dir,
                    timeout=self.settings.download_timeout,
                    max_bytes=self.settings.max_download_bytes,
                    on_progress=on_progress,
                )
                job.file_path = file_path
                job.file_size = file_path.stat().st_size
                job.filename = f"linkora-{job.id[:8]}{file_path.suffix}"
                job.progress = 100.0
                job.status = "ready"
            except asyncio.CancelledError:
                job.status = "failed"
                job.error = "Download cancelled."
                shutil.rmtree(output_dir, ignore_errors=True)
                self._by_dedupe.pop(job.dedupe_key, None)
                raise
            except Exception as exc:  # worker must never crash the process
                job.status = "failed"
                # Only curated ResolveError messages reach clients; anything
                # else (paths, tracebacks, library internals) stays server-side.
                job.error = (
                    str(exc)[:300]
                    if isinstance(exc, ytdlp_service.ResolveError)
                    else "Download failed. Please try again."
                )
                shutil.rmtree(output_dir, ignore_errors=True)
                self._by_dedupe.pop(job.dedupe_key, None)
            finally:
                job.finished_at = time.time()

    # -- expiry ------------------------------------------------------------
    async def _cleanup_loop(self) -> None:
        while True:
            await asyncio.sleep(60)
            now = time.time()
            for job in list(self.jobs.values()):
                finished = job.finished_at or job.created_at
                if job.status in ("ready", "failed") and now - finished > self.settings.job_file_ttl:
                    shutil.rmtree(Path(self.settings.download_dir) / job.id, ignore_errors=True)
                    job.status = "expired"
                    job.file_path = None
                    self._by_dedupe.pop(job.dedupe_key, None)
                if now - job.created_at > self.settings.job_file_ttl * 4:
                    self.jobs.pop(job.id, None)
