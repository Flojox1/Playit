package com.flojox.ykstakip;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.app.NotificationManager;
import android.content.SharedPreferences;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.content.ClipData;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.widget.FrameLayout;
import android.os.Environment;
import android.content.ContentValues;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import com.chaquo.python.Python;
import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.ReturnCode;
import com.chaquo.python.android.AndroidPlatform;

public class MainActivity extends Activity {
    static boolean visible;
    private static boolean askedOverlay;
    private static MainActivity instance;
    private WebView web;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> uploadCallback;
    private static final int VIDEO_PICK_REQUEST = 2026;
    private final ExecutorService ytExecutor = Executors.newSingleThreadExecutor();
    private volatile String ytState = "idle";
    private volatile String ytMessage = "";
    private volatile boolean ytStop = false;
    private volatile int ytDone = 0, ytFailed = 0, ytTotal = 0;
    private static final int MAX_PARALLEL = 10;
    private final AtomicReferenceArray<File> ytSlots = new AtomicReferenceArray<>(MAX_PARALLEL);

    /** Bildirimdeki düğmelerin sonucunu sayfaya işletir. */
    static void deliver() {
        final MainActivity a = instance;
        if (a != null && a.web != null) a.web.post(() -> a.web.evaluateJavascript("window.applyNative&&applyNative()", null));
    }

