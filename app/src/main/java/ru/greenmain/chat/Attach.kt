package ru.greenmain.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

/**
 * Вложение к сообщению.
 * kind: image — фото; pdf — страницы PDF как картинки; text — текстовый файл; file — любой другой файл.
 * Оригинал всегда копируется в рабочую папку агента (uploads/…), чтобы модель могла работать с ним инструментами.
 */
data class Attachment(
    val name: String,
    val kind: String,
    val paths: List<String> = emptyList(),
    val textPath: String = "",
    val ws: String = "",
    val size: Long = 0,
    val note: String = "",
)

fun Attachment.toJson(): JSONObject = JSONObject()
    .put("name", name).put("kind", kind).put("paths", JSONArray(paths))
    .put("textPath", textPath).put("ws", ws).put("size", size).put("note", note)

fun JSONObject.toAttachment(): Attachment {
    val ps = optJSONArray("paths") ?: JSONArray()
    return Attachment(
        optString("name"), optString("kind", "file"),
        (0 until ps.length()).map { ps.getString(it) },
        optString("textPath"), optString("ws"), optLong("size"), optString("note"),
    )
}

fun attachmentsToJson(list: List<Attachment>): String {
    if (list.isEmpty()) return ""
    val arr = JSONArray()
    list.forEach { arr.put(it.toJson()) }
    return arr.toString()
}

fun parseAttachments(s: String): List<Attachment> {
    if (s.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(s)
        (0 until arr.length()).map { arr.getJSONObject(it).toAttachment() }
    } catch (e: Exception) {
        emptyList()
    }
}

object Attach {
    private const val MAX_FILE = 100L * 1024 * 1024
    private const val MAX_TEXT = 400_000
    private const val MAX_PDF_PAGES = 8

    private val IMG_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val TEXT_EXT = setOf(
        "txt", "md", "csv", "tsv", "json", "xml", "html", "htm", "css", "js", "ts", "tsx", "jsx", "kt", "kts",
        "java", "py", "c", "h", "cpp", "hpp", "cs", "go", "rs", "rb", "php", "sh", "bat", "yml", "yaml", "toml",
        "ini", "cfg", "conf", "log", "sql", "gradle", "properties", "svg", "tex", "srt", "swift", "dart", "lua", "r",
    )

