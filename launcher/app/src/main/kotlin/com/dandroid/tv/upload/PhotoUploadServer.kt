package com.dandroid.tv.upload

import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.model.UploadedPhoto
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.File
import java.io.IOException
import java.net.BindException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * On-demand LAN HTTP photo upload server bound to a physical LAN address with a per-session
 * random token. Stops immediately and closes its socket when [stopSession] is called.
 */
class PhotoUploadServer(
    private val wallpaperStore: WallpaperStore,
    private val hostAddress: String,
    private val preferredPort: Int = 8080,
    private val tokenGenerator: () -> String = ::generateHexToken,
    private val onPhotoImported: (UploadedPhoto) -> Unit = {}
) {

    private val sessionLock = Any()

    @Volatile
    var activeToken: String? = null
        private set

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    private var server: InternalNanoServer? = null

    /**
     * Starts an authenticated upload session and returns the full QR URL
     * `http://<hostAddress>:<boundPort>/?token=<token>`.
     */
    fun startSession(): String = synchronized(sessionLock) {
        stopSessionLocked()

        val token = tokenGenerator()
        require(token.isNotBlank()) { "Upload session token must not be blank" }

        val started = startServerWithFallback(token)
        server = started
        activeToken = token
        boundPort = started.listeningPort
        return "http://$hostAddress:$boundPort/?token=$token"
    }

    /** Immediately stops the HTTP listener, closes active sockets, and invalidates the token. */
    fun stopSession() = synchronized(sessionLock) {
        stopSessionLocked()
    }

    /** Returns true while the HTTP server socket is bound and a session token is active. */
    fun isRunning(): Boolean {
        val current = server ?: return false
        return activeToken != null && current.isAlive
    }

    private fun stopSessionLocked() {
        val current = server
        server = null
        activeToken = null
        current?.stop()
    }

    private fun startServerWithFallback(sessionToken: String): InternalNanoServer {
        val primary = InternalNanoServer(hostAddress, preferredPort, sessionToken)
        return try {
            primary.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            primary
        } catch (e: BindException) {
            primary.stop()
            if (preferredPort == 0) throw e
            startEphemeralFallback(sessionToken)
        } catch (e: IOException) {
            primary.stop()
            if (preferredPort <= 0) throw e
            startEphemeralFallback(sessionToken)
        }
    }

    private fun startEphemeralFallback(sessionToken: String): InternalNanoServer {
        val fallback = InternalNanoServer(hostAddress, 0, sessionToken)
        try {
            fallback.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            return fallback
        } catch (e: IOException) {
            fallback.stop()
            throw e
        }
    }

    private fun isTokenValid(provided: String?, sessionToken: String): Boolean {
        val current = activeToken ?: return false
        if (provided.isNullOrEmpty()) return false
        val expectedBytes = sessionToken.toByteArray(Charsets.UTF_8)
        val currentBytes = current.toByteArray(Charsets.UTF_8)
        val providedBytes = provided.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(currentBytes, expectedBytes) &&
            MessageDigest.isEqual(currentBytes, providedBytes)
    }

    private inner class InternalNanoServer(
        hostname: String,
        port: Int,
        private val sessionToken: String
    ) : NanoHTTPD(hostname, port) {

        private val currentTempFileManager = ThreadLocal<CleanTempFileManager>()

        init {
            setTempFileManagerFactory(
                TempFileManagerFactory {
                    CleanTempFileManager().also { currentTempFileManager.set(it) }
                }
            )
        }

        override fun serve(session: IHTTPSession): Response {
            val uri = session.uri.orEmpty()
            return when {
                uri == "/" || uri.isEmpty() -> {
                    if (session.method != Method.GET) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleRoot(session)
                    }
                }

                uri == "/upload" -> {
                    if (session.method != Method.POST) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleUpload(session)
                    }
                }

                else -> plainResponse(Status.NOT_FOUND, "Not found", closeConnection = true)
            }
        }

        private fun handleRoot(session: IHTTPSession): Response {
            val token = session.parameters["token"]?.firstOrNull()
            if (!isTokenValid(token, sessionToken)) {
                return plainResponse(Status.UNAUTHORIZED, "Unauthorized", closeConnection = true)
            }
            return htmlResponse(Status.OK, buildUploadHtml(sessionToken))
        }

        private fun handleUpload(session: IHTTPSession): Response {
            val queryToken = session.parameters["token"]?.firstOrNull()
            if (!isTokenValid(queryToken, sessionToken)) {
                return plainResponse(Status.UNAUTHORIZED, "Unauthorized", closeConnection = true)
            }

            // Reject oversized uploads by Content-Length before NanoHTTPD allocates/writes body.
            val contentLengthHeader = findHeaderIgnoreCase(session.headers, "content-length")?.trim()
            if (contentLengthHeader != null) {
                val declaredLength = contentLengthHeader.toLongOrNull()
                if (declaredLength == null || declaredLength < 0L) {
                    return plainResponse(Status.BAD_REQUEST, "Invalid Content-Length", closeConnection = true)
                }
                if (declaredLength > MAX_UPLOAD_BYTES) {
                    return plainResponse(
                        Status.PAYLOAD_TOO_LARGE,
                        "Upload exceeds 20 MB maximum",
                        closeConnection = true
                    )
                }
            }

            val contentType = findHeaderIgnoreCase(session.headers, "content-type").orEmpty()
            if (!contentType.lowercase(Locale.US).startsWith("multipart/form-data")) {
                return plainResponse(
                    Status.BAD_REQUEST,
                    "Expected multipart/form-data image upload",
                    closeConnection = true
                )
            }

            val files = LinkedHashMap<String, String>()
            return try {
                try {
                    session.parseBody(files)
                } catch (e: ResponseException) {
                    val status = e.status ?: Status.BAD_REQUEST
                    return plainResponse(status, e.message ?: "Bad upload request", closeConnection = true)
                } catch (e: IOException) {
                    return plainResponse(
                        Status.INTERNAL_ERROR,
                        "Upload read failure: ${e.message}",
                        closeConnection = true
                    )
                }

                val tempFiles = files.entries
                    .filter { (key, _) -> key != "postData" && key != "content" }
                    .mapNotNull { (_, path) ->
                        if (path.isBlank()) null else File(path)
                    }

                if (tempFiles.isEmpty()) {
                    return plainResponse(Status.BAD_REQUEST, "No image files uploaded", closeConnection = true)
                }

                for (tempFile in tempFiles) {
                    if (tempFile.exists() && tempFile.isFile && tempFile.length() > MAX_UPLOAD_BYTES) {
                        return plainResponse(
                            Status.PAYLOAD_TOO_LARGE,
                            "Uploaded file exceeds 20 MB maximum",
                            closeConnection = true
                        )
                    }
                }

                val importedPhotos = mutableListOf<UploadedPhoto>()
                for (tempFile in tempFiles) {
                    if (!tempFile.exists() || !tempFile.isFile) continue
                    val bytes = tempFile.readBytes()
                    wallpaperStore.importPhoto(bytes).onSuccess { photo ->
                        importedPhotos += photo
                        onPhotoImported(photo)
                    }
                }

                if (importedPhotos.isEmpty()) {
                    plainResponse(
                        Status.BAD_REQUEST,
                        "No valid JPEG or PNG images found",
                        closeConnection = true
                    )
                } else {
                    jsonResponse(Status.OK, """{"imported":${importedPhotos.size}}""")
                }
            } finally {
                for (path in files.values) {
                    if (path.isNotBlank()) {
                        runCatching { File(path).delete() }
                    }
                }
                currentTempFileManager.get()?.clear()
            }
        }
    }

    private fun findHeaderIgnoreCase(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun plainResponse(
        status: Status,
        message: String,
        closeConnection: Boolean = false
    ): NanoHTTPD.Response = NanoHTTPD.newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, message).apply {
        if (closeConnection) closeConnection(true)
    }

    private fun htmlResponse(status: Status, html: String): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/html; charset=utf-8", html)

    private fun jsonResponse(status: Status, json: String): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", json)

    private fun buildUploadHtml(token: String): String {
        val safeToken = escapeHtmlAttribute(token)
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>Dandroid TV Photo Upload</title>
              <style>
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  padding: 24px 16px;
                  font-family: system-ui, -apple-system, sans-serif;
                  background: #0b1020;
                  color: #e6eef8;
                  display: flex;
                  justify-content: center;
                }
                .card {
                  width: 100%;
                  max-width: 460px;
                  background: #141b2d;
                  border: 1px solid #26324d;
                  border-radius: 16px;
                  padding: 24px;
                }
                h1 { margin: 0 0 8px; font-size: 1.35rem; }
                p { margin: 0 0 18px; color: #9fb0cb; line-height: 1.45; font-size: 0.95rem; }
                input[type="file"] {
                  display: block;
                  width: 100%;
                  padding: 14px;
                  margin-bottom: 16px;
                  background: #0e1526;
                  border: 1px dashed #3b4f78;
                  border-radius: 12px;
                  color: #e6eef8;
                }
                button {
                  width: 100%;
                  padding: 14px 16px;
                  border: 0;
                  border-radius: 12px;
                  background: #3b82f6;
                  color: #ffffff;
                  font-size: 1rem;
                  font-weight: 600;
                  cursor: pointer;
                }
                button:disabled { opacity: 0.55; cursor: default; }
                .progress-wrap {
                  display: none;
                  margin-top: 16px;
                  height: 8px;
                  background: #0e1526;
                  border-radius: 999px;
                  overflow: hidden;
                }
                .progress-bar {
                  height: 100%;
                  width: 0%;
                  background: #22c55e;
                  transition: width 0.15s ease;
                }
                .status { margin-top: 14px; font-size: 0.95rem; min-height: 1.3em; color: #cbd5e1; }
                .status.ok { color: #4ade80; }
                .status.err { color: #f87171; }
              </style>
            </head>
            <body>
              <main class="card">
                <h1>Send Photos to TV</h1>
                <p>Choose JPEG or PNG images from your phone (up to 20 MB per upload).</p>
                <form id="uploadForm" method="post" enctype="multipart/form-data" action="/upload?token=$safeToken">
                  <input id="fileInput" type="file" name="photos" accept="image/jpeg,image/png" multiple required>
                  <button id="submitBtn" type="submit">Upload to TV</button>
                </form>
                <div id="progressWrap" class="progress-wrap"><div id="progressBar" class="progress-bar"></div></div>
                <div id="status" class="status" role="status" aria-live="polite"></div>
              </main>
              <script>
                (function() {
                  var form = document.getElementById('uploadForm');
                  var input = document.getElementById('fileInput');
                  var btn = document.getElementById('submitBtn');
                  var wrap = document.getElementById('progressWrap');
                  var bar = document.getElementById('progressBar');
                  var status = document.getElementById('status');

                  form.addEventListener('submit', function(ev) {
                    ev.preventDefault();
                    if (!input.files || input.files.length === 0) {
                      status.className = 'status err';
                      status.textContent = 'Select at least one JPEG or PNG photo.';
                      return;
                    }
                    var data = new FormData();
                    for (var i = 0; i < input.files.length; i++) {
                      data.append('photos', input.files[i]);
                    }
                    btn.disabled = true;
                    wrap.style.display = 'block';
                    bar.style.width = '0%';
                    status.className = 'status';
                    status.textContent = 'Uploading...';

                    var xhr = new XMLHttpRequest();
                    xhr.open('POST', form.action, true);
                    xhr.upload.onprogress = function(e) {
                      if (e.lengthComputable && e.total > 0) {
                        var pct = Math.min(100, Math.round((e.loaded * 100) / e.total));
                        bar.style.width = pct + '%';
                        status.textContent = 'Uploading ' + pct + '%...';
                      }
                    };
                    xhr.onload = function() {
                      btn.disabled = false;
                      if (xhr.status >= 200 && xhr.status < 300) {
                        bar.style.width = '100%';
                        var count = 1;
                        try {
                          var parsed = JSON.parse(xhr.responseText);
                          if (parsed && typeof parsed.imported === 'number') count = parsed.imported;
                        } catch (_) {}
                        status.className = 'status ok';
                        status.textContent = 'Uploaded ' + count + ' photo(s) to TV.';
                        form.reset();
                      } else {
                        status.className = 'status err';
                        status.textContent = xhr.responseText || ('Upload failed (' + xhr.status + ')');
                      }
                    };
                    xhr.onerror = function() {
                      btn.disabled = false;
                      status.className = 'status err';
                      status.textContent = 'Connection lost while uploading.';
                    };
                    xhr.send(data);
                  });
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtmlAttribute(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private class CleanTempFileManager : NanoHTTPD.TempFileManager {
        private val tmpDir = File(System.getProperty("java.io.tmpdir") ?: ".").apply {
            if (!exists()) mkdirs()
        }
        private val tempFiles = mutableListOf<NanoHTTPD.TempFile>()

        override fun clear() {
            for (tempFile in tempFiles) {
                runCatching { tempFile.delete() }
            }
            tempFiles.clear()
        }

        override fun createTempFile(filenameHint: String?): NanoHTTPD.TempFile {
            val file = File.createTempFile("dandroid-upload-", ".tmp", tmpDir)
            val tempFile = object : NanoHTTPD.TempFile {
                private var stream: java.io.OutputStream? = null

                override fun delete() {
                    runCatching { stream?.close() }
                    stream = null
                    if (file.exists()) {
                        file.delete()
                    }
                }

                override fun getName(): String = file.absolutePath

                override fun open(): java.io.OutputStream {
                    return stream ?: file.outputStream().also { stream = it }
                }
            }
            tempFiles += tempFile
            return tempFile
        }
    }

    companion object {
        const val MAX_UPLOAD_BYTES: Long = 20L * 1024L * 1024L
        private const val TOKEN_BYTE_COUNT = 16
        private val SECURE_RANDOM = SecureRandom()

        /** Generates a 128-bit (32 lowercase hex character) random session token. */
        fun generateHexToken(): String {
            val bytes = ByteArray(TOKEN_BYTE_COUNT)
            SECURE_RANDOM.nextBytes(bytes)
            return bytes.joinToString(separator = "") { "%02x".format(Locale.US, it) }
        }
    }
}