    @Override
    protected void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    /** Sistem çubukları sayfanın temasıyla aynı görünsün. */
    private void bars(boolean light) {
        ((View) web.getParent()).setBackgroundColor(light ? Color.rgb(241, 241, 243) : Color.BLACK);
        if (Build.VERSION.SDK_INT >= 30) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(light ? mask : 0, mask);
        }
    }

    private boolean canPromote() {
        return Build.VERSION.SDK_INT >= 36 && getSystemService(NotificationManager.class).canPostPromotedNotifications();
    }

    @Override
    protected void onStart() { super.onStart(); visible = true; TimerService.refresh(); deliver();
        if (Lock.wanted(this)) LockService.start(this);
        if (web != null) web.post(() -> web.evaluateJavascript("window.nativeResume&&nativeResume()", null));
    }

    @Override
    protected void onStop() { visible = false; TimerService.refresh(); super.onStop(); }

    /** Sayacın diğer uygulamaların üstünde görünmesi için izin ister (açılış başına bir kez). */
    private void askOverlay() {
        if (askedOverlay || Settings.canDrawOverlays(this)) return;
        askedOverlay = true;
        Toast.makeText(this, "Sayacı ekranın üstünde görmek için YKS Takip'e izin ver", Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ignored) { }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        instance = this;
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(10, 10, 13));
        web = new WebView(this);
        root.addView(web);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (uploadCallback != null) uploadCallback.onReceiveValue(null);
                uploadCallback = callback;
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                // WebView'daki farklı dosya alanları (video, görsel, .mht/.html sonuç dosyası)
                // aynı chooser üzerinden açılabilsin. Dosya türü HTML input tarafından filtrelenir.
                pick.setType("*/*");
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(Intent.createChooser(pick, "Dosya seç"), VIDEO_PICK_REQUEST); return true; }
                catch (RuntimeException ex) { uploadCallback = null; callback.onReceiveValue(null); return false; }
            }

            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) { callback.onCustomViewHidden(); return; }
                customView = view;
                customViewCallback = callback;
                ((FrameLayout) web.getParent()).addView(view, new FrameLayout.LayoutParams(-1, -1));
                web.setVisibility(View.GONE);
                if (Build.VERSION.SDK_INT >= 30 && getWindow().getInsetsController() != null)
                    getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
            }

            @Override public void onHideCustomView() {
                if (customView == null) return;
                ((FrameLayout) web.getParent()).removeView(customView);
                customView = null;
                web.setVisibility(View.VISIBLE);
                if (customViewCallback != null) customViewCallback.onCustomViewHidden();
                customViewCallback = null;
                if (Build.VERSION.SDK_INT >= 30 && getWindow().getInsetsController() != null)
                    getWindow().getInsetsController().show(WindowInsets.Type.systemBars());
            }
        });
        // Video arşivi dosyalarını WebView'a güvenli bir uygulama-içi HTTPS adresinden sun.
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return interceptArchiveRequest(request.getUrl(), request.getRequestHeaders());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return interceptArchiveRequest(Uri.parse(url), null);
            }
        });
        // Yalnızca uygulamanın içindeki sayfa yüklenir.
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    }

    private WebResourceResponse interceptArchiveRequest(Uri uri, Map<String, String> requestHeaders) {
        if (uri == null || !"appassets.androidplatform.net".equals(uri.getHost()) || !uri.getPath().startsWith("/archive/")) return null;
        try {
            String relative = URLDecoder.decode(uri.getEncodedPath().substring("/archive/".length()), "UTF-8");
            File root = videoArchiveRoot().getCanonicalFile();
            File file = new File(root, relative).getCanonicalFile();
            if (!file.getPath().startsWith(root.getPath() + File.separator) || !file.isFile()) return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", new HashMap<>(), null);
            long length = file.length();
            long start = 0, end = length - 1;
            int status = 200;
            String reason = "OK";
            String range = null;
            if (requestHeaders != null) for (Map.Entry<String, String> entry : requestHeaders.entrySet())
                if ("range".equalsIgnoreCase(entry.getKey())) { range = entry.getValue(); break; }
            if (range != null && range.startsWith("bytes=")) {
                String[] bounds = range.substring(6).split("-", 2);
                start = Long.parseLong(bounds[0]);
                if (bounds.length > 1 && !bounds[1].isEmpty()) end = Math.min(end, Long.parseLong(bounds[1]));
                if (start > end || start >= length) return new WebResourceResponse("video/mp4", null, 416, "Range Not Satisfiable", new HashMap<>(), null);
                status = 206; reason = "Partial Content";
            }
            FileInputStream input = new FileInputStream(file);
            // WebView, Range başlığına göre akışı kendisi ileri sarar. Burada ayrıca atlarsak
            // iki kez atlanır (video donar / başa döner). Bu yüzden dosya baştan verilir.
            long count = end + 1;
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Cache-Control", "no-store");
            headers.put("Access-Control-Allow-Origin", "*");
            if (status == 206) headers.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
            String name = file.getName().toLowerCase();
            String mime = name.endsWith(".mp4") || name.endsWith(".m4v") ? "video/mp4" :
                    name.endsWith(".webm") ? "video/webm" : name.endsWith(".mov") ? "video/quicktime" :
                    name.endsWith(".mp3") ? "audio/mpeg" : name.endsWith(".mkv") ? "video/x-matroska" : "application/octet-stream";
            return new WebResourceResponse(mime, null, status, reason, headers, new FilterInputStream(input) {
                private long remaining = count;
                @Override public int available() throws IOException { return (int)Math.min(super.available(), remaining); }
                @Override public long skip(long n) throws IOException { long s = super.skip(Math.min(n, remaining)); remaining -= s; return s; }
                @Override public int read() throws IOException { if (remaining <= 0) return -1; int value = super.read(); if (value != -1) remaining--; return value; }
                @Override public int read(byte[] buffer, int offset, int size) throws IOException {
                    if (remaining <= 0) return -1;
                    int n = super.read(buffer, offset, (int)Math.min(size, remaining));
                    if (n > 0) remaining -= n;
                    return n;
                }
            });
        } catch (Exception ex) {
            return new WebResourceResponse("text/plain", "UTF-8", 500, "Archive Error", new HashMap<>(), null);
        }
    }

    private void showUnlockDialog() {
        if (isFinishing() || !Lock.hasPassword(this)) {
            Toast.makeText(this, "Önce engelleme şifresi belirle.", Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Engelleme şifresi");
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);
        new AlertDialog.Builder(this)
            .setTitle("Kilidi kapat")
            .setMessage("Erken kapatmak için şifreni gir.")
            .setView(input)
            .setNegativeButton("Vazgeç", (d, w) -> {})
            .setPositiveButton("Kilidi kapat", (d, w) -> {
                if (Lock.verifyPassword(this, input.getText().toString())) {
                    Lock.unlockAll(this);
                    stopService(new Intent(this, LockService.class));
                    deliver();
                    Toast.makeText(this, "Engelleme kapatıldı.", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "Şifre yanlış. Engelleme devam ediyor.", Toast.LENGTH_LONG).show();
                }
            }).show();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == VIDEO_PICK_REQUEST) {
            if (uploadCallback != null) {
                Uri[] chosen = null;
                if (result == RESULT_OK && data != null) {
                    if (data.getClipData() != null) {
                        ClipData clip = data.getClipData(); chosen = new Uri[clip.getItemCount()];
                        for (int i = 0; i < clip.getItemCount(); i++) chosen[i] = clip.getItemAt(i).getUri();
                    } else if (data.getData() != null) chosen = new Uri[]{data.getData()};
                }
                uploadCallback.onReceiveValue(chosen); uploadCallback = null;
            }
            return;
        }
    }

    private static String ffQuote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private File runFfmpeg(String command, File output) throws IOException {
        com.arthenica.ffmpegkit.FFmpegSession session = FFmpegKit.execute(command);
        if (!ReturnCode.isSuccess(session.getReturnCode()) || !output.isFile()) {
            String detail = session.getFailStackTrace();
            throw new IOException("FFmpeg işlemi başarısız: " + (detail == null ? session.getReturnCode() : detail));
        }
        return output;
    }

        private File videoArchiveRoot() {
        File base = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        if (base == null) base = new File(getFilesDir(), "movies");
        File root = new File(base, "YKS Takip");
        if (!root.exists()) root.mkdirs();
        return root;
    }

    private String cleanFolder(String folder) {
        String value = folder == null ? "Genel" : folder.trim();
        value = value.replaceAll("[\\\\/:*?\\\"<>|]", "_");
        if (value.isEmpty() || value.equals(".") || value.equals("..")) value = "Genel";
        return value.length() > 40 ? value.substring(0, 40) : value;
    }

    private File uniqueArchiveFile(File dir, String name) {
        String safe = name == null ? "Video" : name.replaceAll("[\\\\/:*?\\\"<>|]", "_").trim();
        if (safe.isEmpty()) safe = "Video";
        File target = new File(dir, safe);
        String ext = "";
        int dot = safe.lastIndexOf('.');
        if (dot > 0) { ext = safe.substring(dot); safe = safe.substring(0, dot); }
        int n = 2;
        while (target.exists()) target = new File(dir, safe + " (" + (n++) + ")" + ext);
        return target;
    }

    private synchronized File archiveDownloadedVideo(File source, String folder) throws IOException {
        if (source == null || !source.isFile()) throw new IOException("İndirilen video bulunamadı.");
        File dir = new File(videoArchiveRoot(), cleanFolder(folder));
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Arşiv klasörü oluşturulamadı.");
        File target = uniqueArchiveFile(dir, source.getName());
        try (FileInputStream in = new FileInputStream(source); java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
            byte[] buffer = new byte[1024 * 256]; int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            out.getFD().sync();
        } catch (Exception ex) { target.delete(); throw ex; }
        source.delete();
        return target;
    }

