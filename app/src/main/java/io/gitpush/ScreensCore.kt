package io.gitpush

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

internal fun MainActivity.page(content: View, scroll: Boolean = true): View {
    val root = vbox(18)
    root.setBackgroundColor(C.BG)
    root.addView(content, lp(MATCH, if (scroll) WRAP else MATCH))
    return if (scroll) ScrollView(this).apply {
        setBackgroundColor(C.BG)
        isFillViewport = true
        addView(root)
    } else root
}

/** Installs the bundled runtime on first launch (or after an update) and runs a real self-check. */
class BootScreen(act: MainActivity) : Screen(act) {
    private var started = false
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var log: TextView
    private lateinit var actions: LinearLayout

    override fun build(): View {
        val col = act.vbox(0)
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(act.spacer(40))
        col.addView(act.text("GIT FOLDER & FILE PUSH", 22f, C.GREEN, true, true))
        col.addView(act.text("ARM64 · bundled Git · Python · requests · Nano", 12f, C.MUTED), act.lp(top = 6))
        status = act.text("Starting…", 14f)
        col.addView(status, act.lp(top = 40))
        bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = false }
        col.addView(bar, act.lp(top = 10))
        log = act.text("", 12f, C.TEXT, mono = true)
        col.addView(log, act.lp(top = 20))
        actions = act.vbox(0)
        col.addView(actions, act.lp(top = 16))
        if (!started) {
            started = true
            thread { boot() }
        }
        return act.page(col)
    }

    private fun post(f: () -> Unit) = act.ui.post { f() }

    private fun boot() {
        try {
            if (!RT.pathsOk(act)) {
                post {
                    status.text = "Unsupported profile"
                    log.text = "The app data directory is not /data/data/io.gitpush (secondary user / work profile).\nThe bundled runtime needs the primary user."
                    log.setTextColor(C.RED)
                }
                return
            }
            if (!RT.isInstalled(act)) {
                post { status.text = "Installing runtime (first launch only)…" }
                RT.install(act) { pct, msg -> post { bar.progress = pct; status.text = msg } }
            }
            RT.prepare()
            post { status.text = "Verifying Git, Python, requests and Nano…"; bar.progress = 100 }
            val checks = RT.selfCheck()
            val sb = StringBuilder()
            for (c in checks) sb.append(if (c.ok) "✓ " else "✗ ").append(c.name).append("\n    ").append(c.detail).append("\n")
            val allOk = checks.all { it.ok }
            post {
                log.text = sb.toString()
                if (allOk) {
                    status.text = "Runtime verified"
                    act.ui.postDelayed({ next() }, 900)
                } else {
                    status.text = "Runtime check failed"
                    status.setTextColor(C.RED)
                    actions.addView(act.button("RETRY SETUP", C.AMBER) {
                        thread {
                            RT.rmrf(java.io.File(RT.PREFIX))
                            post { act.reset(BootScreen(act)) }
                        }
                    }, act.lp())
                    actions.addView(act.ghostButton("CONTINUE ANYWAY") { next() }, act.lp(top = 8))
                }
            }
        } catch (e: Throwable) {
            post {
                status.text = "Setup failed"
                status.setTextColor(C.RED)
                log.text = e.toString()
                actions.addView(act.button("RETRY SETUP", C.AMBER) {
                    thread {
                        RT.rmrf(java.io.File(RT.PREFIX))
                        post { act.reset(BootScreen(act)) }
                    }
                }, act.lp())
            }
        }
    }

    private fun next() {
        if (TokenStore.has(act) && TokenStore.get(act) != null) act.reset(DashboardScreen(act)) else act.reset(LoginScreen(act, false))
    }
}

