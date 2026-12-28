# Local yt-dlp downloader. Separate streams are merged by Android FFmpegKit.
import glob
import json
import os
import re
import threading
import time
import yt_dlp


def _write_status(path, text):
    try:
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
    except Exception:
        pass


_NETWORK_ERRORS = (
    "No address associated with hostname", "Temporary failure in name resolution",
    "Network is unreachable", "Connection reset", "Connection aborted",
    "Connection refused", "timed out", "TransportError",
    # YouTube ara sıra 403 verir; her denemede adresler yeniden alınır.
    "HTTP Error 403",
)


class BotBlocked(BaseException):
    """BaseException: alttaki yedek denemelerin 'except Exception' blokları yakalamasın."""


_cancelled = threading.Event()


class Cancelled(BaseException):
    """Yedek denemeler yakalamasın diye BaseException."""


def cancel():
    _cancelled.set()


def reset_cancel():
    _cancelled.clear()


def _check_cancel():
    if _cancelled.is_set():
        raise Cancelled()


def _download_one(url, output_dir, template, fmt, hook):
    """Ağ kısa süreli koparsa bekleyip yeniden dener; diğer hataları hemen iletir."""
    status_path = os.path.join(output_dir, ".yt_download_status")
    for attempt, delay in enumerate((5, 15, 30, None), 1):
        _check_cancel()
        _write_status(status_path, "CONNECTING|0|0")
        try:
            return _download_once(url, output_dir, template, fmt, hook)
        except Exception as error:
            if "not a bot" in str(error):
                raise BotBlocked("YouTube bağlantını geçici olarak engelledi (bot kontrolü). Birkaç saat sonra tekrar dene.")
            if delay is None or not any(text in str(error) for text in _NETWORK_ERRORS):
                raise
            _write_status(status_path, "RETRY|%d|0" % attempt)
            _cancelled.wait(min(delay, 3) if "HTTP Error 403" in str(error) else delay)


def _download_once(url, output_dir, template, fmt, hook):
    options = {
        "format": fmt,
        "outtmpl": os.path.join(output_dir, template),
        "noplaylist": True,
        "overwrites": False,
        "restrictfilenames": False,
        "quiet": True,
        "no_warnings": True,
        "progress_hooks": [hook],
        "socket_timeout": 30,
        "retries": 3,
        "fragment_retries": 3,
        # HLS/DASH parçalarını aynı anda indir.
        "concurrent_fragment_downloads": 4,
    }
    with yt_dlp.YoutubeDL(options) as ydl:
        info = ydl.extract_info(url, download=True)
        candidates = []
        for item in info.get("requested_downloads") or []:
            candidates.extend([item.get("filepath"), item.get("filename")])
        candidates.extend([info.get("filepath"), info.get("_filename"), ydl.prepare_filename(info)])
    for path in candidates:
        if path and os.path.isfile(path):
            return path
    # Some extractors change the final extension after download.
    stem = os.path.splitext(os.path.join(output_dir, template.replace("%(ext)s", "")))[0]
    matches = glob.glob(stem + "*")
    if matches:
        return matches[0]
    raise RuntimeError("İndirilen medya dosyası bulunamadı.")