private class Bridge {
        private volatile String ytPlaylistState = "idle";
        private volatile String ytPlaylistJson = "";

        private File uniqueOutput(File dir, String title, String ext) {
            String base = title == null ? "Video" : title.replaceAll("[\\\\/:*?\\\"<>|]", "_").trim();
            if (base.isEmpty()) base = "Video";
            File f = new File(dir, base + ext);
            int n = 2;
            while (f.exists()) f = new File(dir, base + " (" + (n++) + ")" + ext);
            return f;
        }

        private File finishYtJob(org.json.JSONObject job, File output, String folder) throws Exception {
            String mode = job.getString("mode");
            String title = job.optString("title", "Video");
            File downloaded;
            if ("merge".equals(mode)) {
                File video = new File(job.getString("video"));
                File audio = new File(job.getString("audio"));
                downloaded = uniqueOutput(output, title, ".mp4");
                String inputs = "-y -i " + ffQuote(video.getAbsolutePath()) + " -i " + ffQuote(audio.getAbsolutePath()) +
                        " -map 0:v:0 -map 1:a:0 ";
                try {
                    // Önce yeniden kodlamadan birleştir (saniyeler sürer).
                    runFfmpeg(inputs + "-c copy -movflags +faststart " + ffQuote(downloaded.getAbsolutePath()), downloaded);
                } catch (Exception copyError) {
                if (ytStop) throw new IOException("İndirme durduruldu.");
                downloaded.delete();
                try {
                    String cmd = inputs + "-c:v libx264 -preset ultrafast -crf 23 -pix_fmt yuv420p -c:a aac -b:a 128k -movflags +faststart " + ffQuote(downloaded.getAbsolutePath());
                    runFfmpeg(cmd, downloaded);
                } catch (Exception h264Error) {
                    downloaded.delete();
                    String cmd = inputs + "-c:v mpeg4 -q:v 3 -c:a aac -b:a 128k -movflags +faststart " + ffQuote(downloaded.getAbsolutePath());
                    runFfmpeg(cmd, downloaded);
                }
                }
                video.delete(); audio.delete();
            } else if ("mp3".equals(mode)) {
                File audio = new File(job.getString("audio"));
                downloaded = uniqueOutput(output, title, ".mp3");
                String cmd = "-y -i " + ffQuote(audio.getAbsolutePath()) + " -vn -c:a libmp3lame -q:a 2 " + ffQuote(downloaded.getAbsolutePath());
                runFfmpeg(cmd, downloaded); audio.delete();
            } else downloaded = new File(job.getString("path"));
            return archiveDownloadedVideo(downloaded, folder);
        }

