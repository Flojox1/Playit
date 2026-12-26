# Local yt-dlp downloader with progressive-format fallback.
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

    # Only select formats that contain BOTH video and audio. Prefer the
    # requested height, then any combined format. Do not force MP4 or a
    # format_sort order: some videos expose only WebM or unusual format IDs.
    # The final /best is yt-dlp's normal combined-file fallback.
    options = {
        "format": (
            "best[height<=%d][vcodec!=none][acodec!=none]/"
            "best[vcodec!=none][acodec!=none]/best"
        ) % height,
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
        message = str(exc)
        if "Requested format is not available" in message:
            message += (
                "\nBu video için YouTube şu anda indirilebilir birleşik "
                "ses+video formatı sunmadı. Ayrı akışları birleştirmek için "
                "cihazda FFmpeg desteği gerekir."
            )
        raise RuntimeError(message)
