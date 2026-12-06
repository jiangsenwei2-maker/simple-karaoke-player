package com.local.karaoke.http;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import com.local.karaoke.data.Prefs;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 轻量 HTTP 服务：局域网内用浏览器打开首页即可上传歌曲到曲库目录。
 * 无第三方依赖，兼容老版安卓浏览器与电脑浏览器。
 */
public final class HttpServer {

    private static final String TAG = "KaraokeHttp";
    public static final int PORT = 8080;
    private static final int[] PORT_CANDIDATES = {PORT, 8081, 8082, 8088, 8090};

    private final Storage storage;
    private final Runnable onLibraryChanged;

    private ServerSocket serverSocket;
    private volatile boolean running;
    private int port = PORT;
    private final List<Socket> clients = new CopyOnWriteArrayList<>();

    public HttpServer(Context context, Runnable onLibraryChanged) {
        String legacy = Prefs.getLegacyPath(context);
        if (legacy != null) {
            File root = new File(legacy);
            if (!root.isDirectory()) throw new IllegalStateException("曲库目录不存在");
            this.storage = new FileStorage(root);
        } else {
            String tree = Prefs.getTreeUri(context);
            if (tree == null) throw new IllegalStateException("未设置曲库目录");
            Uri treeUri = Uri.parse(tree);
            String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
            if (rootDocId == null) throw new IllegalStateException("曲库目录无效");
            this.storage = new SafStorage(context.getContentResolver(), treeUri, rootDocId);
        }
        this.onLibraryChanged = onLibraryChanged;
    }

    public int getPort() {
        return port;
    }

