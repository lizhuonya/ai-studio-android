package com.aistudio.client

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DownloadHelper {

    private const val CHANNEL_ID = "aistudio_download_channel"
    private const val SUB_DIR = "AIStudio"
    private const val NOTIFICATION_ID = 0x0A15

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.download_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun downloadFromUrl(
        context: Context,
        url: String,
        suggestedFilename: String? = null,
        mimeType: String? = null,
        userAgent: String? = null,
        cookies: String? = null
    ) {
        val appContext = context.applicationContext
        if (url.startsWith("data:", ignoreCase = true)) {
            handleDataUrl(appContext, url, suggestedFilename, mimeType)
            return
        }
        val uri = try {
            Uri.parse(url)
        } catch (e: Exception) {
            toast(appContext, "下载失败：无效链接")
            return
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            toast(appContext, "下载失败：不支持的链接类型")
            return
        }
        try {
            val filename = sanitizeFilename(suggestedFilename, mimeType)
            val request = DownloadManager.Request(uri).apply {
                setTitle(filename)
                setDescription("AI Studio 下载")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                if (!mimeType.isNullOrBlank()) {
                    setMimeType(mimeType)
                }
                if (!userAgent.isNullOrBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
            }
            val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (dm == null) {
                toast(appContext, "下载失败：系统下载服务不可用")
                return
            }
            dm.enqueue(request)
        } catch (e: Exception) {
            toast(appContext, "下载失败：${e.message ?: "未知错误"}")
        }
    }

    fun saveBase64ToDownloads(
        context: Context,
        filename: String,
        mimeType: String?,
        base64Data: String
    ): Boolean {
        val appContext = context.applicationContext
        return try {
            val cleanName = sanitizeFilename(filename, mimeType)
            val bytes = decodeBase64Payload(base64Data)
            if (bytes == null || bytes.isEmpty()) {
                toast(appContext, "保存失败：数据无效")
                return false
            }
            val savedUri = saveBytesToDownloads(appContext, cleanName, mimeType, bytes)
            if (savedUri != null) {
                notifySaved(appContext, cleanName, mimeType, savedUri)
                toast(appContext, "已保存到下载/$SUB_DIR/$cleanName")
                true
            } else {
                toast(appContext, "保存失败：无法写入存储")
                false
            }
        } catch (e: Exception) {
            toast(appContext, "保存失败：${e.message ?: "未知错误"}")
            false
        }
    }

    fun sanitizeFilename(raw: String?, mimeType: String?): String {
        var name = raw?.trim().orEmpty()
        name = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        name = name.replace(Regex("""\s+"""), " ")
        name = name.trim('.', ' ')
        if (name.length > 120) {
            val dot = name.lastIndexOf('.')
            name = if (dot > 0 && dot < name.length - 1) {
                val base = name.substring(0, dot).take(100)
                val ext = name.substring(dot)
                base + ext
            } else {
                name.take(120)
            }
        }
        if (name.isBlank()) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val ext = extensionForMime(mimeType)
            name = "aistudio_$stamp$ext"
        } else if (!name.contains('.') && !mimeType.isNullOrBlank()) {
            val ext = extensionForMime(mimeType)
            if (ext.isNotEmpty()) name += ext
        }
        return name
    }

    private fun handleDataUrl(
        context: Context,
        url: String,
        suggestedFilename: String?,
        mimeType: String?
    ) {
        try {
            val comma = url.indexOf(',')
            if (comma < 0) {
                toast(context, "下载失败：data URL 格式错误")
                return
            }
            val header = url.substring(5, comma)
            val payload = url.substring(comma + 1)
            val isBase64 = header.contains(";base64", ignoreCase = true)
            val headerMime = header.substringBefore(';').trim().ifEmpty { null }
            val effectiveMime = mimeType ?: headerMime
            val bytes: ByteArray? = if (isBase64) {
                decodeBase64Payload(payload)
            } else {
                try {
                    URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                } catch (e: Exception) {
                    payload.toByteArray(Charsets.UTF_8)
                }
            }
            if (bytes == null || bytes.isEmpty()) {
                toast(context, "下载失败：数据为空")
                return
            }
            val name = sanitizeFilename(suggestedFilename, effectiveMime)
            val savedUri = saveBytesToDownloads(context, name, effectiveMime, bytes)
            if (savedUri != null) {
                notifySaved(context, name, effectiveMime, savedUri)
                toast(context, "已保存到下载/$SUB_DIR/$name")
            } else {
                toast(context, "下载失败：无法写入存储")
            }
        } catch (e: Exception) {
            toast(context, "下载失败：${e.message ?: "未知错误"}")
        }
    }

    private fun decodeBase64Payload(data: String): ByteArray? {
        var payload = data.trim()
        val comma = payload.indexOf(',')
        if (payload.startsWith("data:", ignoreCase = true) && comma >= 0) {
            payload = payload.substring(comma + 1)
        }
        payload = payload.replace(Regex("""\s+"""), "")
        if (payload.isEmpty()) return null
        return try {
            Base64.decode(payload, Base64.DEFAULT)
        } catch (e: Exception) {
            try {
                Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP)
            } catch (e2: Exception) {
                null
            }
        }
    }

    private fun saveBytesToDownloads(
        context: Context,
        filename: String,
        mimeType: String?,
        bytes: ByteArray
    ): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, filename, mimeType, bytes)
        } else {
            saveViaLegacyFile(context, filename, bytes)
        }
    }

    private fun saveViaMediaStore(
        context: Context,
        filename: String,
        mimeType: String?,
        bytes: ByteArray
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType ?: guessMimeType(filename))
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUB_DIR")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("openOutputStream returned null")
            out.use {
                it.write(bytes)
                it.flush()
            }
            val done = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            uri
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaLegacyFile(
        context: Context,
        filename: String,
        bytes: ByteArray
    ): Uri? {
        return try {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                SUB_DIR
            )
            if (!dir.exists() && !dir.mkdirs()) return null
            val file = File(dir, filename)
            FileOutputStream(file).use { out ->
                out.write(bytes)
                out.flush()
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (e: Exception) {
            null
        }
    }

    private fun notifySaved(context: Context, filename: String, mimeType: String?, uri: Uri) {
        try {
            ensureNotificationChannel(context)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType ?: guessMimeType(filename))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val pending = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() and 0xFFFF).toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("下载完成")
                .setContentText("已保存到下载/$SUB_DIR/$filename")
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            val nm = NotificationManagerCompat.from(context)
            if (nm.areNotificationsEnabled()) {
                nm.notify(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildOpenIntent(context: Context, filename: String, mimeType: String?): Intent {
        val mime = mimeType ?: guessMimeType(filename)
        val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Downloads._ID)
            val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
            val args = arrayOf(filename)
            var found: Uri? = null
            try {
                context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        found = Uri.withAppendedPath(collection, id.toString())
                    }
                }
            } catch (_: Exception) {
            }
            found ?: Uri.parse("content://downloads/public_downloads")
        } else {
            val file = File(
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    SUB_DIR
                ),
                filename
            )
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            } catch (_: Exception) {
                Uri.fromFile(file)
            }
        }
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun extensionForMime(mimeType: String?): String {
        if (mimeType.isNullOrBlank()) return ""
        val clean = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(clean)
        if (!ext.isNullOrBlank()) return ".$ext"
        return when (clean) {
            "text/plain" -> ".txt"
            "text/html" -> ".html"
            "text/css" -> ".css"
            "text/csv" -> ".csv"
            "application/json" -> ".json"
            "application/pdf" -> ".pdf"
            "application/zip" -> ".zip"
            "application/xml" -> ".xml"
            "image/png" -> ".png"
            "image/jpeg" -> ".jpg"
            "image/gif" -> ".gif"
            "image/webp" -> ".webp"
            "image/svg+xml" -> ".svg"
            "audio/mpeg" -> ".mp3"
            "video/mp4" -> ".mp4"
            else -> ""
        }
    }

    private fun guessMimeType(filename: String): String {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty()) return "application/octet-stream"
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        return mime ?: "application/octet-stream"
    }

    private fun toast(context: Context, message: String) {
        val handler = Handler(Looper.getMainLooper())
        handler.post {
            try {
                Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }
}
