package io.gitpush

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process as AProcess
import android.system.Os
import android.system.OsConstants
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class Check(val name: String, val ok: Boolean, val detail: String)
class ExecResult(val code: Int, val output: String)

/**
 * Bundled ARM64 runtime (Git, Python, pip, requests, Nano, Bash, CA bundle).
 * The runtime lives in /data/data/io.gitpush/files/usr: the package id has exactly the same length as
 * "com.termux", so every hard-coded prefix inside the binaries was rewritten at build time.
 */
object RT {
    const val FILES = "/data/data/io.gitpush/files"
    const val PREFIX = "$FILES/usr"
    const val HOME = "$FILES/home"
    const val TMP = "$PREFIX/tmp"
    const val BIN = "$PREFIX/bin"
    const val GIT = "$PREFIX/bin/git"
    const val PY = "$PREFIX/bin/python3"
    const val ASSET = "gfp_runtime.zip"
    const val CRED_SOCKET = "io.gitpush.cred"
    private const val MANIFEST = "GFP_MANIFEST.txt"
    private const val MODE_EXEC = 493 // 0755
    private const val MODE_FILE = 420 // 0644

    fun pathsOk(ctx: Context): Boolean = try {
        File(FILES).canonicalPath == ctx.filesDir.canonicalPath
    } catch (e: Exception) {
        false
    }

    private fun version(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()

    fun isInstalled(ctx: Context): Boolean {
        val mark = File("$PREFIX/.gfp_version")
        return mark.exists() && mark.readText().trim() == version(ctx) && File(GIT).exists() && File(PY).exists()
    }

    fun rmrf(f: File) {
        val st = try {
            Os.lstat(f.path)
        } catch (e: Exception) {
            return
        }
        if (OsConstants.S_ISDIR(st.st_mode)) f.list()?.forEach { rmrf(File(f, it)) }
        f.delete()
    }

    /** Extracts the runtime ZIP from assets. onProgress(percent, message). */
    fun install(ctx: Context, onProgress: (Int, String) -> Unit) {
        val root = File(FILES)
        rmrf(File(PREFIX))
        root.mkdirs()
        val exec = HashSet<String>()
        val links = ArrayList<Pair<String, String>>()
        var total = 1
        var done = 0
        ZipInputStream(BufferedInputStream(ctx.assets.open(ASSET), 1 shl 16)).use { zin ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val e = zin.nextEntry ?: break
                val name = e.name
                if (name == MANIFEST) {
                    zin.readBytes().toString(Charsets.UTF_8).lineSequence().forEach { ln ->
                        when {
                            ln.startsWith("COUNT ") -> total = ln.substring(6).trim().toIntOrNull() ?: 1
                            ln.startsWith("X ") -> exec.add(ln.substring(2))
                            ln.startsWith("L ") -> {
                                val t = ln.substring(2).split("\t")
                                if (t.size == 2) links.add(t[0] to t[1])
                            }
                        }
                    }
                    continue
                }
                if (name.startsWith("/") || name.split("/").any { it == ".." }) throw IOException("Unsafe path in runtime: $name")
                val out = File(root, name)
                if (e.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                FileOutputStream(out).use { fo ->
                    while (true) {
                        val n = zin.read(buf)
                        if (n < 0) break
                        fo.write(buf, 0, n)
                    }
                }
                Os.chmod(out.path, if (exec.contains(name)) MODE_EXEC else MODE_FILE)
                done++
                if (done % 150 == 0) onProgress(minOf(97, done * 97 / total), "Installing runtime… $done / $total files")
            }
        }
        onProgress(98, "Linking runtime…")
        for ((path, target) in links) {
            val lf = File(root, path)
            lf.parentFile?.mkdirs()
            rmrf(lf)
            Os.symlink(target, lf.path)
        }
        File("$PREFIX/.gfp_version").writeText(version(ctx))
        onProgress(100, "Runtime ready")
    }

    /** Home dir, tmp dir and shell rc stub. Safe to call on every start. */
    fun prepare() {
        File(HOME).mkdirs()
        File(TMP).mkdirs()
        val rc = File(HOME, ".bashrc")
        if (!rc.exists()) rc.writeText("[ -f \"$PREFIX/etc/gfp/bashrc\" ] && . \"$PREFIX/etc/gfp/bashrc\"\n")
        val prof = File(HOME, ".bash_profile")
        if (!prof.exists()) prof.writeText("[ -f \"\$HOME/.bashrc\" ] && . \"\$HOME/.bashrc\"\n")
    }

    fun writeGitConfig(p: Profile) {
        fun clean(s: String) = s.filter { it.code >= 32 && it != '"' && it != '\\' }.trim()
        val name = clean(p.name).ifEmpty { clean(p.login) }
        File(HOME, ".gitconfig").writeText(
            "[user]\n\tname = $name\n\temail = ${clean(p.email)}\n" +
                "[credential]\n\thelper = $BIN/git-credential-gfp\n" +
                "[init]\n\tdefaultBranch = main\n" +
                "[http]\n\tsslCAInfo = $PREFIX/etc/tls/cert.pem\n" +
                "[core]\n\tquotepath = false\n"
        )
    }

    fun envMap(terminal: Boolean): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        m["HOME"] = HOME
        m["PREFIX"] = PREFIX
        m["TMPDIR"] = TMP
        m["PATH"] = "$BIN:/system/bin:/system/xbin"
        m["LANG"] = "en_US.UTF-8"
        m["TERM"] = "xterm-256color"
        m["COLORTERM"] = "truecolor"
        m["SHELL"] = "$BIN/bash"
        m["TERMINFO"] = "$PREFIX/share/terminfo"
        m["SSL_CERT_FILE"] = "$PREFIX/etc/tls/cert.pem"
        m["GIT_EXEC_PATH"] = "$PREFIX/libexec/git-core"
        m["GIT_TEMPLATE_DIR"] = "$PREFIX/share/git-core/templates"
        m["ANDROID_ROOT"] = "/system"
        m["ANDROID_DATA"] = "/data"
        m["EXTERNAL_STORAGE"] = "/sdcard"
        m["PYTHONIOENCODING"] = "utf-8"
        if (!terminal) {
            m["GIT_PAGER"] = "cat"
            m["GIT_TERMINAL_PROMPT"] = "0"
            m["GIT_LITERAL_PATHSPECS"] = "1"
        }
        return m
    }

