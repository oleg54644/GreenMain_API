package ru.greenmain.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File

data class UpdateInfo(val name: String, val code: Long, val apiUrl: String, val size: Long, val notes: String)

/** Обновление приложения из GitHub Releases и загрузка настроек провайдеров из репозитория. */
object Updater {
    fun currentCode(ctx: Context): Long {
        val i = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else @Suppress("DEPRECATION") i.versionCode.toLong()
    }

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""

    private fun req(url: String, token: String, accept: String): Request.Builder {
        val b = Request.Builder().url(url).header("Accept", accept).header("User-Agent", "GreenMain")
        if (token.isNotBlank()) b.header("Authorization", "Bearer $token")
        return b
    }

    /** Возвращает информацию о новой версии или null, если установлена последняя. */
    fun check(ctx: Context, repo: String, token: String): UpdateInfo? {
        val r = req("https://api.github.com/repos/$repo/releases/latest", token, "application/vnd.github+json").build()
        Net.client.newCall(r).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 404) throw IllegalStateException("релиз не найден: проверьте репозиторий $repo (для приватного нужен токен)")
            if (!resp.isSuccessful) throw IllegalStateException("GitHub ${resp.code}")
            val j = JSONObject(text)
            val body = j.optString("body")
            val code = Regex("versionCode:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toLongOrNull() ?: return null
            if (code <= currentCode(ctx)) return null
            val assets = j.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    return UpdateInfo(
                        j.optString("tag_name").removePrefix("v"), code, a.getString("url"), a.optLong("size"), body,
                    )
                }
            }
            return null
        }
    }

    fun download(ctx: Context, info: UpdateInfo, token: String, onProgress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").also { it.mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "GreenMain.apk")
        val r = req(info.apiUrl, token, "application/octet-stream").build()
        Net.client.newCall(r).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("загрузка не удалась: HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("пустой ответ")
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            var done = 0L
            body.byteStream().use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        return out
    }

    /** Запускает установку. Если нет разрешения на установку из этого приложения, открывает нужную настройку и возвращает false. */
    fun install(ctx: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }

    /** Читает файл настроек из репозитория: {"providers":[{"name","url","apiKey"}]}. */
    fun fetchConfig(repo: String, path: String, token: String): List<Triple<String, String, String>> {
        val url = "https://api.github.com/repos/$repo/contents/${path.trimStart('/')}"
        Net.client.newCall(req(url, token, "application/vnd.github.raw").build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 404) throw IllegalStateException("файл $path не найден в $repo")
            if (!resp.isSuccessful) throw IllegalStateException("GitHub ${resp.code}")
            val arr = JSONObject(text).optJSONArray("providers") ?: throw IllegalStateException("в файле нет списка providers")
            return (0 until arr.length()).mapNotNull {
                val o = arr.getJSONObject(it)
                val u = o.optString("url")
                if (u.isBlank()) null else Triple(o.optString("name"), u, o.optString("apiKey"))
            }
        }
    }
}
