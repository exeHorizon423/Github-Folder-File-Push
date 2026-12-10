package io.gitpush

import android.content.Context
import android.util.Base64
import java.io.File
import java.io.IOException

enum class Decision { SKIP, REPLACE }

class Conflict(val path: String, val kind: Kind) {
    enum class Kind { FILE_EXISTS, DIR_EXISTS_AT_PATH, PARENT_IS_FILE }
    val fileName: String get() = path.substringAfterLast('/')
}

class Target(val emptyRepo: Boolean, val branchExists: Boolean, val baseBranch: String, val conflicts: List<Conflict>, val usedContentsApi: Boolean)

class PushResult(
    val ok: Boolean,
    val cancelled: Boolean,
    val headline: String,
    val details: String,
    val pushed: Int = 0,
    val replaced: Int = 0,
    val skipped: Int = 0,
    val tooLarge: Int = 0,
    val failed: Int = 0,
    val commit: String? = null,
    val verified: Boolean = false
)

interface PushListener {
    fun status(s: String)
    fun log(s: String, level: Int = 0) // 0 info, 1 ok, 2 warn, 3 error
    fun progress(done: Int, total: Int)
}

object PushEngine {
    const val MAX_FILE = 100L * 1024 * 1024
    const val WARN_FILE = 50L * 1024 * 1024

    /** REST pre-flight: finds which selected paths already exist in the destination branch. */
    fun inspect(token: String, repo: Repo, branch: String, files: List<Item>, cancelled: () -> Boolean): Target {
        var sha = GitHub.branchSha(token, repo, branch)
        val exists = sha != null
        var base = branch
        if (sha == null && branch != repo.defaultBranch) {
            sha = GitHub.branchSha(token, repo, repo.defaultBranch)
            base = repo.defaultBranch
        }
        if (sha == null) return Target(true, false, repo.defaultBranch, emptyList(), false)
        val tree = GitHub.tree(token, repo, sha)
        val out = ArrayList<Conflict>()
        if (!tree.truncated) {
            for (f in files) {
                when (tree.kinds[f.path]) {
                    "blob" -> out.add(Conflict(f.path, Conflict.Kind.FILE_EXISTS))
                    "tree", "commit" -> out.add(Conflict(f.path, Conflict.Kind.DIR_EXISTS_AT_PATH))
                    else -> {
                        var i = f.path.indexOf('/')
                        while (i > 0) {
                            if (tree.kinds[f.path.substring(0, i)] == "blob") {
                                out.add(Conflict(f.path, Conflict.Kind.PARENT_IS_FILE))
                                break
                            }
                            i = f.path.indexOf('/', i + 1)
                        }
                    }
                }
            }
            return Target(false, exists, base, out, false)
        }
        // Very large repository: the recursive tree is truncated, ask the Contents API per path.
        for (f in files) {
            if (cancelled()) break
            when (GitHub.pathKind(token, repo, sha, f.path)) {
                "file" -> out.add(Conflict(f.path, Conflict.Kind.FILE_EXISTS))
                "dir" -> out.add(Conflict(f.path, Conflict.Kind.DIR_EXISTS_AT_PATH))
            }
        }
        return Target(false, exists, base, out, true)
    }
}

