"""Two-level metadata cache, single-flight deduplication, and 429 cooldown.

Design rules:
- Pure Python stdlib only (no pickle, no database, no Android-hardcoded paths).
- Atomic disk writes via temporary file in the same directory + ``os.replace``.
- Versioned JSON schema; corrupt or mismatched files are deleted and treated as
  cache misses without crashing.
- Recursive sanitizer strips sensitive/volatile keys (e.g. ``feedbackTokens``,
  cookies, headers, signed stream URLs) before persisting to disk.
- Bounded in-memory LRU and bounded on-disk byte size / entry count.
- Per-key single-flight deduplication ensures concurrent misses for the same
  key perform at most one provider request without holding any global lock
  across network I/O.
- Centralized monotonic rate-limit cooldown (HTTP 429 / "Too Many Requests")
  honors ``Retry-After`` when present, serves cached/stale metadata during
  cooldown, and resumes automatically once the deadline expires.
"""

from __future__ import annotations

import hashlib
import json
import os
import random
import re
import tempfile
import threading
import time
from collections import OrderedDict
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Iterator

CACHE_SCHEMA_VERSION = 1

# Centralized, configurable TTLs (seconds).
TTL_SEARCH_SECONDS = 5 * 60         # 5 minutes (memory only)
TTL_HOME_SECONDS = 45 * 60          # 45 minutes (persisted to disk)
TTL_EXPLORE_SECONDS = 60 * 60       # 60 minutes (persisted to disk)
TTL_ARTIST_SECONDS = 12 * 60 * 60   # 12 hours (memory only)
TTL_RELEASES_SECONDS = 12 * 60 * 60 # 12 hours (memory only)
TTL_ALBUM_SECONDS = 24 * 60 * 60    # 24 hours (memory only)
TTL_PLAYLIST_SECONDS = 10 * 60      # 10 minutes (memory only)

# Stale-while-revalidate grace windows (seconds).
MAX_STALE_WINDOW_SECONDS = 7 * 24 * 60 * 60  # 7 days

# Bounds to protect low-end Android devices.
DEFAULT_MAX_MEMORY_ENTRIES = 80
DEFAULT_MAX_DISK_BYTES = 4 * 1024 * 1024   # 4 MiB (Home/Explore only)
DEFAULT_MAX_DISK_ENTRIES = 32
MAX_SINGLE_ENTRY_BYTES = 2 * 1024 * 1024   # 2 MiB
MAX_CACHED_PLAYLIST_TRACKS = 5000
DEFAULT_MAX_METADATA_CONCURRENCY = 3

# Monotonic HTTP 429 cooldown bounds (seconds).
DEFAULT_COOLDOWN_SECONDS = 30.0
MIN_COOLDOWN_SECONDS = 10.0
MAX_COOLDOWN_SECONDS = 600.0

# Keys that must never be persisted in the metadata cache.
_SENSITIVE_KEY_LOWER = frozenset({
    "feedbacktokens",
    "feedbacktoken",
    "cookie",
    "cookies",
    "authorization",
    "headers",
    "signature",
    "sig",
    "sapisid",
    "token",
    "tokens",
    "access_token",
    "refresh_token",
    "signedurl",
    "signed_url",
    "streamurl",
    "stream_url",
})

_RETRY_AFTER_RE = re.compile(r"retry[-_\s]?after[:\s]+(\d+(?:\.\d+)?)", re.IGNORECASE)


def sanitize_for_cache(value: Any) -> Any:
    """Recursively strips sensitive or volatile keys before caching."""
    if isinstance(value, dict):
        cleaned: dict[str, Any] = {}
        for k, v in value.items():
            key_str = str(k)
            if key_str.lower() in _SENSITIVE_KEY_LOWER:
                continue
            cleaned[key_str] = sanitize_for_cache(v)
        return cleaned
    if isinstance(value, list):
        return [sanitize_for_cache(item) for item in value]
    if isinstance(value, tuple):
        return [sanitize_for_cache(item) for item in value]
    if isinstance(value, (str, int, float, bool)) or value is None:
        return value
    return str(value)