def download(url, output_dir, quality="720p", output_format="mp4"):
    os.makedirs(output_dir, exist_ok=True)
    status_path = os.path.join(output_dir, ".yt_download_status")
    match = re.search(r"(\d+)", str(quality))
    height = int(match.group(1)) if match else 2160
    if str(quality).lower() in ("best", "en iyi"):
        height = 4320

    def hook(data):
        _check_cancel()
        state = data.get("status", "")
        if state == "downloading":
            total = data.get("total_bytes") or data.get("total_bytes_estimate") or 0
            done = data.get("downloaded_bytes") or 0
            percent = (done * 100.0 / total) if total else 0
            speed = data.get("speed") or 0
            _write_status(status_path, "DOWNLOADING|%.1f|%.0f" % (percent, speed))
        elif state == "finished":
            _write_status(status_path, "PROCESSING|100|0")

    _write_status(status_path, "STARTING|0|0")
    try:
        # MP3 needs only the audio stream; Android converts it with FFmpegKit.
        if str(output_format).lower() == "mp3":
            try:
                audio = _download_one(url, output_dir, "%(title)s.%(ext)s", "bestaudio/best", hook)
            except Exception:
                audio = _download_one(url, output_dir, "%(title)s_hls.%(ext)s",
                                      "bestaudio[protocol^=m3u8]/best[protocol^=m3u8]", hook)
            result = {"mode": "mp3", "audio": audio, "title": os.path.splitext(os.path.basename(audio))[0]}
        else:
            # Uygulamada JavaScript motoru yok. tv / web istemcileri onsuz çalışmadığı için
            # yalnızca yt-dlp'nin varsayılan (JS gerektirmeyen) istemcisi kullanılır.
            attempts = []
            result = None
            try:
                video_format = "bestvideo[height<=%d]/bestvideo" % height
                if height <= 1080:
                    video_format = "bestvideo[height<=%d][vcodec^=avc1]/" % height + video_format
                video = _download_one(
                    url, output_dir, "%(title)s_video.%(ext)s",
                    video_format, hook
                )
                audio = _download_one(
                    url, output_dir, "%(title)s_audio.%(ext)s",
                    "bestaudio[ext=m4a]/bestaudio/best", hook
                )
                result = {
                    "mode": "merge", "video": video, "audio": audio,
                    "title": os.path.splitext(os.path.basename(video))[0].removesuffix("_video")
                }
            except Exception as split_error:
                attempts.append("ayrı akış: %s" % split_error)
            if result is None:
                try:
                    # Ayrı akış olmazsa tek parça ses+video akışı.
                    single = _download_one(
                        url, output_dir, "%(title)s.%(ext)s",
                        "best[height<=%d][vcodec!=none][acodec!=none]/best[vcodec!=none][acodec!=none]" % height,
                        hook
                    )
                    result = {"mode": "single", "path": single,
                              "title": os.path.splitext(os.path.basename(single))[0]}
                except Exception as progressive_error:
                    attempts.append("birleşik: %s" % progressive_error)
            if result is None:
                # Son çare: aynı istemcinin HLS (parçalı) akışları.
                try:
                    video = _download_one(
                        url, output_dir, "%(title)s_hls_video.%(ext)s",
                        "bestvideo[protocol^=m3u8][height<=%d]/best[protocol^=m3u8][height<=%d]" % (height, height), hook
                    )
                    audio = _download_one(
                        url, output_dir, "%(title)s_hls_audio.%(ext)s",
                        "bestaudio[protocol^=m3u8]/best[protocol^=m3u8]", hook
                    )
                    result = {
                        "mode": "merge", "video": video, "audio": audio,
                        "title": os.path.splitext(os.path.basename(video))[0].removesuffix("_hls_video")
                    }
                except Exception as hls_error:
                    attempts.append("HLS: %s" % hls_error)
            if result is None:
                # Ayrıntılı hata playlist'teki tek bir videonun neden atlandığını gösterir.
                raise RuntimeError("YouTube kullanılabilir bir akış vermedi. " + " | ".join(attempts))
        _write_status(status_path, "COMPLETE|100|0")
        return json.dumps(result, ensure_ascii=False)
    except Cancelled:
        _write_status(status_path, "ERROR|0|0")
        raise RuntimeError("İndirme durduruldu.")
    except BotBlocked as blocked:
        _write_status(status_path, "ERROR|0|0")
        raise RuntimeError(str(blocked))
    except Exception:
        _write_status(status_path, "ERROR|0|0")
        raise



def playlist_info(url):
    """List publicly available playlist entries before the user chooses a start point."""
    opts = {"extract_flat": "in_playlist", "skip_download": True, "quiet": True,
            "no_warnings": True, "ignoreerrors": True, "socket_timeout": 30}
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=False)
    entries = []
    for entry in (info or {}).get("entries") or []:
        if not entry:
            continue
        vid = entry.get("id")
        title = entry.get("title") or (vid or "Video")
        video_url = entry.get("url") or entry.get("webpage_url")
        if not video_url or not str(video_url).startswith(("http://", "https://")):
            if not vid:
                continue
            video_url = "https://www.youtube.com/watch?v=" + vid
        entries.append({"id": vid or "", "title": title, "url": video_url})
    return json.dumps({"title": (info or {}).get("title") or "YouTube Playlist", "entries": entries}, ensure_ascii=False)
