# Local yt-dlp downloader with format fallback.
import os
import re
import yt_dlp

def _write_status(path, text):
    try:
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
    except Exception:
        pass

def download(url, output_dir, quality="720p"):
    os.makedirs(output_dir, exist_ok=True)
    status_path = os.path.join(output_dir, ".yt_download_status")
    match = re.search(r"(\d+)", str(quality))
    height = int(match.group(1)) if match else 2160
    if str(quality).lower() in ("best", "en iyi"):
        height = 4320

    def hook(data):
        state = data.get("status", "")
        if state == "downloading":
            total = data.get("total_bytes") or data.get("total_bytes_estimate") or 0
            done = data.get("downloaded_bytes") or 0
            percent = (done * 100.0 / total) if total else 0
            speed = data.get("speed") or 0
            _write_status(status_path, "DOWNLOADING|%.1f|%.0f" % (percent, speed))
        elif state == "finished":
            _write_status(status_path, "PROCESSING|100|0")

    options = {
        # Prefer a progressive format at the requested resolution, then fall back
        # to any combined audio/video format. Do not require MP4: YouTube may only
        # expose WebM or another container for a particular video.
        "format": "best[height<=%d]/best" % height,
        "format_sort": ["res:%d" % height],
        "outtmpl": os.path.join(output_dir, "%(title).160B [%(id)s].%(ext)s"),
        "noplaylist": True,
        "restrictfilenames": True,
        "quiet": True,
        "no_warnings": True,
        "progress_hooks": [hook],
        "socket_timeout": 30,
        "retries": 3,
        "fragment_retries": 3,
    }
    _write_status(status_path, "STARTING|0|0")
    try:
        with yt_dlp.YoutubeDL(options) as ydl:
            info = ydl.extract_info(url, download=True)
            path = ydl.prepare_filename(info)
        if not os.path.isfile(path):
            base = os.path.splitext(path)[0]
            candidates = [base + ext for ext in (".mp4", ".webm", ".mkv", ".m4a")]
            path = next((p for p in candidates if os.path.isfile(p)), path)
        if not os.path.isfile(path):
            raise RuntimeError("İndirilen dosya bulunamadı.")
        _write_status(status_path, "COMPLETE|100|0")
        return path
    except Exception as exc:
        _write_status(status_path, "ERROR|0|0")
        raise RuntimeError(str(exc))
