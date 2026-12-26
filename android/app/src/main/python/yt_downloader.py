# Local yt-dlp downloader. Separate streams are merged by Android FFmpegKit.
import glob
import json
import os
import re
import yt_dlp


def _write_status(path, text):
    try:
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
    except Exception:
        pass


def _download_one(url, output_dir, template, fmt, hook, extractor_args=None):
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
        **({"extractor_args": extractor_args} if extractor_args else {}),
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
    stamp = str(int(__import__("time").time() * 1000))
    try:
        # MP3 needs only the audio stream; Android converts it with FFmpegKit.
        if str(output_format).lower() == "mp3":
            audio = _download_one(
                url, output_dir, "%(title)s.%(ext)s",
                "bestaudio/best", hook
            )
            result = {"mode": "mp3", "audio": audio, "title": os.path.splitext(os.path.basename(audio))[0]}
        else:
            # YouTube bazı oturumlarda standart web/android istemcilerine format vermiyor.
            # TV istemcisi PO Token istemeden kullanılabilen bir alternatif sunabilir;
            # web_embedded ise yalnızca gömülmesine izin verilen videolarda çalışır.
            attempts = []
            profiles = [
                ("tv", {"youtube": {"player_client": ["tv"]}}),
                ("web_embedded", {"youtube": {"player_client": ["web_embedded"]}}),
                ("default", None),
                ("web_safari", {"youtube": {"player_client": ["web_safari"]}}),
            ]
            result = None
            for profile_name, extractor_args in profiles:
                suffix = "" if profile_name == "default" else "_" + profile_name
                try:
                    # Önce tek parça ses+video akışı.
                    single = _download_one(
                        url, output_dir, "%(title)s" + suffix + ".%(ext)s",
                        "best[height<=%d][vcodec!=none][acodec!=none]/best[vcodec!=none][acodec!=none]" % height,
                        hook, extractor_args
                    )
                    result = {"mode": "single", "path": single,
                              "title": os.path.splitext(os.path.basename(single))[0].removesuffix(suffix)}
                    break
                except Exception as progressive_error:
                    attempts.append("%s birleşik: %s" % (profile_name, progressive_error))
                try:
                    video = _download_one(
                        url, output_dir, "%(title)s" + suffix + "_video.%(ext)s",
                        "bestvideo[height<=%d]/bestvideo" % height, hook, extractor_args
                    )
                    audio = _download_one(
                        url, output_dir, "%(title)s" + suffix + "_audio.%(ext)s",
                        "bestaudio/best", hook, extractor_args
                    )
                    result = {
                        "mode": "merge", "video": video, "audio": audio,
                        "title": os.path.splitext(os.path.basename(video))[0].removesuffix(suffix + "_video")
                    }
                    break
                except Exception as split_error:
                    attempts.append("%s ayrı akış: %s" % (profile_name, split_error))
                # Safari istemcisi bazı videolarda yalnızca HLS döndürür.
                if profile_name == "web_safari":
                    try:
                        hls = _download_one(
                            url, output_dir, "%(title)s" + suffix + "_hls.%(ext)s",
                            "best[protocol^=m3u8][vcodec!=none]/best[protocol^=m3u8]", hook, extractor_args
                        )
                        result = {"mode": "single", "path": hls,
                                  "title": os.path.splitext(os.path.basename(hls))[0].removesuffix(suffix + "_hls")}
                        break
                    except Exception as hls_error:
                        attempts.append("%s HLS: %s" % (profile_name, hls_error))
            if result is None:
                # Ayrıntılı hata playlist'teki tek bir videonun neden atlandığını gösterir.
                raise RuntimeError("YouTube kullanılabilir bir akış vermedi. " + " | ".join(attempts[-9:]))
        _write_status(status_path, "COMPLETE|100|0")
        return json.dumps(result, ensure_ascii=False)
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
