package io.gitpush

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class ApiError(val code: Int, message: String) : Exception(message)
class NetError(message: String) : Exception(message)

data class Profile(val login: String, val id: Long, val name: String, val email: String)
data class Repo(val owner: String, val name: String, val priv: Boolean, val defaultBranch: String, val canPush: Boolean, val description: String) {
    val full: String get() = "$owner/$name"
}
class Resp(val code: Int, val body: String, val headers: Map<String, List<String>>)
class Validation(val profile: Profile, val scopes: String?, val writable: Int, val listed: Int)
class TreeInfo(val kinds: HashMap<String, String>, val truncated: Boolean)

object GitHub {
    private const val API = "https://api.github.com"

    private fun enc(path: String): String =
        path.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    fun call(token: String, method: String, path: String): Resp {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(API + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "GitFolderFilePush/1.0")
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val hs = HashMap<String, List<String>>()
            for ((k, v) in conn.headerFields) if (k != null) hs[k.lowercase()] = v
            return Resp(code, text, hs)
        } catch (e: UnknownHostException) {
            throw NetError("Cannot reach github.com. Check your internet connection.")
        } catch (e: SocketTimeoutException) {
            throw NetError("The connection to GitHub timed out. Try again.")
        } catch (e: SSLException) {
            throw NetError("Secure connection to GitHub failed: ${e.message}")
        } catch (e: IOException) {
            throw NetError("Network error: ${e.message}")
        } finally {
            conn?.disconnect()
        }
    }

    /** Throws ApiError for HTTP errors except the codes listed in [allow]. */
    private fun ok(r: Resp, vararg allow: Int): Resp {
        if (r.code < 400 || allow.contains(r.code)) return r
        var msg = "GitHub returned HTTP ${r.code}"
        try {
            msg = JSONObject(r.body).optString("message", msg)
        } catch (_: Exception) {
        }
        if (r.code == 401) msg = "GitHub rejected the token (401): $msg"
        if (r.code == 403 && r.headers["x-ratelimit-remaining"]?.firstOrNull() == "0") msg = "GitHub API rate limit reached. Try again later."
        throw ApiError(r.code, msg)
    }

    fun validate(token: String): Validation {
        val r = ok(call(token, "GET", "/user"))
        val j = JSONObject(r.body)
        val login = j.getString("login")
        val id = j.getLong("id")
        val name = j.optString("name", "").let { if (it.isBlank() || it == "null") login else it }
        val p = Profile(login, id, name, "$id+$login@users.noreply.github.com")
        val scopes = r.headers["x-oauth-scopes"]?.firstOrNull()
        val repos = page(token, 1)
        val writable = repos.count { it.canPush }
        if (scopes != null) {
            val set = scopes.split(",").map { it.trim() }
            if (!set.contains("repo") && !set.contains("public_repo"))
                throw ApiError(403, "This classic token has no 'repo' scope (scopes: ${scopes.ifBlank { "none" }}). Create one with the 'repo' scope.")
        } else if (writable == 0) {
            throw ApiError(403, "This fine-grained token cannot write to any repository. Grant it 'Contents: Read and write' on the repositories you want to push to.")
        }
        return Validation(p, scopes, writable, repos.size)
    }

    private fun page(token: String, n: Int): List<Repo> {
        val r = ok(call(token, "GET", "/user/repos?per_page=100&page=$n&sort=full_name&affiliation=owner,collaborator,organization_member"))
        val a = JSONArray(r.body)
        val out = ArrayList<Repo>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val perms = o.optJSONObject("permissions")
            out.add(
                Repo(
                    o.getJSONObject("owner").getString("login"), o.getString("name"), o.optBoolean("private"),
                    o.optString("default_branch", "main"), perms?.optBoolean("push", false) ?: false,
                    o.optString("description", "").let { if (it == "null") "" else it }
                )
            )
        }
        return out
    }

    fun listRepos(token: String, onPage: (Int) -> Unit): List<Repo> {
        val all = ArrayList<Repo>()
        var n = 1
        while (n <= 100) {
            val p = page(token, n)
            all.addAll(p)
            onPage(all.size)
            if (p.size < 100) break
            n++
        }
        return all
    }

    /** Commit SHA of a branch or null when it does not exist. */
    fun branchSha(token: String, repo: Repo, branch: String): String? {
        val r = ok(call(token, "GET", "/repos/${repo.owner}/${repo.name}/branches/${enc(branch)}"), 404, 409)
        if (r.code == 404 || r.code == 409) return null
        return JSONObject(r.body).getJSONObject("commit").getString("sha")
    }

    fun tree(token: String, repo: Repo, sha: String): TreeInfo {
        val r = ok(call(token, "GET", "/repos/${repo.owner}/${repo.name}/git/trees/$sha?recursive=1"))
        val j = JSONObject(r.body)
        val a = j.getJSONArray("tree")
        val kinds = HashMap<String, String>(a.length() * 2)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            kinds[o.getString("path")] = o.getString("type")
        }
        return TreeInfo(kinds, j.optBoolean("truncated", false))
    }

    /** "file", "dir" or null for a path at a given commit (used when the recursive tree was truncated). */
    fun pathKind(token: String, repo: Repo, sha: String, path: String): String? {
        val r = ok(call(token, "GET", "/repos/${repo.owner}/${repo.name}/contents/${enc(path)}?ref=$sha"), 404)
        if (r.code == 404) return null
        return if (r.body.trimStart().startsWith("[")) "dir" else "file"
    }
}