    /** Обрабатывает файл, выбранный через системный выбор файлов или галерею. */
    suspend fun process(ctx: Context, uri: Uri): Attachment = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        var name = "file"
        var size = -1L
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (ni >= 0) name = c.getString(ni) ?: name
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
        if (size > MAX_FILE) throw IllegalArgumentException("Файл «$name» больше 100 МБ")
        val mime = cr.getType(uri).orEmpty()
        val target = uniqueFile(uploadsDir(ctx), sanitize(name))
        val input = cr.openInputStream(uri) ?: throw IllegalArgumentException("Не удалось открыть «$name»")
        input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
        analyze(ctx, target, name, mime)
    }

    /** Обрабатывает снимок с камеры. */
    suspend fun processFile(ctx: Context, file: File, name: String, mime: String): Attachment =
        withContext(Dispatchers.IO) {
            val target = uniqueFile(uploadsDir(ctx), sanitize(name))
            file.copyTo(target, overwrite = true)
            file.delete()
            analyze(ctx, target, name, mime)
        }

    private fun uploadsDir(ctx: Context) = File(Tools.workspace(ctx), "uploads").apply { mkdirs() }

    /** Безопасное имя для рабочей папки: без пробелов, скобок и тире, чтобы пути не ломали команды. */
    fun sanitize(name: String): String {
        val ext = name.substringAfterLast('.', "")
        val base = if (ext.isEmpty() || ext.length > 8) name else name.dropLast(ext.length + 1)
        val b = base.replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").trim('_', '.').ifEmpty { "file" }.take(100)
        val e = ext.replace(Regex("[^\\p{L}\\p{N}]+"), "")
        return if (e.isEmpty() || e.length > 8) b else "$b.$e"
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "${base}_$i" else "${base}_$i.$ext")
            i++
        }
        return f
    }

    private fun analyze(ctx: Context, f: File, name: String, mime: String): Attachment {
        val ext = name.substringAfterLast('.', "").lowercase()
        val ws = "uploads/" + f.name
        val size = f.length()
        val out = File(ctx.filesDir, "attachments/" + UUID.randomUUID()).apply { mkdirs() }
        val plain = Attachment(name, "file", ws = ws, size = size)
        return try {
            when {
                mime.startsWith("image/") || ext in IMG_EXT -> {
                    val jpg = File(out, "img.jpg")
                    if (renderImage(f, jpg)) Attachment(name, "image", listOf(jpg.path), ws = ws, size = size) else plain
                }
                mime == "application/pdf" || ext == "pdf" -> renderPdf(f, out, name, ws, size) ?: plain
                ext == "zip" || mime == "application/zip" || mime == "application/x-zip-compressed" ->
                    unzip(f, out, name, size) ?: plain
                ext in Docs.EXT -> Docs.text(f)?.let {
                    val t = File(out, "text.txt")
                    t.writeText(it.take(MAX_TEXT))
                    Attachment(name, "text", textPath = t.path, ws = ws, size = size)
                } ?: plain
                mime.startsWith("text/") || ext in TEXT_EXT || mime in TEXT_MIMES -> textFile(f, out, name, ws, size) ?: plain
                ext.isEmpty() || mime == "application/octet-stream" -> textFile(f, out, name, ws, size) ?: plain
                else -> plain
            }
        } catch (e: Exception) {
            plain
        }
    }

    private val TEXT_MIMES = setOf("application/json", "application/xml", "application/javascript", "application/x-sh")

    private fun textFile(f: File, out: File, name: String, ws: String, size: Long): Attachment? {
        val bytes = f.inputStream().use { st ->
            val buf = ByteArray(MAX_TEXT + 1)
            var n = 0
            while (n < buf.size) {
                val r = st.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            buf.copyOf(n)
        }
        val head = bytes.take(4096)
        if (head.any { it == 0.toByte() }) return null
        val truncated = bytes.size > MAX_TEXT
        val text = String(bytes, 0, minOf(bytes.size, MAX_TEXT), Charsets.UTF_8)
        val t = File(out, "text.txt")
        t.writeText(text)
        return Attachment(name, "text", textPath = t.path, ws = ws, size = size, note = if (truncated) "прочитано начало файла" else "")
    }

    /**
     * Распаковывает ZIP в uploads/<имя>/ и готовит текст для модели: дерево файлов
     * и содержимое небольших текстовых файлов. Защищено от выхода за папку и «бомб».
     */
    private fun unzip(zipFile: File, out: File, name: String, size: Long): Attachment? {
        val base = zipFile.name.substringBeforeLast('.', zipFile.name).ifEmpty { "archive" }
        var dest = File(zipFile.parentFile, base)
        var n = 1
        while (dest.exists()) dest = File(zipFile.parentFile, base + "_" + n++)
        val extracted = try {
            extractTo(zipFile, dest, Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            // Имена в старой кодировке (часто русские архивы из Windows).
            dest.deleteRecursively()
            extractTo(zipFile, dest, Charset.forName("Cp866"))
        } ?: return null
        if (extracted.isEmpty()) {
            dest.deleteRecursively()
            return null
        }

        val sb = StringBuilder()
        sb.append("Содержимое архива (файлов: ${extracted.size}):\n")
        extracted.take(300).forEach { (rel, len) -> sb.append("- ").append(rel).append("  (").append(len).append(" байт)\n") }
        if (extracted.size > 300) sb.append("…и ещё ${extracted.size - 300}\n")

        var budget = 100_000
        var inlined = 0
        for ((rel, len) in extracted) {
            if (budget <= 0 || len == 0L) continue
            val f = File(dest, rel)
            val ext = rel.substringAfterLast('.', "").lowercase()
            val text: String = if (ext in Docs.EXT) {
                (Docs.text(f) ?: continue).take(40_000)
            } else {
                if (len > 30_000) continue
                val bytes = try { f.readBytes() } catch (e: Exception) { continue }
                if (bytes.any { it == 0.toByte() }) continue
                String(bytes, Charsets.UTF_8)
            }
            sb.append("\n--- ").append(rel).append(" ---\n").append(text).append('\n')
            budget -= text.length
            inlined++
        }
        if (inlined > 0) sb.append("\n(выше показано содержимое небольших текстовых файлов: $inlined)")
        val t = File(out, "text.txt")
        t.writeText(sb.toString())
        val rel = "uploads/" + dest.name + "/"
        return Attachment(
            name, "zip", textPath = t.path, ws = rel, size = size,
            note = "архив распакован в $rel, файлов: ${extracted.size}",
        )
    }

    /** Возвращает список (относительный путь, размер) или null, если архив не удалось прочитать. */
    private fun extractTo(zipFile: File, dest: File, cs: Charset): List<Pair<String, Long>>? {
        val root = dest.apply { mkdirs() }.canonicalFile
        val result = ArrayList<Pair<String, Long>>()
        var total = 0L
        ZipInputStream(zipFile.inputStream().buffered(), cs).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (result.size >= 2000) throw IllegalArgumentException("в архиве больше 2000 файлов")
                val parts = e.name.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
                if (parts.isEmpty()) continue
                val dirs = parts.dropLast(1).map { sanitize(it) }
                val parentDir = File(root, dirs.joinToString("/")).canonicalFile
                if (parentDir.path != root.path && !parentDir.path.startsWith(root.path + File.separator)) continue
                if (e.isDirectory) {
                    File(parentDir, sanitize(parts.last())).mkdirs()
                    continue
                }
                parentDir.mkdirs()
                val target = uniqueFile(parentDir, sanitize(parts.last()))
                var len = 0L
                target.outputStream().use { o ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val r = zip.read(buf)
                        if (r < 0) break
                        len += r
                        total += r
                        if (len > MAX_FILE || total > 2 * MAX_FILE) {
                            throw java.io.IOException("архив слишком большой после распаковки")
                        }
                        o.write(buf, 0, r)
                    }
                }
                result.add(target.relativeTo(root).path to len)
            }
        }
        return result
    }

    private fun renderImage(src: File, dst: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3200) sample *= 2
        var bmp = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return false

        val rotation = try {
            when (ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) {
            0f
        }
        val maxSide = 1600
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotation != 0f || scale < 1f) {
            val m = Matrix()
            if (scale < 1f) m.postScale(scale, scale)
            if (rotation != 0f) m.postRotate(rotation)
            val t = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (t !== bmp) bmp.recycle()
            bmp = t
        }
        dst.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp.recycle()
        return true
    }

    private fun renderPdf(f: File, out: File, name: String, ws: String, size: Long): Attachment? {
        val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = PdfRenderer(pfd)
            try {
                val total = renderer.pageCount
                if (total == 0) return null
                val n = minOf(total, MAX_PDF_PAGES)
                val paths = ArrayList<String>()
                for (i in 0 until n) {
                    val page = renderer.openPage(i)
                    try {
                        val w = 1200
                        val h = maxOf(1, w * page.height / page.width)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val jpg = File(out, "page${i + 1}.jpg")
                        jpg.outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 80, o) }
                        bmp.recycle()
                        paths.add(jpg.path)
                    } finally {
                        page.close()
                    }
                }
                val note = if (total > n) "страниц: $total, показаны первые $n" else "страниц: $total"
                return Attachment(name, "pdf", paths, ws = ws, size = size, note = note)
            } finally {
                renderer.close()
            }
        } finally {
            pfd.close()
        }
    }
}

