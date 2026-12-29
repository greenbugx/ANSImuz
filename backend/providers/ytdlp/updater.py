from __future__ import annotations

import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile
from pathlib import Path
from typing import Any, Callable

PYPI_YTDLP_JSON_URL = "https://pypi.org/pypi/yt-dlp/json"
CHECK_INTERVAL_SECS = 86400


def _parse_version(version: str) -> tuple[int, ...]:
    parts: list[int] = []
    for piece in version.strip().split("."):
        digits = "".join(ch for ch in piece if ch.isdigit())
        parts.append(int(digits) if digits else 0)
    return tuple(parts)


def _atomic_write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f".{path.name}.tmp")
    tmp.write_text(text, encoding="utf-8")
    os.replace(tmp, path)


def _default_fetch_json(url: str) -> dict[str, Any]:
    req = urllib.request.Request(
        url,
        headers={"User-Agent": "ANSImuz-Updater/1.0", "Accept": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _default_download_bytes(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "ANSImuz-Updater/1.0"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read()


def _select_wheel(data: dict[str, Any], version: str) -> dict[str, Any]:
    releases = data.get("releases") or {}
    candidates = releases.get(version) or data.get("urls") or []
    wheels = [
        item
        for item in candidates
        if item.get("packagetype") == "bdist_wheel" and str(item.get("filename", "")).endswith(".whl")
    ]
    if not wheels:
        raise ValueError(f"No wheel found in PyPI metadata for yt-dlp {version}")

    chosen = next(
        (w for w in wheels if str(w.get("filename", "")).endswith("py3-none-any.whl")),
        wheels[0],
    )
    sha256 = str((chosen.get("digests") or {}).get("sha256") or "").strip().lower()
    if len(sha256) != 64 or any(c not in "0123456789abcdef" for c in sha256):
        raise ValueError(f"PyPI metadata missing valid SHA-256 digest for {chosen.get('filename')}")

    url = chosen.get("url")
    if not url:
        raise ValueError(f"PyPI metadata missing wheel URL for {chosen.get('filename')}")

    return {
        "version": version,
        "filename": chosen["filename"],
        "url": url,
        "sha256": sha256,
    }


def fetch_latest_release(
    *,
    metadata_url: str = PYPI_YTDLP_JSON_URL,
    fetcher: Callable[[str], dict[str, Any]] | None = None,
) -> dict[str, Any]:
    data = (fetcher or _default_fetch_json)(metadata_url)
    info = data.get("info") or {}
    version = str(info.get("version") or "").strip()
    if not version:
        raise ValueError("PyPI metadata missing latest version")
    return _select_wheel(data, version)


def _read_pointer(path: Path) -> str | None:
    try:
        raw = path.read_text(encoding="utf-8").strip()
        return raw or None
    except OSError:
        return None


def _should_skip_throttled_check(overlay_dir: Path, now_secs: int) -> bool:
    last_raw = _read_pointer(overlay_dir / "last_check")
    if last_raw is None:
        return False
    try:
        last_secs = int(last_raw)
    except ValueError:
        return False
    return (now_secs - last_secs) < CHECK_INTERVAL_SECS


def _safe_extract_wheel(wheel_bytes: bytes, dest_dir: Path) -> None:
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest_root = dest_dir.resolve()
    with zipfile.ZipFile(io.BytesIO(wheel_bytes)) as zf:
        for member in zf.infolist():
            target = (dest_root / member.filename).resolve()
            if target != dest_root and dest_root not in target.parents:
                raise ValueError(f"Unsafe wheel path outside overlay root: {member.filename}")
        zf.extractall(dest_root)


def _verify_extracted_overlay(unpacked_dir: Path, data_dir: str | Path | None = None) -> None:
    if not (unpacked_dir / "yt_dlp" / "__init__.py").is_file():
        raise RuntimeError("Extracted wheel is missing yt_dlp package")

    env = os.environ.copy()
    env["ANSIMUZ_OVERLAY_TEST_DIR"] = str(unpacked_dir)

    exe = Path(sys.executable)
    if exe.stem.lower().startswith("python"):
        backend_dir = Path(__file__).resolve().parents[2]
        code = (
            "import sys; "
            "sys.path[:0] = [sys.argv[1], sys.argv[2]]; "
            "import bridge; "
            "res = bridge.self_test(sys.argv[3] or None); "
            "assert res.get('solver_output') == 'abc123_ok'"
        )
        cmd = [sys.executable, "-c", code, str(unpacked_dir), str(backend_dir), str(data_dir or "")]
    else:
        cmd = [sys.executable, "--self-test"]

    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=30, env=env, check=False)
    if proc.returncode != 0:
        detail = (proc.stderr or proc.stdout).strip()
        raise RuntimeError(f"Overlay self-test failed: {detail or proc.returncode}")


def check_for_update(
    current_version: str,
    overlay_dir: str | Path,
    *,
    force: bool = False,
    now_secs: int | None = None,
    fetcher: Callable[[str], dict[str, Any]] | None = None,
) -> dict[str, Any]:
    root = Path(overlay_dir)
    now = int(time.time()) if now_secs is None else now_secs

    if not force and _should_skip_throttled_check(root, now):
        return {
            "checked": False,
            "update_available": False,
            "current_version": current_version,
            "latest_version": None,
            "wheel_url": None,
            "sha256": None,
        }

    release = fetch_latest_release(fetcher=fetcher)
    _atomic_write_text(root / "last_check", str(now))

    active_overlay = _read_pointer(root / "current")
    effective_current = current_version
    if active_overlay and _parse_version(active_overlay) > _parse_version(effective_current):
        effective_current = active_overlay
    update_available = _parse_version(release["version"]) > _parse_version(effective_current)

    return {
        "checked": True,
        "update_available": update_available,
        "current_version": effective_current,
        "latest_version": release["version"],
        "wheel_url": release["url"],
        "sha256": release["sha256"],
    }


def install_overlay_update(
    overlay_dir: str | Path,
    current_version: str,
    *,
    data_dir: str | Path | None = None,
    fetcher: Callable[[str], dict[str, Any]] | None = None,
    downloader: Callable[[str], bytes] | None = None,
    verify_fn: Callable[[Path], None] | None = None,
) -> dict[str, Any]:
    root = Path(overlay_dir)
    root.mkdir(parents=True, exist_ok=True)

    check = check_for_update(current_version, root, force=True, fetcher=fetcher)
    latest = check["latest_version"]
    if not latest:
        raise ValueError("Failed to determine latest yt-dlp version")

    active = _read_pointer(root / "current")
    if not check["update_available"] and active == latest:
        return {
            "updated": False,
            "version": latest,
            "current_version": check["current_version"],
            "restart_required": False,
            "message": f"yt-dlp {latest} is already up to date",
        }

    if not check["update_available"]:
        return {
            "updated": False,
            "version": check["current_version"],
            "current_version": check["current_version"],
            "restart_required": False,
            "message": f"yt-dlp {check['current_version']} is already up to date",
        }

    wheel_bytes = (downloader or _default_download_bytes)(check["wheel_url"])
    actual_sha = hashlib.sha256(wheel_bytes).hexdigest().lower()
    if actual_sha != check["sha256"]:
        raise ValueError(
            f"SHA-256 verification failed for yt-dlp {latest}: expected {check['sha256']}, got {actual_sha}"
        )

    staging = root / f".staging-{latest}-{os.getpid()}"
    unpacked = staging / "unpacked"
    target = root / latest
    try:
        shutil.rmtree(staging, ignore_errors=True)
        _safe_extract_wheel(wheel_bytes, unpacked)

        if verify_fn is not None:
            verify_fn(unpacked)
        else:
            _verify_extracted_overlay(unpacked, data_dir=data_dir)

        if target.exists():
            backup = root / f".replace-{latest}-{os.getpid()}"
            shutil.rmtree(backup, ignore_errors=True)
            os.replace(target, backup)
            os.replace(unpacked, target)
            shutil.rmtree(backup, ignore_errors=True)
        else:
            os.replace(unpacked, target)
    finally:
        shutil.rmtree(staging, ignore_errors=True)

    previous = active or "__bundled__"
    _atomic_write_text(root / "previous", previous)
    _atomic_write_text(root / "pending", latest)
    _atomic_write_text(root / "current", latest)

    # Keep the last-known-good previous version while pruning older unused overlays
    keep = {latest, previous}
    for child in root.iterdir():
        if child.is_dir() and not child.name.startswith(".") and child.name not in keep:
            shutil.rmtree(child, ignore_errors=True)

    return {
        "updated": True,
        "version": latest,
        "previous_version": previous,
        "restart_required": True,
        "message": f"Updated yt-dlp to {latest}. Restart ANSImuz to apply",
    }


def rollback_overlay(overlay_dir: str | Path) -> str:
    root = Path(overlay_dir)
    current_path = root / "current"
    previous = _read_pointer(root / "previous")
    pending_path = root / "pending"

    if pending_path.exists():
        pending_path.unlink(missing_ok=True)

    if previous and previous != "__bundled__" and (root / previous).is_dir():
        _atomic_write_text(current_path, previous)
        return previous

    current_path.unlink(missing_ok=True)
    return "bundled"


def verify_active_overlay_on_startup(
    overlay_dir: str | Path,
    *,
    data_dir: str | Path | None = None,
    verify_fn: Callable[[Path], None] | None = None,
) -> dict[str, Any]:
    root = Path(overlay_dir)
    active = _read_pointer(root / "current")
    if not active:
        return {"overlay": None, "rolled_back": False, "restored": None}

    active_dir = root / active
    if not active_dir.is_dir():
        restored = rollback_overlay(root)
        return {"overlay": active, "rolled_back": True, "restored": restored}

    try:
        if verify_fn is not None:
            verify_fn(active_dir)
        else:
            _verify_extracted_overlay(active_dir, data_dir=data_dir)
        (root / "pending").unlink(missing_ok=True)
        return {"overlay": active, "rolled_back": False, "restored": None}
    except Exception:
        restored = rollback_overlay(root)
        return {"overlay": active, "rolled_back": True, "restored": restored}