        @JavascriptInterface public boolean startYtDownload(String url, String quality, String format, String folder) {
            if (ytState.equals("running")) return false;
            ytState = "running"; ytMessage = "Telefonda indirme başlatılıyor…";
            ytDone = 0; ytFailed = 0; ytTotal = 1; resetStop();
            DownloadService.begin(MainActivity.this);
            ytExecutor.execute(() -> {
                File output = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS); if (output == null) output = getFilesDir();
                try {
                    if (!Python.isStarted()) Python.start(new AndroidPlatform(MainActivity.this));
                    String raw = Python.getInstance().getModule("yt_downloader").callAttr("download", url, output.getAbsolutePath(), quality, format).toString();
                    File downloaded = finishYtJob(new org.json.JSONObject(raw), output, folder);
                    ytMessage = "Arşive eklendi: " + cleanFolder(folder) + "/" + downloaded.getName(); ytDone = 1; ytState = "complete";
                } catch (Throwable e) { String m=e.getMessage(); ytMessage="Yerel indirme hatası: "+(m==null?e.getClass().getSimpleName():m); ytState="error"; }
                finally { DownloadService.end(); }
            });
            return true;
        }

        @JavascriptInterface public boolean prepareYtPlaylist(String url) {
            if (ytPlaylistState.equals("loading") || ytPlaylistState.equals("downloading")) return false;
            ytPlaylistState="loading"; ytPlaylistJson="";
            ytExecutor.execute(() -> {
                try {
                    if (!Python.isStarted()) Python.start(new AndroidPlatform(MainActivity.this));
                    ytPlaylistJson=Python.getInstance().getModule("yt_downloader").callAttr("playlist_info",url).toString();
                    org.json.JSONObject p=new org.json.JSONObject(ytPlaylistJson);
                    if (p.getJSONArray("entries").length()==0) throw new IOException("Bu bağlantıda listelenebilir video bulunamadı.");
                    ytPlaylistState="ready";
                } catch(Throwable e) { ytPlaylistJson=e.getMessage()==null?"Playlist okunamadı.":e.getMessage(); ytPlaylistState="error"; }
            });
            return true;
        }
        @JavascriptInterface public String ytPlaylistState(){return ytPlaylistState;}
        @JavascriptInterface public String ytPlaylistJson(){return ytPlaylistJson;}

        @JavascriptInterface public boolean startYtPlaylist(String quality,String format,int startIndex,String folder,int parallel) {
            if (!ytPlaylistState.equals("ready") || ytState.equals("running")) return false;
            final String data=ytPlaylistJson; ytState="running"; ytPlaylistState="downloading"; ytMessage="Playlist indiriliyor…";
            ytDone = 0; ytFailed = 0; ytTotal = 0; resetStop();
            DownloadService.begin(MainActivity.this);
            ytExecutor.execute(() -> {
                File base=getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                final File output = base==null ? getFilesDir() : base;
                // Sıra numarası -> hata satırı; işçiler hangi sırayla biterse bitsin liste sıralı kalır.
                final java.util.Map<Integer,String> failed = java.util.Collections.synchronizedMap(new java.util.TreeMap<>());
                final AtomicBoolean blocked = new AtomicBoolean(false);
                try {
                    if(!Python.isStarted()) Python.start(new AndroidPlatform(MainActivity.this));
                    final org.json.JSONArray entries=new org.json.JSONObject(data).getJSONArray("entries");
                    int first=Math.max(0,Math.min(startIndex,entries.length()-1));
                    ytTotal=entries.length()-first;
                    final AtomicInteger next = new AtomicInteger(first);
                    final int workers = Math.max(1, Math.min(parallel, MAX_PARALLEL));
                    ExecutorService pool = Executors.newFixedThreadPool(workers);
                    for(int w=0;w<workers;w++){
                        final int slot=w;
                        pool.execute(() -> downloadWorker(slot, entries, next, blocked, failed, output, quality, format, folder));
                    }
                    pool.shutdown();
                    pool.awaitTermination(7, TimeUnit.DAYS);
                    if(ytStop) {
                        ytMessage="İndirme durduruldu. "+ytDone+" video hazır. Yeniden başlatırsan inmiş olanlar atlanır.";
                    } else if(failed.isEmpty()) {
                        ytMessage="Playlist tamamlandı. "+ytDone+" video "+cleanFolder(folder)+" klasörüne eklendi.";
                    } else {
                        StringBuilder summary=new StringBuilder("Playlist bitti: ").append(ytDone).append(" başarılı, ").append(failed.size()).append(" başarısız. ");
                        if(blocked.get()) summary.append("\\nBot engeli yüzünden liste durduruldu. Birkaç saat sonra aynı videodan başlat; inmiş olanlar atlanır.");
                        int shown=0;
                        for(String line:new java.util.ArrayList<>(failed.values())) { if(shown++==5) break; summary.append("\\n").append(line); }
                        if(failed.size()>5) summary.append("\\n+").append(failed.size()-5).append(" video daha başarısız.");
                        ytMessage=summary.toString();
                    }
                    ytPlaylistState="complete"; ytState="complete";
                } catch(Throwable e){String m=e.getMessage();ytMessage="Playlist indirme hatası: "+(m==null?e.getClass().getSimpleName():m);ytPlaylistState="error";ytState="error";}
                finally { DownloadService.end(); }
            });
            return true;
        }

        @JavascriptInterface public void stopYtDownload() {
            if (!ytState.equals("running")) return;
            ytStop = true;
            ytMessage = "Durduruluyor…";
            if (Python.isStarted()) Python.getInstance().getModule("yt_downloader").callAttr("cancel");
            FFmpegKit.cancel();
        }

        private void resetStop() {
            ytStop = false;
            if (Python.isStarted()) Python.getInstance().getModule("yt_downloader").callAttr("reset_cancel");
        }

        /** Ortak sıradan video alıp indirir; sıra bitince veya bot engeli gelince durur. */
        private void downloadWorker(int slot, org.json.JSONArray entries, AtomicInteger next, AtomicBoolean blocked,
                java.util.Map<Integer,String> failed, File output, String quality, String format, String folder) {
            SharedPreferences saved = getSharedPreferences("indirilen", MODE_PRIVATE);
            boolean downloadedBefore = false;
            try {
                // İstekler aynı anda başlamasın.
                Thread.sleep(slot * 3000L);
                int i;
                while (!ytStop && !blocked.get() && (i = next.getAndIncrement()) < entries.length()) {
                    org.json.JSONObject entry=entries.getJSONObject(i);
                    String title=entry.optString("title","Video");
                    String key=cleanFolder(folder)+"|"+format+"|"+entry.optString("id",entry.getString("url"));
                    String old=saved.getString(key,null);
                    if (old!=null && new File(old).isFile()) { countResult(true); continue; }
                    if (downloadedBefore) Thread.sleep(10000);
                    if (ytStop || blocked.get()) break;
                    downloadedBefore = true;
                    File itemOutput = new File(output, ".playlist_" + i + "_" + System.currentTimeMillis());
                    try {
                        if (!itemOutput.mkdirs() && !itemOutput.isDirectory()) throw new IOException("Geçici indirme klasörü oluşturulamadı.");
                        ytSlots.set(slot, new File(itemOutput, ".yt_download_status"));
                        String raw=Python.getInstance().getModule("yt_downloader").callAttr("download",entry.getString("url"),itemOutput.getAbsolutePath(),quality,format).toString();
                        File downloaded=finishYtJob(new org.json.JSONObject(raw),itemOutput,folder);
                        saved.edit().putString(key, downloaded.getAbsolutePath()).apply();
                        countResult(true);
                    } catch(Throwable itemError) {
                        String m=itemError.getMessage()==null?"indirme hatası":itemError.getMessage();
                        // Kullanıcının durdurduğu video başarısız sayılmaz.
                        if (ytStop) break;
                        if (m.contains("bot kontrolü")) blocked.set(true);
                        failed.put(i, (i+1)+". "+title+" — "+m);
                        countResult(false);
                    } finally {
                        ytSlots.set(slot, null);
                        File[] leftovers=itemOutput.listFiles();
                        if(leftovers!=null) for(File leftover:leftovers) leftover.delete();
                        itemOutput.delete();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (org.json.JSONException e) {
                failed.put(-1, "Playlist listesi okunamadı: " + e.getMessage());
            }
        }

        private synchronized void countResult(boolean ok) { if (ok) ytDone++; else ytFailed++; }

                @JavascriptInterface public boolean createVideoFolder(String folder) {
            File dir = new File(videoArchiveRoot(), cleanFolder(folder));
            return dir.isDirectory() || dir.mkdirs();
        }

        @JavascriptInterface public String listVideoFolders() {
            org.json.JSONArray result = new org.json.JSONArray();
            try {
                File[] folders = videoArchiveRoot().listFiles();
                if (folders != null) for (File folder : folders) if (folder.isDirectory()) result.put(folder.getName());
            } catch (Exception ignored) { }
            return result.toString();
        }

        @JavascriptInterface public boolean moveArchivedVideo(String relative, String targetFolder) {
            try {
                File root = videoArchiveRoot().getCanonicalFile();
                File source = new File(root, relative).getCanonicalFile();
                if (!source.getPath().startsWith(root.getPath() + File.separator) || !source.isFile()) return false;
                File dir = new File(root, cleanFolder(targetFolder));
                if (!dir.exists() && !dir.mkdirs()) return false;
                File target = uniqueArchiveFile(dir, source.getName());
                if (source.renameTo(target)) return true;
                try (FileInputStream in = new FileInputStream(source); java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
                    byte[] buffer = new byte[1024 * 256]; int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    out.getFD().sync();
                } catch (Exception ex) { target.delete(); return false; }
                return source.delete();
            } catch (Exception ex) { return false; }
        }

        @JavascriptInterface public String listArchivedVideos() {
            org.json.JSONArray result = new org.json.JSONArray();
            try {
                File root = videoArchiveRoot();
                File[] folders = root.listFiles();
                if (folders == null) return result.toString();
                for (File folder : folders) {
                    if (!folder.isDirectory()) continue;
                    File[] files = folder.listFiles();
                    if (files == null) continue;
                    for (File file : files) {
                        if (!file.isFile()) continue;
                        String name = file.getName().toLowerCase();
                        if (!(name.endsWith(".mp4") || name.endsWith(".mkv") || name.endsWith(".webm") || name.endsWith(".mov") || name.endsWith(".m4v"))) continue;
                        org.json.JSONObject item = new org.json.JSONObject();
                        item.put("id", folder.getName() + "/" + file.getName());
                        item.put("name", file.getName());
                        item.put("folder", folder.getName());
                        item.put("size", file.length());
                        item.put("uri", "https://appassets.androidplatform.net/archive/" + Uri.encode(item.getString("id"), "/"));
                        result.put(item);
                    }
                }
            } catch (Exception ignored) { }
            return result.toString();
        }

        @JavascriptInterface public boolean deleteVideoFolder(String folder) {
            String name = cleanFolder(folder);
            if (name.equals("Genel") || ytState.equals("running")) return false;
            File dir = new File(videoArchiveRoot(), name);
            if (!dir.exists()) return true;
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) file.delete();
            return dir.delete();
        }

        @JavascriptInterface public boolean deleteArchivedVideo(String relative) {
            try {
                File root = videoArchiveRoot().getCanonicalFile();
                File file = new File(root, relative).getCanonicalFile();
                if (!file.getPath().startsWith(root.getPath() + File.separator) || !file.isFile()) return false;
                return file.delete();
            } catch (Exception ex) { return false; }
        }

@JavascriptInterface public String ytDownloadState() { return ytState; }
        @JavascriptInterface public String ytDownloadMessage() { return ytMessage; }
        @JavascriptInterface public String ytDownloadCounts() { return ytDone + "|" + ytFailed + "|" + ytTotal; }
        @JavascriptInterface public String ytDownloadProgress() {
            StringBuilder parallel = new StringBuilder();
            for (int slot = 0; slot < MAX_PARALLEL; slot++) {
                File f = ytSlots.get(slot);
                if (f == null) continue;
                String line = describeStatus(f);
                parallel.append('\n').append(slot + 1).append(". indirme: ").append(line == null ? "hazırlanıyor…" : line);
            }
            if (parallel.length() > 0) return parallel.toString();
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = getFilesDir();
            String line = ytState.equals("running") && ytTotal == 1 ? describeStatus(new File(dir, ".yt_download_status")) : null;
            return line == null ? ytMessage : line;
        }

        private String describeStatus(File f) {
            try {
                if (!f.isFile()) return null;
                byte[] data = new byte[(int)Math.min(f.length(), 512)];
                try (FileInputStream in = new FileInputStream(f)) { in.read(data); }
                String[] parts = new String(data, java.nio.charset.StandardCharsets.UTF_8).trim().split("\\|");
                if (parts.length >= 2 && "DOWNLOADING".equals(parts[0])) {
                    double speed = parts.length >= 3 ? Double.parseDouble(parts[2]) : 0;
                    return "Telefona indiriliyor… %" + parts[1] + (speed > 0 ? String.format(java.util.Locale.US, " · %.1f MB/sn", speed / 1048576) : "");
                }
                if ("PROCESSING".equals(parts[0])) return "Dosya hazırlanıyor…";
                if ("CONNECTING".equals(parts[0])) return "YouTube'a bağlanılıyor…";
                if (parts.length >= 2 && "RETRY".equals(parts[0])) return "Bağlantı sorunu, yeniden denenecek (" + parts[1] + "/3)…";
                return null;
            } catch (Exception ignored) { return null; }
        }
        @JavascriptInterface public String ytDlpStatus() {
            try {
                if (!Python.isStarted()) Python.start(new AndroidPlatform(MainActivity.this));
                return Python.getInstance().getModule("yt_probe").callAttr("status").toString();
            } catch (Throwable e) {
                String message = e.getMessage();
                return "Motor başlatılamadı: " + (message == null ? e.getClass().getSimpleName() : message);
            }
        }
        @JavascriptInterface public void run(double elapsed) {
            send((long) elapsed, true);
            // Yalnızca yeni başlatırken sor, uygulama açılırken değil.
            if (elapsed < 1000 && TimerService.bubbleWanted(MainActivity.this)) runOnUiThread(MainActivity.this::askOverlay);
        }
        @JavascriptInterface public String lockInfo() { return Lock.info(MainActivity.this); }
        @JavascriptInterface public boolean dailyStart(int minutes) {
            if (!Lock.hasPassword(MainActivity.this) || Lock.dailyOn(MainActivity.this) || minutes < 1 || minutes > 1439) return false;
            Lock.setDaily(MainActivity.this, true, minutes);
            LockService.start(MainActivity.this);
            return true;
        }
        @JavascriptInterface public boolean hasPassword() { return Lock.hasPassword(MainActivity.this); }
        @JavascriptInterface public boolean setPassword(String password) { return Lock.setPassword(MainActivity.this, password); }
        @JavascriptInterface public boolean changePassword(String current, String next) { return Lock.changePassword(MainActivity.this, current, next); }
        @JavascriptInterface public void requestUnlock() { runOnUiThread(MainActivity.this::showUnlockDialog); }

        @JavascriptInterface public void setBlocked(String json) { Lock.setBlocked(MainActivity.this, json); }
        @JavascriptInterface public boolean lock(double until) {
            boolean ok = Lock.set(MainActivity.this, (long) until);
            if (ok) LockService.start(MainActivity.this);
            return ok;
        }
        @JavascriptInterface public void unlock() {
            if (Lock.hasPassword(MainActivity.this) && Lock.anyOn(MainActivity.this)) return; // şifresiz kaldırılamaz
            Lock.clear(MainActivity.this);
            if (!Lock.wanted(MainActivity.this)) stopService(new Intent(MainActivity.this, LockService.class));
        }
        @JavascriptInterface public void setGoal(int minutes) {
            if (minutes == 0 && Lock.hasPassword(MainActivity.this) && Lock.goal(MainActivity.this) > 0) return;
            Lock.setGoal(MainActivity.this, minutes);
            if (Lock.wanted(MainActivity.this)) LockService.start(MainActivity.this);
            else stopService(new Intent(MainActivity.this, LockService.class));
        }
        @JavascriptInterface public void progress(double saved, double from, double acc) {
            Lock.progress(MainActivity.this, (long) saved, (long) from, (long) acc);
        }
        @JavascriptInterface public void askUsage() { open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
        @JavascriptInterface public void askDraw() {
            open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        }
        @JavascriptInterface public void appInfo() {
            open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
        private void open(Intent i) { try { startActivity(i); } catch (RuntimeException ignored) { } }
        @JavascriptInterface public void theme(boolean light) { runOnUiThread(() -> bars(light)); }
        @JavascriptInterface public String pending() {
            SharedPreferences p = getSharedPreferences("sayac", MODE_PRIVATE);
            String r = p.getString("pending", "");
            p.edit().remove("pending").apply();
            return r;
        }
        @JavascriptInterface public String status() {
            String t = "Android " + Build.VERSION.RELEASE;
            if (Build.VERSION.SDK_INT < 36) return t + " · canlı bildirim için Android 16 gerekiyor";
            return t + " · canlı bildirim izni " + (canPromote() ? "açık" : "kapalı");
        }
        @JavascriptInterface public boolean bubble() { return TimerService.bubbleWanted(MainActivity.this); }
        @JavascriptInterface public void toggleBubble() {
            boolean on = !TimerService.bubbleWanted(MainActivity.this);
            getSharedPreferences("sayac", MODE_PRIVATE).edit().putBoolean("bubble", on).apply();
            if (on) runOnUiThread(() -> { askedOverlay = false; askOverlay(); });
        }
        @JavascriptInterface public void liveSettings() {
            Intent i = new Intent(Build.VERSION.SDK_INT >= 36 && !canPromote()
                    ? Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS : Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            try { startActivity(i); } catch (RuntimeException ignored) { }
        }
        @JavascriptInterface public void pause(double elapsed) { send((long) elapsed, false); }
        @JavascriptInterface public void stop() { stopService(new Intent(MainActivity.this, TimerService.class)); }

        private void send(long elapsed, boolean running) {
            Intent i = new Intent(MainActivity.this, TimerService.class)
                    .putExtra("start", System.currentTimeMillis() - elapsed)
                    .putExtra("elapsed", elapsed)
                    .putExtra("running", running);
            try { startForegroundService(i); } catch (RuntimeException ignored) { }
        }
    }
}