def _extract_retry_after_seconds(exc: BaseException) -> float | None:
    response = getattr(exc, "response", None)
    if response is not None:
        headers = getattr(response, "headers", None)
        if isinstance(headers, dict):
            for k, v in headers.items():
                if str(k).lower() == "retry-after":
                    try:
                        val = float(str(v).strip())
                        if val > 0:
                            return max(MIN_COOLDOWN_SECONDS, min(MAX_COOLDOWN_SECONDS, val))
                    except ValueError:
                        pass
    msg = str(exc)
    match = _RETRY_AFTER_RE.search(msg)
    if match:
        try:
            val = float(match.group(1))
            if val > 0:
                return max(MIN_COOLDOWN_SECONDS, min(MAX_COOLDOWN_SECONDS, val))
        except ValueError:
            pass
    return None


def is_rate_limit_exception(exc: BaseException) -> bool:
    """Detects HTTP 429 / 'Too Many Requests' metadata provider errors."""
    if type(exc).__name__ == "RateLimitError":
        return True
    response = getattr(exc, "response", None)
    if response is not None and getattr(response, "status_code", None) == 429:
        return True
    msg = str(exc).lower()
    return "429" in msg or "too many requests" in msg or "rate limit" in msg


class RateLimitCooldown:
    """Monotonic cooldown tracker with exponential backoff for 429/403/bot checks."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._lock = threading.Lock()
        self._clock = clock
        self._cooldown_until: float = 0.0
        self._trigger_count: int = 0
        self._streak: int = 0

    def trigger(self, retry_after_seconds: float | None = None) -> float:
        with self._lock:
            self._streak += 1
            if retry_after_seconds is not None:
                duration = max(MIN_COOLDOWN_SECONDS, min(MAX_COOLDOWN_SECONDS, float(retry_after_seconds)))
            else:
                base = min(MAX_COOLDOWN_SECONDS, DEFAULT_COOLDOWN_SECONDS * (2 ** min(self._streak - 1, 5)))
                jitter = random.uniform(0.9, 1.1)
                duration = max(MIN_COOLDOWN_SECONDS, min(MAX_COOLDOWN_SECONDS, base * jitter))
            now = self._clock()
            deadline = now + duration
            if deadline > self._cooldown_until:
                self._cooldown_until = deadline
            self._trigger_count += 1
            return self._cooldown_until - now

    def record_success(self) -> None:
        with self._lock:
            self._streak = 0

    def remaining_seconds(self) -> float:
        with self._lock:
            rem = self._cooldown_until - self._clock()
            return rem if rem > 0 else 0.0

    def is_active(self) -> bool:
        return self.remaining_seconds() > 0.0

    def reset(self) -> None:
        with self._lock:
            self._cooldown_until = 0.0
            self._streak = 0

    def stats(self) -> dict[str, Any]:
        with self._lock:
            rem = max(0.0, self._cooldown_until - self._clock())
            return {
                "active": rem > 0.0,
                "remainingSeconds": round(rem, 2),
                "triggerCount": self._trigger_count,
                "streak": self._streak,
            }


@dataclass(frozen=True)
class CacheResult:
    data: dict[str, Any]
    cache_status: str  # "FRESH" | "STALE" | "MISS" | "COOLDOWN_STALE"
    fetched_at_epoch: int
    is_stale: bool
    cooldown_remaining_s: float = 0.0


@dataclass
class _CacheEntry:
    key: str
    data: dict[str, Any]
    fetched_at_epoch: float
    ttl_seconds: float
    stale_ttl_seconds: float
    last_access_epoch: float
    size_bytes: int


class _SingleFlightCall:
    def __init__(self) -> None:
        self.event = threading.Event()
        self.waiters = 1
        self.result: CacheResult | None = None
        self.error: BaseException | None = None


class MetadataCache:
    """Thread-safe two-level (memory LRU + atomic JSON disk) metadata cache."""

    def __init__(
        self,
        max_memory_entries: int = DEFAULT_MAX_MEMORY_ENTRIES,
        max_disk_bytes: int = DEFAULT_MAX_DISK_BYTES,
        max_disk_entries: int = DEFAULT_MAX_DISK_ENTRIES,
        wall_clock: Callable[[], float] = time.time,
        mono_clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.Lock()
        self._flight_lock = threading.Lock()
        self._max_memory_entries = max(1, max_memory_entries)
        self._max_disk_bytes = max(4096, max_disk_bytes)
        self._max_disk_entries = max(1, max_disk_entries)
        self._wall_clock = wall_clock
        self._mono_clock = mono_clock
        self._disk_dir: Path | None = None
        self._memory: OrderedDict[str, _CacheEntry] = OrderedDict()
        self._inflight: dict[str, _SingleFlightCall] = {}
        self._metadata_semaphore = threading.BoundedSemaphore(DEFAULT_MAX_METADATA_CONCURRENCY)
        self.cooldown = RateLimitCooldown(clock=mono_clock)

        # Lightweight counters for tests / diagnostics.
        self._hits_fresh = 0
        self._hits_stale = 0
        self._misses = 0
        self._singleflight_joined = 0
        self._corrupt_recovered = 0
        self._cooldown_serves = 0
        self._transport_retries = 0
        self._requests_by_endpoint: dict[str, int] = {}

    @contextmanager
    def metadata_slot(self, endpoint: str) -> Iterator[None]:
        """Bounds concurrent outbound metadata calls and counts requests by endpoint."""
        self._metadata_semaphore.acquire()
        try:
            self.record_request(endpoint)
            yield
        finally:
            self._metadata_semaphore.release()

    def record_request(self, endpoint: str) -> None:
        with self._lock:
            self._requests_by_endpoint[endpoint] = self._requests_by_endpoint.get(endpoint, 0) + 1

    def record_transport_retry(self) -> None:
        with self._lock:
            self._transport_retries += 1

    def configure_disk_dir(self, directory: str | Path | None) -> None:
        with self._lock:
            if directory is None:
                self._disk_dir = None
                return
            path = Path(directory)
            path.mkdir(parents=True, exist_ok=True)
            self._disk_dir = path

    def clear(self) -> None:
        with self._lock:
            self._memory.clear()
            disk_dir = self._disk_dir
            if disk_dir is not None and disk_dir.is_dir():
                for child in disk_dir.iterdir():
                    if child.is_file() and (child.suffix == ".json" or child.suffix == ".tmp"):
                        try:
                            child.unlink(missing_ok=True)
                        except OSError:
                            pass
        self.cooldown.reset()

    def stats(self) -> dict[str, Any]:
        with self._lock:
            disk_bytes = 0
            disk_files = 0
            if self._disk_dir is not None and self._disk_dir.is_dir():
                for child in self._disk_dir.iterdir():
                    if child.is_file() and child.suffix == ".json":
                        try:
                            disk_bytes += child.stat().st_size
                            disk_files += 1
                        except OSError:
                            pass
            return {
                "memoryEntries": len(self._memory),
                "diskEntries": disk_files,
                "diskBytes": disk_bytes,
                "hitsFresh": self._hits_fresh,
                "hitsStale": self._hits_stale,
                "misses": self._misses,
                "singleFlightJoined": self._singleflight_joined,
                "corruptRecovered": self._corrupt_recovered,
                "cooldownServes": self._cooldown_serves,
                "transportRetries": self._transport_retries,
                "requestsByEndpoint": dict(self._requests_by_endpoint),
                "inflightKeys": len(self._inflight),
                "cooldown": self.cooldown.stats(),
            }

    def _entry_path(self, key: str) -> Path | None:
        disk_dir = self._disk_dir
        if disk_dir is None:
            return None
        digest = hashlib.sha256(key.encode("utf-8")).hexdigest()[:32]
        return disk_dir / f"v{CACHE_SCHEMA_VERSION}_{digest}.json"

    def _read_entry(self, key: str) -> _CacheEntry | None:
        now = self._wall_clock()
        with self._lock:
            mem = self._memory.get(key)
            if mem is not None:
                mem.last_access_epoch = now
                self._memory.move_to_end(key)
                return mem
            path = self._entry_path(key)

        if path is None or not path.is_file():
            return None

        try:
            raw_text = path.read_text(encoding="utf-8")
            envelope = json.loads(raw_text)
            if not isinstance(envelope, dict):
                raise ValueError("Envelope is not a dict")
            if envelope.get("schemaVersion") != CACHE_SCHEMA_VERSION:
                raise ValueError("Schema version mismatch")
            if envelope.get("key") != key:
                raise ValueError("Cache key mismatch")
            fetched_at = float(envelope["fetchedAt"])
            ttl_s = float(envelope["ttlSeconds"])
            stale_ttl_s = float(envelope.get("staleTtlSeconds", max(ttl_s * 4.0, ttl_s)))
            data = envelope["data"]
            if not isinstance(data, dict):
                raise ValueError("Cache data is not a dict")
            entry = _CacheEntry(
                key=key,
                data=data,
                fetched_at_epoch=fetched_at,
                ttl_seconds=ttl_s,
                stale_ttl_seconds=stale_ttl_s,
                last_access_epoch=now,
                size_bytes=len(raw_text.encode("utf-8")),
            )
            with self._lock:
                self._put_memory_locked(entry)
            return entry
        except Exception:
            try:
                path.unlink(missing_ok=True)
            except OSError:
                pass
            with self._lock:
                self._corrupt_recovered += 1
            return None

    def _put_memory_locked(self, entry: _CacheEntry) -> None:
        self._memory[entry.key] = entry
        self._memory.move_to_end(entry.key)
        while len(self._memory) > self._max_memory_entries:
            self._memory.popitem(last=False)

    def _write_entry(
        self,
        key: str,
        data: dict[str, Any],
        ttl_seconds: float,
        stale_ttl_seconds: float | None = None,
        persist_to_disk: bool = True,
    ) -> _CacheEntry:
        now = self._wall_clock()
        sanitized = sanitize_for_cache(data)
        stale_s = (
            stale_ttl_seconds
            if stale_ttl_seconds is not None
            else min(MAX_STALE_WINDOW_SECONDS, max(ttl_seconds * 4.0, ttl_seconds))
        )
        envelope = {
            "schemaVersion": CACHE_SCHEMA_VERSION,
            "key": key,
            "fetchedAt": now,
            "ttlSeconds": ttl_seconds,
            "staleTtlSeconds": stale_s,
            "data": sanitized,
        }
        payload_text = json.dumps(envelope, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
        payload_bytes = len(payload_text.encode("utf-8"))

        entry = _CacheEntry(
            key=key,
            data=sanitized,
            fetched_at_epoch=now,
            ttl_seconds=ttl_seconds,
            stale_ttl_seconds=stale_s,
            last_access_epoch=now,
            size_bytes=payload_bytes,
        )

        with self._lock:
            self._put_memory_locked(entry)
            path = self._entry_path(key) if persist_to_disk else None
            disk_dir = self._disk_dir if persist_to_disk else None

        if path is not None and disk_dir is not None and payload_bytes <= MAX_SINGLE_ENTRY_BYTES:
            tmp_path: Path | None = None
            try:
                fd, tmp_name = tempfile.mkstemp(prefix=".ansimuz_cache_", suffix=".tmp", dir=str(disk_dir))
                tmp_path = Path(tmp_name)
                with os.fdopen(fd, "w", encoding="utf-8") as fh:
                    fh.write(payload_text)
                    fh.flush()
                    os.fsync(fh.fileno())
                os.replace(str(tmp_path), str(path))
                self._evict_disk_if_needed()
            except OSError:
                if tmp_path is not None:
                    try:
                        tmp_path.unlink(missing_ok=True)
                    except OSError:
                        pass
        return entry

    def _evict_disk_if_needed(self) -> None:
        with self._lock:
            disk_dir = self._disk_dir
        if disk_dir is None or not disk_dir.is_dir():
            return
        files: list[tuple[float, int, Path]] = []
        total_bytes = 0
        for child in disk_dir.iterdir():
            if not child.is_file() or child.suffix != ".json":
                continue
            try:
                st = child.stat()
                files.append((st.st_mtime, st.st_size, child))
                total_bytes += st.st_size
            except OSError:
                continue
        if total_bytes <= self._max_disk_bytes and len(files) <= self._max_disk_entries:
            return
        files.sort(key=lambda item: item[0])  # Oldest first
        remaining = len(files)
        for _, size, path in files:
            if total_bytes <= self._max_disk_bytes and remaining <= self._max_disk_entries:
                break
            try:
                path.unlink(missing_ok=True)
                total_bytes -= size
                remaining -= 1
            except OSError:
                continue

    def get_or_fetch(
        self,
        key: str,
        ttl_seconds: float,
        fetcher: Callable[[], dict[str, Any]],
        *,
        force_refresh: bool = False,
        stale_ttl_seconds: float | None = None,
        allow_stale_on_error: bool = True,
        persist_to_disk: bool = True,
    ) -> CacheResult:
        """Returns cached metadata (fresh or stale) or performs a single-flight fetch."""
        entry = self._read_entry(key)
        now = self._wall_clock()
        stale_entry: _CacheEntry | None = None

        if entry is not None:
            age = max(0.0, now - entry.fetched_at_epoch)
            if not force_refresh and age <= entry.ttl_seconds:
                with self._lock:
                    self._hits_fresh += 1
                return CacheResult(
                    data=entry.data,
                    cache_status="FRESH",
                    fetched_at_epoch=int(entry.fetched_at_epoch),
                    is_stale=False,
                )
            if age <= entry.stale_ttl_seconds:
                stale_entry = entry

        # During HTTP 429 cooldown, serve stale cache if available; otherwise fail fast.
        cooldown_rem = self.cooldown.remaining_seconds()
        if cooldown_rem > 0.0:
            if stale_entry is not None:
                with self._lock:
                    self._cooldown_serves += 1
                return CacheResult(
                    data=stale_entry.data,
                    cache_status="COOLDOWN_STALE",
                    fetched_at_epoch=int(stale_entry.fetched_at_epoch),
                    is_stale=True,
                    cooldown_remaining_s=round(cooldown_rem, 2),
                )
            from exceptions import RateLimitError

            raise RateLimitError(
                f"YouTube Music metadata rate limit cooldown active ({int(cooldown_rem)}s remaining)."
            )

        # Single-flight deduplication per key (never holds cache lock during network I/O).
        is_owner = False
        with self._flight_lock:
            flight = self._inflight.get(key)
            if flight is None:
                flight = _SingleFlightCall()
                self._inflight[key] = flight
                is_owner = True
            else:
                flight.waiters += 1
                with self._lock:
                    self._singleflight_joined += 1

        if not is_owner:
            flight.event.wait()
            if flight.error is not None:
                raise flight.error
            assert flight.result is not None
            return flight.result

        try:
            with self._lock:
                self._misses += 1
            raw_data = fetcher()
            written = self._write_entry(
                key=key,
                data=raw_data,
                ttl_seconds=ttl_seconds,
                stale_ttl_seconds=stale_ttl_seconds,
                persist_to_disk=persist_to_disk,
            )
            result = CacheResult(
                data=written.data,
                cache_status="MISS",
                fetched_at_epoch=int(written.fetched_at_epoch),
                is_stale=False,
            )
            flight.result = result
            return result
        except BaseException as exc:
            if is_rate_limit_exception(exc):
                retry_after = _extract_retry_after_seconds(exc)
                rem = self.cooldown.trigger(retry_after_seconds=retry_after)
                if stale_entry is not None and allow_stale_on_error:
                    with self._lock:
                        self._cooldown_serves += 1
                    result = CacheResult(
                        data=stale_entry.data,
                        cache_status="COOLDOWN_STALE",
                        fetched_at_epoch=int(stale_entry.fetched_at_epoch),
                        is_stale=True,
                        cooldown_remaining_s=round(rem, 2),
                    )
                    flight.result = result
                    return result
            elif stale_entry is not None and allow_stale_on_error:
                with self._lock:
                    self._hits_stale += 1
                result = CacheResult(
                    data=stale_entry.data,
                    cache_status="STALE",
                    fetched_at_epoch=int(stale_entry.fetched_at_epoch),
                    is_stale=True,
                )
                flight.result = result
                return result
            flight.error = exc
            raise
        finally:
            with self._flight_lock:
                self._inflight.pop(key, None)
            flight.event.set()


# Shared process-level metadata cache instance used by catalog.py.
metadata_cache = MetadataCache()