/** Runs the real Git workflow: clone/init -> copy files keeping folders -> git add -> git commit -> git push. */
class PushJob(
    private val ctx: Context,
    private val repo: Repo,
    private val branch: String,
    private val message: String,
    private val files: List<Item>,
    private val decisions: Map<String, Decision>,
    private val target: Target,
    private val profile: Profile,
    private val l: PushListener
) {
    @Volatile private var cancelled = false
    @Volatile private var proc: Process? = null

    fun cancel() {
        cancelled = true
        proc?.destroyForcibly()
    }

    private val url = "https://github.com/${repo.owner}/${repo.name}.git"
    private val progressRx = Regex("\\d+%")

    private fun env(token: String): Map<String, String> {
        val m = RT.envMap(false)
        val b64 = Base64.encodeToString("x-access-token:$token".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        m["GIT_CONFIG_COUNT"] = "1"
        m["GIT_CONFIG_KEY_0"] = "http.https://github.com/.extraheader"
        m["GIT_CONFIG_VALUE_0"] = "AUTHORIZATION: basic $b64"
        return m
    }

    private fun git(token: String, cwd: File, vararg args: String, stdin: ByteArray? = null): ExecResult {
        val cmd = ArrayList<String>()
        cmd.add(RT.GIT)
        cmd.addAll(
            listOf(
                "-c", "credential.helper=", "-c", "core.filemode=false", "-c", "core.autocrlf=false", "-c", "core.quotepath=false",
                "-c", "http.postBuffer=524288000", "-c", "user.name=${profile.name}", "-c", "user.email=${profile.email}",
                "-c", "advice.detachedHead=false"
            )
        )
        cmd.addAll(args)
        return Exec.run(cmd, cwd, env(token), stdin, 0, { proc = it }) { line ->
            if (progressRx.containsMatchIn(line)) l.status(line.take(120)) else l.log(line.take(300))
        }
    }

    private fun explain(out: String): String {
        val o = out.lowercase()
        return when {
            "authentication failed" in o || "invalid username or password" in o || "bad credentials" in o || "could not read username" in o ->
                "AUTHENTICATION ERROR: GitHub rejected the token. Use Account > Replace token on the dashboard."
            "could not resolve host" in o || "failed to connect" in o || "connection timed out" in o || "connection reset" in o ||
                "network is unreachable" in o || "ssl" in o && "unable to access" in o || "rpc failed" in o ->
                "NETWORK ERROR: the connection to GitHub failed or dropped. Check your connection and retry."
            "gh013" in o || "repository rule violations" in o || "push cannot contain secrets" in o ->
                "REJECTED BY GITHUB RULES: a repository rule or secret-scanning protection blocked this push."
            "exceeds github's file size limit" in o || "gh001" in o || "large files detected" in o ->
                "FILE TOO LARGE: GitHub blocks files over 100 MB (use Git LFS for those)."
            "non-fast-forward" in o || "fetch first" in o || "[rejected]" in o ->
                "REMOTE CHANGED: someone pushed to this branch during the upload. Retry the push."
            "permission to" in o && "denied" in o || "returned error: 403" in o || "write access to repository not granted" in o ->
                "PERMISSION DENIED: this token has no write access to ${repo.full}."
            "returned error: 404" in o || "repository not found" in o ->
                "REPOSITORY NOT FOUND or the token cannot see it."
            else -> "GIT ERROR: " + out.lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" | ")
        }
    }

    fun run(): PushResult {
        val token = TokenStore.get(ctx) ?: return PushResult(false, false, "NOT SIGNED IN", "The saved token is missing. Sign in again.")
        val work = File(ctx.filesDir, "work/${repo.name}-${System.currentTimeMillis()}")
        var skipped = 0
        var tooLarge = 0
        var failed = 0
        var replaced = 0
        val copied = ArrayList<Item>()
        val failures = ArrayList<String>()
        try {
            work.parentFile?.mkdirs()
            // ---- 1. clone or init -------------------------------------------------
            l.status("Preparing repository…")
            if (target.emptyRepo) {
                l.log("Repository is empty: creating the first commit on '$branch'", 0)
                work.mkdirs()
                var r = git(token, work, "init", "-q")
                if (r.code != 0) return fail(explain(r.output), r.output)
                r = git(token, work, "remote", "add", "origin", url)
                if (r.code != 0) return fail(explain(r.output), r.output)
                r = git(token, work, "symbolic-ref", "HEAD", "refs/heads/$branch")
                if (r.code != 0) return fail(explain(r.output), r.output)
            } else {
                val from = if (target.branchExists) branch else target.baseBranch
                l.log("Cloning $from (shallow) …", 0)
                val r = git(token, work.parentFile!!, "clone", "--depth", "1", "--single-branch", "--branch", from, "--progress", url, work.name)
                if (cancelled) return cancelledResult(false)
                if (r.code != 0) return fail(explain(r.output), r.output)
                if (!target.branchExists) {
                    val b = git(token, work, "checkout", "-b", branch)
                    if (b.code != 0) return fail(explain(b.output), b.output)
                    l.log("Created new branch '$branch' from '$from'", 1)
                }
            }
            if (cancelled) return cancelledResult(false)

            // ---- 2. copy files, preserving every relative path --------------------
            val total = files.size
            var done = 0
            l.status("Copying files with their folders…")
            for (f in files) {
                if (cancelled) return cancelledResult(false)
                done++
                l.progress(done, total)
                val dec = decisions[f.path]
                if (dec == Decision.SKIP) {
                    skipped++
                    l.log("SKIP (kept repository version): ${f.path}", 2)
                    continue
                }
                if (f.size > PushEngine.MAX_FILE) {
                    tooLarge++
                    l.log("TOO LARGE (>100 MB, GitHub limit): ${f.path}", 3)
                    continue
                }
                if (f.size > PushEngine.WARN_FILE) l.log("Large file (>50 MB): ${f.path}", 2)
                val dest = File(work, f.path)
                try {
                    if (dest.exists() && dec != Decision.REPLACE) {
                        skipped++
                        l.log("SKIP (appeared in repository meanwhile): ${f.path}", 2)
                        continue
                    }
                    val existed = dest.exists()
                    dest.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("cannot create folder ${it.name}") }
                    if (dest.isDirectory) throw IOException("a folder with this name exists in the repository")
                    if (f.virtual || (f.uri == null && f.file == null)) dest.writeBytes(ByteArray(0))
                    else if (f.file != null) Saf.copyFile(f.file, dest, PushEngine.MAX_FILE) { cancelled }
                    else Saf.copy(ctx, f.uri!!, dest, PushEngine.MAX_FILE) { cancelled }
                    copied.add(f)
                    if (existed) replaced++
                } catch (e: IOException) {
                    dest.delete()
                    when (e.message) {
                        "cancelled" -> return cancelledResult(false)
                        "too large" -> {
                            tooLarge++
                            l.log("TOO LARGE (>100 MB, GitHub limit): ${f.path}", 3)
                        }
                        else -> {
                            failed++
                            failures.add(f.path)
                            l.log("FAILED to copy ${f.path}: ${e.message}", 3)
                        }
                    }
                }
            }
            if (copied.isEmpty()) {
                val why = "Nothing to push: $skipped skipped, $tooLarge too large, $failed failed."
                return PushResult(failed == 0, false, "NOTHING PUSHED", why, 0, 0, skipped, tooLarge, failed)
            }

            // ---- 3. git add (literal pathspecs, forced so .gitignore never hides a chosen file) -----
            l.status("git add (${copied.size} files)…")
            val list = copied.joinToString("\u0000", postfix = "\u0000") { it.path }.toByteArray(Charsets.UTF_8)
            val add = git(token, work, "add", "--force", "--pathspec-from-file=-", "--pathspec-file-nul", stdin = list)
            if (cancelled) return cancelledResult(false)
            if (add.code != 0) return fail(explain(add.output), add.output)
            val diff = git(token, work, "diff", "--cached", "--quiet")
            if (diff.code == 0) {
                return PushResult(true, false, "NO CHANGES", "All selected files are already identical in ${repo.full}@$branch. Nothing was committed.", 0, 0, skipped + copied.size, tooLarge, failed)
            }

            // ---- 4. commit ----------------------------------------------------------
            l.status("git commit…")
            val commit = git(token, work, "commit", "-q", "-m", message)
            if (commit.code != 0) return fail(explain(commit.output), commit.output)
            val head = git(token, work, "rev-parse", "HEAD").output.trim().lines().lastOrNull().orEmpty()
            l.log("Committed ${head.take(7)}", 1)
            if (cancelled) return cancelledResult(false)

            // ---- 5. push ----------------------------------------------------------
            l.status("git push to ${repo.full}:$branch …")
            l.progress(0, 0)
            val push = git(token, work, "push", "--progress", "origin", "HEAD:refs/heads/$branch")
            if (cancelled) return cancelledResult(true, head)
            if (push.code != 0) return fail(explain(push.output), push.output)

            // ---- 6. verify on GitHub -------------------------------------------------
            l.status("Verifying on GitHub…")
            var verified = false
            try {
                val remote = GitHub.branchSha(token, repo, branch)
                verified = remote != null && remote == head
            } catch (_: Exception) {
            }
            val n = copied.size
            val summary = "$n file(s) pushed (${replaced} replaced), $skipped skipped, $tooLarge too large, $failed failed.\n" +
                "Commit ${head.take(7)} on ${repo.full}:$branch" + if (verified) " (verified on GitHub)." else " (could not verify via API)."
            val partial = failed > 0 || tooLarge > 0
            return PushResult(
                true, false, if (partial) "PUSHED WITH WARNINGS" else "PUSH SUCCESSFUL",
                summary + if (failures.isNotEmpty()) "\nFailed: " + failures.take(10).joinToString(", ") else "",
                n, replaced, skipped, tooLarge, failed, head, verified
            )
        } catch (e: NetError) {
            return PushResult(false, false, "NETWORK ERROR", e.message ?: "Network failure")
        } catch (e: IOException) {
            return PushResult(false, false, "FAILED", e.message ?: e.toString())
        } finally {
            RT.rmrf(work)
        }
    }

    private fun fail(headline: String, raw: String) = PushResult(false, false, "PUSH FAILED", headline + "\n\n" + raw.lines().filter { it.isNotBlank() }.takeLast(8).joinToString("\n"))

    private fun cancelledResult(afterCommit: Boolean, head: String = ""): PushResult {
        if (!afterCommit) return PushResult(false, true, "CANCELLED", "Upload cancelled. Nothing was pushed to GitHub.")
        val token = TokenStore.get(ctx)
        val remote = try {
            if (token != null) GitHub.branchSha(token, repo, branch) else null
        } catch (_: Exception) {
            null
        }
        return if (remote != null && remote == head)
            PushResult(true, false, "PUSH SUCCESSFUL", "The cancel arrived after GitHub had accepted the push. Commit ${head.take(7)} is on ${repo.full}:$branch.", commit = head, verified = true)
        else PushResult(false, true, "CANCELLED", "Upload cancelled during push. GitHub shows no new commit on $branch.")
    }
}