    fun terminalEnv(): Array<String> = envMap(true).map { "${it.key}=${it.value}" }.toTypedArray()

    fun selfCheck(): List<Check> {
        val out = ArrayList<Check>()
        fun run(name: String, vararg cmd: String, pick: (String) -> String = { it.lineSequence().firstOrNull { l -> l.isNotBlank() } ?: "" }) {
            try {
                val r = Exec.run(cmd.toList(), File(HOME), envMap(false), timeoutMs = 60000)
                out.add(Check(name, r.code == 0, if (r.code == 0) pick(r.output).trim() else r.output.trim().takeLast(400).ifEmpty { "exit ${r.code}" }))
            } catch (e: Exception) {
                out.add(Check(name, false, e.message ?: e.toString()))
            }
        }
        run("Git (bundled ARM64)", GIT, "--version")
        out.add(
            Check(
                "Git HTTPS transport",
                File("$PREFIX/libexec/git-core/git-remote-https").exists() && File("$PREFIX/etc/tls/cert.pem").exists(),
                "git-remote-https + CA bundle"
            )
        )
        run("Python (embedded)", PY, "-c", "import sys,ssl,sqlite3,json,zlib,hashlib;print('Python '+sys.version.split()[0]+' | '+ssl.OPENSSL_VERSION)")
        run("requests + TLS verify", PY, "-c", "import requests,certifi,ssl,os;assert os.path.exists(certifi.where());assert ssl.create_default_context().verify_mode==ssl.CERT_REQUIRED;print('requests '+requests.__version__+' (certificate verification ON)')")
        run("pip", PY, "-m", "pip", "--version", pick = { it.trim().split(" from ")[0] })
        run("Nano editor", "$BIN/nano", "--version")
        run("Bash shell", "$BIN/bash", "--version")
        return out
    }
}

object Exec {
    fun run(
        cmd: List<String>,
        cwd: File,
        env: Map<String, String>,
        stdin: ByteArray? = null,
        timeoutMs: Long = 0,
        onProc: ((Process) -> Unit)? = null,
        onLine: ((String) -> Unit)? = null
    ): ExecResult {
        val pb = ProcessBuilder(cmd).directory(cwd).redirectErrorStream(true)
        val e = pb.environment()
        e.clear()
        e.putAll(env)
        val p = pb.start()
        onProc?.invoke(p)
        if (stdin != null) {
            Thread {
                try {
                    p.outputStream.use { it.write(stdin) }
                } catch (_: IOException) {
                }
            }.start()
        } else {
            try {
                p.outputStream.close()
            } catch (_: IOException) {
            }
        }
        var timedOut = false
        if (timeoutMs > 0) {
            Thread {
                try {
                    if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                        timedOut = true
                        p.destroyForcibly()
                    }
                } catch (_: InterruptedException) {
                }
            }.apply { isDaemon = true }.start()
        }
        val tail = ArrayDeque<String>()
        fun emit(s: String) {
            tail.addLast(s)
            if (tail.size > 400) tail.removeFirst()
            onLine?.invoke(s)
        }
        val reader = InputStreamReader(p.inputStream, Charsets.UTF_8)
        val buf = CharArray(4096)
        val line = StringBuilder()
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            for (i in 0 until n) {
                val ch = buf[i]
                if (ch == '\n' || ch == '\r') {
                    if (line.isNotEmpty()) {
                        emit(line.toString())
                        line.setLength(0)
                    }
                } else line.append(ch)
            }
        }
        if (line.isNotEmpty()) emit(line.toString())
        val code = p.waitFor()
        if (timedOut) {
            tail.addLast("[timed out]")
            return ExecResult(-9, tail.joinToString("\n"))
        }
        return ExecResult(code, tail.joinToString("\n"))
    }
}

/**
 * Serves the PAT to the bundled `git-credential-gfp` helper over an abstract UNIX socket.
 * Only processes of this app's UID are answered, only for github.com. The token never touches disk or env.
 */
object CredentialServer {
    @Volatile private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        Thread {
            try {
                val server = LocalServerSocket(RT.CRED_SOCKET)
                while (true) {
                    val s = server.accept()
                    Thread { handle(app, s) }.apply { isDaemon = true }.start()
                }
            } catch (e: Exception) {
                started = false
            }
        }.apply {
            isDaemon = true
            name = "gfp-credential-server"
        }.start()
    }

    private fun handle(app: Context, s: LocalSocket) {
        try {
            s.soTimeout = 5000
            if (s.peerCredentials.uid != AProcess.myUid()) return
            val req = s.inputStream.bufferedReader().readLine() ?: return
            if (req.trim() != "GET github.com") return
            val token = TokenStore.get(app) ?: return
            val login = TokenStore.profile(app)?.login ?: "x-access-token"
            s.outputStream.write("username=$login\npassword=$token\n".toByteArray(Charsets.UTF_8))
            s.outputStream.flush()
        } catch (_: Exception) {
        } finally {
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }
}