    public void start() throws IOException {
        if (running) return;
        IOException last = null;
        for (int candidate : PORT_CANDIDATES) {
            try {
                ServerSocket socket = new ServerSocket();
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(candidate));
                serverSocket = socket;
                port = socket.getLocalPort();
                last = null;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (serverSocket == null) {
            throw last != null ? last : new IOException("无法绑定端口");
        }
        running = true;
        Thread accept = new Thread(this::acceptLoop, "http-accept");
        accept.setDaemon(true);
        accept.start();
        Log.d(TAG, "http server started on " + port);
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        serverSocket = null;
        for (Socket s : clients) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        clients.clear();
        Log.d(TAG, "http server stopped");
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                socket.setTcpNoDelay(true);
                clients.add(socket);
                Thread t = new Thread(() -> handle(socket), "http-client");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                if (running) Log.w(TAG, "accept failed: " + t);
            }
        }
    }

    // ------------------------------------------------------------------ 存储抽象

    interface Storage {
        String displayName();

        List<String> listNames();

        /** 覆盖或新建，返回可写的输出流。 */
        OutputStream create(String name) throws IOException;
    }

    private static final class FileStorage implements Storage {
        private final File root;

        FileStorage(File root) {
            this.root = root;
        }

        @Override
        public String displayName() {
            return root.getAbsolutePath();
        }

        @Override
        public List<String> listNames() {
            List<String> names = new ArrayList<>();
            File[] files = root.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f != null && f.isFile()) names.add(f.getName());
                }
            }
            return names;
        }

        @Override
        public OutputStream create(String name) throws IOException {
            return new FileOutputStream(new File(root, name), false);
        }
    }

    private static final class SafStorage implements Storage {
        private final ContentResolver resolver;
        private final Uri treeUri;
        private final String rootDocId;
        private String cachedName;

        SafStorage(ContentResolver resolver, Uri treeUri, String rootDocId) {
            this.resolver = resolver;
            this.treeUri = treeUri;
            this.rootDocId = rootDocId;
        }

        private Uri docUri(String docId) {
            return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        }

        @Override
        public String displayName() {
            if (cachedName == null) {
                String name = "";
                try (Cursor c = resolver.query(docUri(rootDocId),
                        new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                        null, null, null)) {
                    if (c != null && c.moveToFirst()) name = c.getString(0);
                } catch (Throwable ignored) {
                }
                cachedName = name == null ? "" : name;
            }
            return cachedName;
        }

        @Override
        public List<String> listNames() {
            List<String> names = new ArrayList<>();
            Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId);
            Cursor c = null;
            try {
                c = resolver.query(uri, new String[]{
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                }, null, null, null);
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(0);
                        String mime = c.getString(1);
                        if (name != null && !DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                            names.add(name);
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "list failed: " + t);
            } finally {
                if (c != null) c.close();
            }
            return names;
        }

        private String findId(String name) {
            Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId);
            Cursor c = null;
            try {
                c = resolver.query(uri, new String[]{
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                }, null, null, null);
                if (c != null) {
                    while (c.moveToNext()) {
                        String display = c.getString(1);
                        if (display != null && display.equalsIgnoreCase(name)) {
                            return c.getString(0);
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "find failed: " + t);
            } finally {
                if (c != null) c.close();
            }
            return null;
        }

        @Override
        public OutputStream create(String name) throws IOException {
            String existing = findId(name);
            if (existing != null) {
                try {
                    OutputStream out = resolver.openOutputStream(docUri(existing), "wt");
                    if (out != null) return out;
                } catch (Throwable ignored) {
                }
                OutputStream out = resolver.openOutputStream(docUri(existing));
                if (out == null) throw new IOException("cannot open output");
                return out;
            }
            Uri created = DocumentsContract.createDocument(
                    resolver, docUri(rootDocId), mimeOf(name), name);
            if (created == null) throw new IOException("create failed");
            OutputStream out = resolver.openOutputStream(created);
            if (out == null) throw new IOException("cannot open output");
            return out;
        }
    }

    private static String mimeOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        return "application/octet-stream";
    }

    /** 获取局域网 IPv4 地址，优先 wlan。 */
    public static String localIp() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName();
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address)) continue;
                    if (addr.isLoopbackAddress() || !addr.isSiteLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (name.startsWith("wlan") || name.startsWith("ap")) return ip;
                    if (fallback == null) fallback = ip;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "localIp failed", t);
        }
        return fallback;
    }

    // ------------------------------------------------------------------ 请求处理

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(30000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 64 * 1024);
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);

            String requestLine = MultipartParser.readAsciiLine(in);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String target = parts[1];
            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = MultipartParser.readAsciiLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) {
                    headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT),
                            line.substring(c + 1).trim());
                }
            }

            if ("GET".equalsIgnoreCase(method)
                    && (path.isEmpty() || "/".equals(path) || "/index.html".equals(path))) {
                respondHtml(out, 200, page(parseOk(query)));
                return;
            }
            if ("POST".equalsIgnoreCase(method) && "/upload".equals(path)) {
                String expectation = headers.get("expect");
                if (expectation != null
                        && expectation.toLowerCase(Locale.ROOT).contains("100-continue")) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                }
                String contentType = headers.get("content-type");
                long length = parseLong(headers.get("content-length"), -1);
                String boundary = extractBoundary(contentType);
                if (boundary == null || length < 0) {
                    respondHtml(out, 400, messagePage("请求格式不正确，请刷新页面后重试。"));
                    return;
                }
                int saved = MultipartParser.parse(in, length, boundary, name -> {
                    Log.d(TAG, "saving " + name);
                    return storage.create(name);
                });
                if (saved > 0) notifyLibraryChanged();
                boolean xhr = "xmlhttprequest".equalsIgnoreCase(headers.get("x-requested-with"));
                if (xhr) {
                    respondText(out, 200, saved > 0 ? "ok:" + saved : "fail");
                } else {
                    respondRedirect(out, "/?ok=" + saved);
                }
                return;
            }
            respondHtml(out, 404, messagePage("页面不存在"));
        } catch (Throwable t) {
            Log.w(TAG, "handle failed: " + t);
        } finally {
            clients.remove(socket);
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String extractBoundary(String contentType) {
        if (contentType == null) return null;
        String lower = contentType.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("multipart/form-data")) return null;
        int idx = lower.indexOf("boundary=");
        if (idx < 0) return null;
        String value = contentType.substring(idx + "boundary=".length()).trim();
        int semi = value.indexOf(';');
        if (semi >= 0) value = value.substring(0, semi);
        value = value.trim();
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() > 1) {
            value = value.substring(1, value.length() - 1);
        }
        return value.isEmpty() ? null : value;
    }

    private static long parseLong(String value, long fallback) {
        if (value == null) return fallback;
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static int parseOk(String query) {
        if (query == null) return 0;
        for (String pair : query.split("&")) {
            if (pair.startsWith("ok=")) {
                try {
                    return Integer.parseInt(pair.substring(3));
                } catch (Throwable ignored) {
                }
            }
        }
        return 0;
    }

    private void notifyLibraryChanged() {
        if (onLibraryChanged != null) {
            try {
                onLibraryChanged.run();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 页面

    private String page(int okCount) {
        int mp3 = 0;
        int lrc = 0;
        for (String name : storage.listNames()) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".mp3")) mp3++;
            else if (lower.endsWith(".lrc")) lrc++;
        }
        String folder = escapeHtml(storage.displayName());
        String notice = okCount > 0
                ? "<div class=\"ok\">已成功上传 " + okCount + " 个文件，曲库正在刷新。</div>"
                : "";
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>传歌到点歌机</title><style>"
                + "*{box-sizing:border-box}body{margin:0;font-family:-apple-system,"
                + "\"PingFang SC\",\"Microsoft YaHei\",sans-serif;background:#0f1524;color:#eef2ff;}"
                + ".wrap{max-width:680px;margin:0 auto;padding:28px 18px 60px}"
                + "h1{font-size:22px;margin:0 0 6px}p.sub{color:#8fa0c4;font-size:13px;margin:0 0 22px}"
                + ".card{background:#182136;border:1px solid #263252;border-radius:16px;padding:20px}"
                + ".pick{display:block;border:2px dashed #3a4a73;border-radius:14px;padding:34px 16px;"
                + "text-align:center;cursor:pointer;color:#8fa0c4;font-size:14px}"
                + ".pick strong{color:#43d2e6;font-size:16px;display:block;margin-bottom:6px}"
                + "input[type=file]{display:none}"
                + "button{margin-top:18px;width:100%;height:52px;border:0;border-radius:26px;"
                + "background:linear-gradient(135deg,#ff4f8b,#d93470);color:#fff;font-size:16px;"
                + "font-weight:600;letter-spacing:1px}"
                + "button:disabled{opacity:.5}"
                + ".meta{margin-top:18px;font-size:12px;color:#6c7899;line-height:1.7;word-break:break-all}"
                + ".ok{margin-bottom:16px;padding:12px 14px;border-radius:10px;background:#123a34;"
                + "color:#57e0b0;font-size:13px}"
                + ".tips{margin-top:20px;font-size:12px;color:#6c7899;line-height:1.8}"
                + "#barWrap{display:none;margin-top:18px}"
                + ".bar{height:10px;border-radius:5px;background:#0d1424;overflow:hidden}"
                + "#bar{height:100%;width:0;background:linear-gradient(90deg,#43d2e6,#3a8dff);"
                + "transition:width .2s}"
                + "#stat{margin-top:8px;font-size:12px;color:#8fa0c4}"
                + ".row{margin-top:10px;background:#0f1830;border-radius:10px;padding:10px 12px}"
                + ".fn{font-size:13px;color:#dfe7ff;word-break:break-all}"
                + ".rb{height:6px;border-radius:3px;background:#0a1020;margin-top:8px;overflow:hidden}"
                + ".rp{height:100%;width:0;background:#ff4f8b;transition:width .15s}"
                + ".rp.done{background:#57e0b0}"
                + ".rs{font-size:11px;color:#6c7899;margin-top:6px;text-align:right}"
                + "</style></head><body><div class=\"wrap\">"
                + "<h1>传歌到点歌机</h1>"
                + "<p class=\"sub\">同一 Wi-Fi 下，用浏览器选择歌曲即可上传，无需安装 App</p>"
                + notice
                + "<div class=\"card\"><form id=\"f\" method=\"post\" action=\"/upload\" "
                + "enctype=\"multipart/form-data\">"
                + "<label class=\"pick\" for=\"files\"><strong>点击选择歌曲文件</strong>"
                + "支持多选：MP3 / LRC / 封面图</label>"
                + "<input id=\"files\" type=\"file\" name=\"files\" multiple "
                + "accept=\".mp3,.lrc,.jpg,.jpeg,.png,.webp,audio/mpeg,image/*\">"
                + "<button id=\"go\" type=\"submit\">开始上传</button></form>"
                + "<div id=\"barWrap\"><div class=\"bar\"><div id=\"bar\"></div></div>"
                + "<div id=\"stat\"></div><div id=\"list\"></div></div>"
                + "<div class=\"meta\">目标目录：" + folder + "<br>曲库现有：MP3 " + mp3
                + " 首 · LRC " + lrc + " 个</div></div>"
                + "<div class=\"tips\">文件名建议使用「歌手-歌名.mp3」，上传后会自动刷新曲库并联网匹配歌词。<br>"
                + "本服务仅在开启期间可访问，用完请回到 App 点击「停止传歌服务」。</div>"
                + "</div><script>"
                + "(function(){var form=document.getElementById('f'),input=document.getElementById('files'),"
                + "go=document.getElementById('go'),list=document.getElementById('list'),"
                + "barWrap=document.getElementById('barWrap'),bar=document.getElementById('bar'),"
                + "stat=document.getElementById('stat');"
                + "if(!window.FormData||!window.XMLHttpRequest)return;"
                + "form.addEventListener('submit',function(e){e.preventDefault();"
                + "var files=[];for(var i=0;i<input.files.length;i++)files.push(input.files[i]);"
                + "if(!files.length){alert('请先选择文件');return;}"
                + "go.disabled=true;go.textContent='上传中…';barWrap.style.display='block';"
                + "list.innerHTML='';var ok=0,fail=0;"
                + "function upd(i,p,t){var o=Math.min(100,((i+p)/t)*100);bar.style.width=o.toFixed(1)+'%';"
                + "stat.textContent='已完成 '+i+' / '+t;}"
                + "function finish(){go.disabled=false;go.textContent='继续上传';"
                + "stat.textContent='上传完成：成功 '+ok+' 个'+(fail?('，失败 '+fail+' 个'):'');"
                + "if(ok>0){setTimeout(function(){location.href='/?ok='+ok;},1500);}}"
                + "function next(idx){if(idx>=files.length){finish();return;}"
                + "var f=files[idx];var row=document.createElement('div');row.className='row';"
                + "row.innerHTML='<div class=\"fn\"></div><div class=\"rb\"><div class=\"rp\"></div></div><div class=\"rs\">等待</div>';"
                + "row.getElementsByClassName('fn')[0].textContent=f.name;list.appendChild(row);"
                + "var rp=row.getElementsByClassName('rp')[0],rs=row.getElementsByClassName('rs')[0];"
                + "rs.textContent='上传中 0%';var fd=new FormData();fd.append('files',f,f.name);"
                + "var xhr=new XMLHttpRequest();xhr.open('POST','/upload',true);"
                + "xhr.setRequestHeader('X-Requested-With','XMLHttpRequest');"
                + "xhr.upload.onprogress=function(ev){if(ev.lengthComputable){var p=ev.loaded/ev.total;"
                + "rp.style.width=(p*100).toFixed(1)+'%';rs.textContent='上传中 '+Math.round(p*100)+'%';"
                + "upd(idx,p,files.length);}};"
                + "xhr.onload=function(){var good=xhr.status>=200&&xhr.status<400&&(xhr.responseText||'').indexOf('ok:')===0;"
                + "if(good){rp.style.width='100%';rp.className='rp done';rs.textContent='已完成';ok++;}"
                + "else{rs.textContent='失败，请重试';fail++;}upd(idx+1,0,files.length);next(idx+1);};"
                + "xhr.onerror=function(){rs.textContent='网络错误';fail++;next(idx+1);};xhr.send(fd);}"
                + "next(0);});})();"
                + "</script></body></html>";
    }

    private static String messagePage(String message) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>提示</title></head><body style=\"background:#0f1524;color:#eef2ff;"
                + "font-family:sans-serif;padding:40px 20px;text-align:center\">"
                + "<p>" + escapeHtml(message) + "</p>"
                + "<p><a style=\"color:#43d2e6\" href=\"/\">返回上传页</a></p>"
                + "</body></html>";
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static void respondHtml(OutputStream out, int code, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void respondRedirect(OutputStream out, String location) throws IOException {
        String head = "HTTP/1.1 303 See Other\r\n"
                + "Location: " + location + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private static void respondText(OutputStream out, int code, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 303:
                return "See Other";
            case 400:
                return "Bad Request";
            case 404:
                return "Not Found";
            default:
                return "OK";
        }
    }
}
