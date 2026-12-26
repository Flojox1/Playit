import platform
import yt_dlp

def status():
    return "Hazır · yt-dlp " + yt_dlp.version.__version__ + " · Python " + platform.python_version()
