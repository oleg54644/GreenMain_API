package ru.greenmain.chat

import android.content.Context
import android.util.Base64
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Git без установленного git: репозиторий скачивается архивом через API GitHub,
 * изменения отправляются одним коммитом через Git Data API, pull request — через REST.
 * Нужен токен GitHub (Настройки → GitHub) с правом repo.
 */
object GitHub {
    private const val API = "https://api.github.com"
    private const val META = ".gm_git.json"
    private const val MAX_FILE = 5_000_000L

    private fun token(ctx: Context): String {
        val t = Prefs(ctx).githubToken
        if (t.isBlank()) throw IllegalArgumentException("не задан токен GitHub: Настройки → GitHub")
        return t
    }

    private fun call(ctx: Context, method: String, path: String, body: JSONObject? = null): JSONObject {
        val b = body?.toString()?.toRequestBody(Net.JSON)
        val req = Request.Builder().url(if (path.startsWith("http")) path else API + path)
            .header("Authorization", "Bearer " + token(ctx))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "GreenMain")
            .method(method, if (method == "GET") null else (b ?: "".toRequestBody(Net.JSON)))
            .build()
        Net.client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = try { JSONObject(text).optString("message") } catch (e: Exception) { text.take(200) }
                throw IllegalArgumentException("GitHub ${r.code}: $msg")
            }
            return if (text.isBlank()) JSONObject() else try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        }
    }

    private fun blobSha(f: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob ${f.length()}\u0000".toByteArray())
        f.inputStream().use { s ->
            val buf = ByteArray(65536)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun localFiles(dir: File): Map<String, File> =
        dir.walkTopDown().filter { it.isFile && it.name != META && !it.relativeTo(dir).path.startsWith(".git/") }
            .associateBy { it.relativeTo(dir).path.replace(File.separatorChar, '/') }

    private fun loadMeta(dir: File): JSONObject {
        val m = File(dir, META)
        if (!m.isFile) throw IllegalArgumentException("папка ${dir.name} не клонирована через git_clone")
        return JSONObject(m.readText())
    }

    private fun repoDir(ws: File, name: String): File {
        val f = File(ws, name.trim().trimStart('/')).canonicalFile
        if (!f.path.startsWith(ws.canonicalPath + File.separator)) throw IllegalArgumentException("путь вне рабочей папки")
        return f
    }

    fun clone(ctx: Context, ws: File, repo: String, branch: String): String {
        if (!Regex("[\\w.-]+/[\\w.-]+").matches(repo)) throw IllegalArgumentException("репозиторий в формате владелец/имя")
        val info = call(ctx, "GET", "/repos/$repo")
        val br = branch.ifBlank { info.optString("default_branch", "main") }
        val dest = repoDir(ws, "repos/" + repo.substringAfter('/'))
        if (dest.exists()) dest.deleteRecursively()
        dest.mkdirs()
        val req = Request.Builder().url("$API/repos/$repo/zipball/$br")
            .header("Authorization", "Bearer " + token(ctx)).header("User-Agent", "GreenMain").build()
        var count = 0
        Net.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalArgumentException("GitHub ${r.code}: не удалось скачать $repo@$br")
            ZipInputStream(r.body!!.byteStream()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val rel = e.name.substringAfter('/', "")
                    if (rel.isEmpty() || count >= 5000) continue
                    val out = File(dest, rel).canonicalFile
                    if (!out.path.startsWith(dest.canonicalPath + File.separator)) continue
                    out.parentFile?.mkdirs()
                    out.outputStream().use { z.copyTo(it) }
                    count++
                }
            }
        }
        val tree = call(ctx, "GET", "/repos/$repo/git/trees/$br?recursive=1").optJSONArray("tree") ?: JSONArray()
        val files = JSONObject()
        for (i in 0 until tree.length()) {
            val t = tree.getJSONObject(i)
            if (t.optString("type") == "blob") files.put(t.getString("path"), t.getString("sha"))
        }
        File(dest, META).writeText(
            JSONObject().put("repo", repo).put("base", br).put("branch", br).put("files", files).toString()
        )
        return "Склонировано $repo (ветка $br), файлов: $count, папка: repos/${repo.substringAfter('/')}"
    }

    private data class Diff(val added: List<String>, val changed: List<String>, val deleted: List<String>)

    private fun diff(dir: File, meta: JSONObject): Diff {
        val base = meta.getJSONObject("files")
        val local = localFiles(dir)
        val added = mutableListOf<String>()
        val changed = mutableListOf<String>()
        for ((p, f) in local) {
            if (!base.has(p)) added += p else if (blobSha(f) != base.getString(p)) changed += p
        }
        val deleted = base.keys().asSequence().filter { it !in local }.toList()
        return Diff(added.sorted(), changed.sorted(), deleted.sorted())
    }

    fun status(ws: File, dirName: String): String {
        val dir = repoDir(ws, dirName)
        val meta = loadMeta(dir)
        val d = diff(dir, meta)
        if (d.added.isEmpty() && d.changed.isEmpty() && d.deleted.isEmpty()) {
            return "${meta.getString("repo")}@${meta.getString("branch")}: изменений нет"
        }
        return buildString {
            append("${meta.getString("repo")}@${meta.getString("branch")}\n")
            d.added.forEach { append("новый: $it\n") }
            d.changed.forEach { append("изменён: $it\n") }
            d.deleted.forEach { append("удалён: $it\n") }
        }.trim()
    }

    fun commit(ctx: Context, ws: File, dirName: String, message: String, newBranch: String): String {
        if (message.isBlank()) throw IllegalArgumentException("нужно сообщение коммита")
        val dir = repoDir(ws, dirName)
        val meta = loadMeta(dir)
        val repo = meta.getString("repo")
        val cur = meta.getString("branch")
        val d = diff(dir, meta)
        if (d.added.isEmpty() && d.changed.isEmpty() && d.deleted.isEmpty()) return "Нет изменений для коммита"
        val local = localFiles(dir)
        val head = call(ctx, "GET", "/repos/$repo/git/ref/heads/$cur").getJSONObject("object").getString("sha")
        val baseTree = call(ctx, "GET", "/repos/$repo/git/commits/$head").getJSONObject("tree").getString("sha")
        val entries = JSONArray()
        for (p in d.added + d.changed) {
            val f = local.getValue(p)
            if (f.length() > MAX_FILE) throw IllegalArgumentException("файл $p больше 5 МБ")
            val blob = call(
                ctx, "POST", "/repos/$repo/git/blobs",
                JSONObject().put("content", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)).put("encoding", "base64"),
            ).getString("sha")
            entries.put(JSONObject().put("path", p).put("mode", "100644").put("type", "blob").put("sha", blob))
        }
        for (p in d.deleted) {
            entries.put(JSONObject().put("path", p).put("mode", "100644").put("type", "blob").put("sha", JSONObject.NULL))
        }
        val tree = call(
            ctx, "POST", "/repos/$repo/git/trees",
            JSONObject().put("base_tree", baseTree).put("tree", entries),
        ).getString("sha")
        val commit = call(
            ctx, "POST", "/repos/$repo/git/commits",
            JSONObject().put("message", message).put("tree", tree).put("parents", JSONArray().put(head)),
        ).getString("sha")
        val target = newBranch.ifBlank { cur }
        if (target != cur) {
            call(ctx, "POST", "/repos/$repo/git/refs", JSONObject().put("ref", "refs/heads/$target").put("sha", commit))
        } else {
            call(ctx, "PATCH", "/repos/$repo/git/refs/heads/$cur", JSONObject().put("sha", commit))
        }
        // Новая база = то, что сейчас лежит локально.
        val files = JSONObject()
        for ((p, f) in local) files.put(p, blobSha(f))
        meta.put("files", files).put("branch", target)
        File(dir, META).writeText(meta.toString())
        return "Коммит ${commit.take(7)} отправлен в $repo, ветка $target " +
            "(новых: ${d.added.size}, изменённых: ${d.changed.size}, удалённых: ${d.deleted.size})"
    }

    fun pullRequest(ctx: Context, ws: File, dirName: String, title: String, body: String): String {
        val meta = loadMeta(repoDir(ws, dirName))
        val repo = meta.getString("repo")
        val head = meta.getString("branch")
        val base = meta.getString("base")
        if (head == base) throw IllegalArgumentException("сначала сделайте git_commit в новую ветку (параметр branch)")
        val r = call(
            ctx, "POST", "/repos/$repo/pulls",
            JSONObject().put("title", title).put("head", head).put("base", base).put("body", body),
        )
        return "Pull request создан: ${r.optString("html_url")}"
    }
}