/** Достаёт текст из офисных файлов (Word, PowerPoint, Excel, OpenDocument). */
object Docs {
    val EXT = setOf("docx", "pptx", "xlsx", "odt", "ods", "odp")

    private fun unescape(t: String) = t
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    private fun strip(xml: String) = unescape(xml.replace(Regex("<[^>]+>"), ""))

    private fun entry(z: java.util.zip.ZipFile, name: String): String? {
        val e = z.getEntry(name) ?: return null
        return z.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)
    }

    fun text(f: File): String? {
        val ext = f.name.substringAfterLast('.', "").lowercase()
        if (ext !in EXT) return null
        val out = try {
            java.util.zip.ZipFile(f).use { z ->
                when (ext) {
                    "docx" -> entry(z, "word/document.xml")?.let {
                        strip(it.replace("</w:p>", "\n").replace("<w:tab/>", "\t").replace(Regex("<w:br[^>]*/>"), "\n"))
                    }
                    "pptx" -> {
                        val slides = z.entries().toList()
                            .filter { Regex("ppt/slides/slide\\d+\\.xml").matches(it.name) }
                            .sortedBy { it.name.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
                        val sb = StringBuilder()
                        slides.forEachIndexed { i, e ->
                            val xml = z.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)
                            sb.append("--- Слайд ${i + 1} ---\n")
                            sb.append(strip(xml.replace("</a:p>", "\n"))).append("\n")
                        }
                        sb.toString()
                    }
                    "xlsx" -> entry(z, "xl/sharedStrings.xml")?.let { xml ->
                        Regex("(?s)<si>(.*?)</si>").findAll(xml).joinToString("\n") { strip(it.groupValues[1]) } +
                            "\n(показаны только текстовые ячейки)"
                    }
                    else -> entry(z, "content.xml")?.let {
                        strip(
                            it.replace(Regex("</text:(p|h)>"), "\n").replace("<text:tab/>", "\t")
                                .replace("</table:table-cell>", "\t").replace("</table:table-row>", "\n")
                        )
                    }
                }
            }
        } catch (e: Exception) {
            null
        }
        return out?.trim()?.ifEmpty { null }
    }
}