class LoginScreen(act: MainActivity, private val replacing: Boolean) : Screen(act) {
    override fun build(): View {
        val col = act.vbox(0)
        col.addView(act.spacer(24))
        col.addView(act.text("GIT FOLDER & FILE PUSH", 20f, C.GREEN, true, true))
        col.addView(act.text(if (replacing) "Replace GitHub token" else "Sign in with a GitHub token", 16f, C.TEXT, true), act.lp(top = 18))
        col.addView(
            act.text(
                "Paste a Personal Access Token. Classic tokens need the 'repo' scope; fine-grained tokens need 'Contents: Read and write' on the target repositories.",
                13f, C.MUTED
            ), act.lp(top = 6)
        )
        val field: EditText = act.input("ghp_… or github_pat_…", password = true, mono = true)
        col.addView(field, act.lp(top = 18))
        val msg = act.text("", 13f, C.MUTED)
        val bar = ProgressBar(act).apply { visibility = View.GONE }
        lateinit var go: Button
        go = act.button("VALIDATE & SAVE") {
            val tok = field.text.toString().trim()
            if (tok.length < 20) {
                msg.setTextColor(C.RED)
                msg.text = "That does not look like a GitHub token."
                return@button
            }
            go.isEnabled = false
            bar.visibility = View.VISIBLE
            msg.setTextColor(C.MUTED)
            msg.text = "Validating token and repository access…"
            thread {
                try {
                    val v = GitHub.validate(tok)
                    TokenStore.save(act, tok, v.profile)
                    RT.writeGitConfig(v.profile)
                    act.ui.post {
                        field.setText("")
                        act.toast("Signed in as @${v.profile.login} · ${v.writable} writable repos")
                        act.reset(DashboardScreen(act))
                    }
                } catch (e: Exception) {
                    act.ui.post {
                        go.isEnabled = true
                        bar.visibility = View.GONE
                        msg.setTextColor(C.RED)
                        msg.text = e.message ?: e.toString()
                    }
                }
            }
        }
        col.addView(go, act.lp(top = 14))
        col.addView(bar, act.lp(top = 8))
        col.addView(msg, act.lp(top = 8))
        col.addView(
            act.ghostButton("Create a token on GitHub") {
                try {
                    act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/tokens/new?scopes=repo&description=Git%20Folder%20%26%20File%20Push")))
                } catch (_: Exception) {
                }
            }, act.lp(top = 14)
        )
        val perm = act.card()
        perm.addView(act.text("PERMISSIONS", 11f, C.GREEN, true, true))
        perm.addView(
            act.text(
                "INTERNET (granted at install). Storage access (all files) is requested only when you open Direct Folder & File Push, so you can browse internal storage directly, including hidden folders such as .github. The token is encrypted with AES-256-GCM using a key held in the Android Keystore; it is never stored or logged in plain text.",
                12f, C.MUTED
            ), act.lp(top = 6)
        )
        col.addView(perm, act.lp(top = 22))
        if (replacing) col.addView(act.ghostButton("Cancel") { act.back() }, act.lp(top = 14))
        return act.page(col)
    }

    override fun onBack(): Boolean = !replacing
}

class DashboardScreen(act: MainActivity) : Screen(act) {
    override fun build(): View {
        val p = TokenStore.profile(act)
        val col = act.vbox(0)
        col.addView(act.spacer(16))
        col.addView(act.text("GIT FOLDER & FILE PUSH", 20f, C.GREEN, true, true))
        col.addView(act.text("Signed in as @${p?.login ?: "?"}", 13f, C.MUTED), act.lp(top = 4))

        fun tile(title: String, sub: String, color: Int, onClick: () -> Unit): View {
            val c = act.vbox(20)
            c.background = act.box(C.SURFACE, 16, color)
            c.addView(act.text(title, 18f, color, true, true))
            c.addView(act.text(sub, 13f, C.MUTED), act.lp(top = 6))
            c.setOnClickListener { onClick() }
            return c
        }
        col.addView(tile("TERMINAL", "Real Git, Python 3, pip, requests and Nano running natively on ARM64.", C.BLUE) { act.navigate(TerminalScreen(act)) }, act.lp(top = 30))
        col.addView(
            tile("DIRECT FOLDER & FILE PUSH", "Pick a repository, then push whole folders and files with their full structure.", C.GREEN) {
                act.push.clearSelection()
                act.navigate(RepoScreen(act))
            }, act.lp(top = 16)
        )
        val row = act.hbox(0)
        row.addView(act.ghostButton("Replace token") { act.navigate(LoginScreen(act, true)) }, act.lp(0, WRAP, weight = 1f, end = 6))
        row.addView(
            act.ghostButton("Logout") {
                act.confirm("Log out?", "The encrypted token and its Keystore key will be deleted from this device.", "Log out") {
                    TokenStore.clear(act)
                    act.reset(LoginScreen(act, false))
                }
            }, act.lp(0, WRAP, weight = 1f, start = 6)
        )
        col.addView(row, act.lp(top = 28))
        return act.page(col)
    }
}
