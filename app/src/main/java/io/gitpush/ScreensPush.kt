package io.gitpush

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

internal fun MainActivity.header(title: String, sub: String): LinearLayout {
    val h = vbox(0)
    h.addView(text(title, 18f, C.GREEN, true, true))
    if (sub.isNotEmpty()) h.addView(text(sub, 12f, C.MUTED), lp(top = 3))
    return h
}

internal fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.1f GB", b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> String.format("%.1f MB", b / (1024.0 * 1024))
    b >= 1L shl 10 -> String.format("%.0f KB", b / 1024.0)
    else -> "$b B"
}

/** Step 2-3: all repositories reachable with the PAT; pick the destination. */
class RepoScreen(act: MainActivity) : Screen(act) {
    private var all: List<Repo> = emptyList()
    private var shown: List<Repo> = emptyList()
    private var adapter: BaseAdapter? = null
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private var loading = false

    override fun build(): View {
        val root = act.vbox(16)
        root.setBackgroundColor(C.BG)
        root.addView(act.header("SELECT DESTINATION REPOSITORY", "Step 1 of 4 · repositories accessible with your token"))
        val search = act.input("Search repositories…")
        root.addView(search, act.lp(top = 12))
        status = act.text("Loading repositories…", 12f, C.MUTED)
        root.addView(status, act.lp(top = 8))
        bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        root.addView(bar, act.lp(MATCH, WRAP))
        val list = ListView(act)
        list.divider = null
        list.setBackgroundColor(C.BG)
        adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
                val r = shown[i]
                val c = act.vbox(12)
                c.background = act.box(C.SURFACE, 10, C.BORDER)
                val t = act.text(r.full, 14f, if (r.canPush) C.TEXT else C.MUTED, true)
                c.addView(t)
                val meta = (if (r.priv) "PRIVATE" else "PUBLIC") + " · default: ${r.defaultBranch}" + if (r.canPush) "" else " · READ-ONLY (no write access)"
                c.addView(act.text(meta, 11f, if (r.canPush) C.GREEN else C.AMBER, mono = true), act.lp(top = 2))
                if (r.description.isNotBlank()) c.addView(act.text(r.description.take(90), 11f, C.MUTED), act.lp(top = 2))
                val w = act.vbox(0)
                w.setPadding(0, act.dp(4), 0, act.dp(4))
                w.addView(c)
                return w
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ ->
            val r = shown[i]
            if (!r.canPush) {
                act.toast("Your token has no write access to ${r.full}")
            } else {
                act.push.repo = r
                act.push.branch = r.defaultBranch
                act.navigate(SourceScreen(act))
            }
        }
        root.addView(list, act.lp(MATCH, 0, top = 8, weight = 1f))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = filter(s?.toString().orEmpty())
        })
        if (all.isEmpty()) load() else {
            bar.visibility = View.GONE
            filter("")
        }
        return root
    }

    private fun filter(q: String) {
        val t = q.trim().lowercase()
        shown = if (t.isEmpty()) all else all.filter { it.full.lowercase().contains(t) }
        status.text = "${all.size} repositories · ${all.count { it.canPush }} writable"
        adapter?.notifyDataSetChanged()
    }

    private fun load() {
        if (loading) return
        loading = true
        thread {
            try {
                val tok = TokenStore.get(act) ?: throw ApiError(401, "Not signed in")
                val repos = GitHub.listRepos(tok) { n -> act.ui.post { status.text = "Loaded $n repositories…" } }
                all = repos.sortedWith(compareByDescending<Repo> { it.canPush }.thenBy { it.full.lowercase() })
                act.ui.post {
                    loading = false
                    bar.visibility = View.GONE
                    filter("")
                }
            } catch (e: Exception) {
                act.ui.post {
                    loading = false
                    bar.visibility = View.GONE
                    status.setTextColor(C.RED)
                    status.text = (e.message ?: e.toString()) + if (e is ApiError && e.code == 401) "\nUse Replace token on the dashboard." else ""
                }
            }
        }
    }
}

/** Step 4-5: open Android's file manager (SAF); add several folders and files. */
class SourceScreen(act: MainActivity) : Screen(act) {
    private val REQ_TREE = 7101
    private val REQ_FILES = 7102
    private var scanning = false
    private lateinit var listBox: LinearLayout
    private lateinit var next: Button
    private lateinit var status: TextView

    override fun build(): View {
        val repo = act.push.repo
        val root = act.vbox(16)
        root.setBackgroundColor(C.BG)
        root.addView(act.header("SELECT FOLDERS & FILES", "Step 2 of 4 · destination ${repo?.full} (${act.push.branch})"))
        root.addView(act.button("+ BROWSE INTERNAL STORAGE", C.GREEN) { act.navigate(FileBrowserScreen(act)) }, act.lp(top = 14))
        root.addView(
            act.text("Browse your phone's storage directly (hidden folders like .github are shown). Tick folders and files, then add them. Folders are pushed with every nested folder and file.", 12f, C.MUTED),
            act.lp(top = 8)
        )
        listBox = act.vbox(0)
        val sv = ScrollView(act)
        sv.addView(listBox)
        root.addView(sv, act.lp(MATCH, 0, top = 10, weight = 1f))
        status = act.text("", 12f, C.MUTED)
        root.addView(status, act.lp(top = 6))
        next = act.button("SCAN & PREVIEW →", C.GREEN) { scan() }
        root.addView(next, act.lp(top = 8))
        refresh()
        return root
    }

    private fun refresh() {
        listBox.removeAllViews()
        for ((i, s) in act.push.sources.withIndex()) {
            val r = act.hbox(10)
            r.background = act.box(C.SURFACE, 10, C.BORDER)
            r.addView(act.text((if (s.isDir) "📁 " else "📄 ") + s.name + (if (s.isDir) "/" else "") + (if (s.isDir && !s.includeRoot) "  (contents only)" else ""), 14f, C.TEXT, mono = true), act.lp(0, WRAP, weight = 1f))
            r.addView(act.ghostButton("✕") { act.push.sources.removeAt(i); refresh() }.apply { minWidth = act.dp(40); minimumWidth = act.dp(40) }, act.lp(WRAP, WRAP))
            listBox.addView(r, act.lp(top = 6))
        }
        next.isEnabled = act.push.sources.isNotEmpty() && !scanning
        next.alpha = if (next.isEnabled) 1f else 0.4f
    }

    private fun pickFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            act.startActivityForResult(i, REQ_TREE)
        } catch (e: Exception) {
            act.toast("No file manager available: ${e.message}")
        }
    }

    private fun pickFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            act.startActivityForResult(i, REQ_FILES)
        } catch (e: Exception) {
            act.toast("No file manager available: ${e.message}")
        }
    }

    override fun onResult(req: Int, res: Int, data: Intent?) {
        if (res != Activity.RESULT_OK || data == null) return
        if (req == REQ_TREE) {
            val uri = data.data ?: return
            val id = android.provider.DocumentsContract.getTreeDocumentId(uri)
            val name = Saf.displayName(act.contentResolver, android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, id)) ?: id.substringAfterLast('/').substringAfterLast(':')
            if (act.push.sources.none { it.uri == uri }) {
                act.dialog().setTitle("What do you want to upload from \"$name\"?")
                    .setMessage("WHOLE FOLDER: the folder $name/ itself is uploaded, with everything inside it.\n\nONLY THE CONTENTS: the folders and files inside $name/ are uploaded directly, without the outer folder name.")
                    .setPositiveButton("Whole folder") { _, _ -> act.push.sources.add(Source(uri, true, name, true)); refresh() }
                    .setNeutralButton("Only the contents") { _, _ -> act.push.sources.add(Source(uri, true, name, false)); refresh() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        } else if (req == REQ_FILES) {
            val uris = ArrayList<Uri>()
            data.data?.let { uris.add(it) }
            data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
            for (u in uris) {
                if (act.push.sources.any { it.uri == u }) continue
                act.push.sources.add(Source(u, false, Saf.displayName(act.contentResolver, u) ?: u.lastPathSegment ?: "file"))
            }
        }
        refresh()
    }

    private fun scan() {
        scanning = true
        refresh()
        status.text = "Scanning…"
        val srcs = ArrayList(act.push.sources)
        thread {
            try {
                val r = Saf.scan(act, srcs, { n -> act.ui.post { status.text = "Scanned $n items…" } }, { false })
                act.ui.post {
                    scanning = false
                    act.push.items = r.items
                    act.push.notes = r.notes
                    act.push.selected = BooleanArray(r.items.size)
                    status.text = ""
                    refresh()
                    if (r.items.isEmpty()) act.toast("Nothing found in the selected sources") else act.navigate(PreviewScreen(act))
                }
            } catch (e: Exception) {
                act.ui.post {
                    scanning = false
                    status.setTextColor(C.RED)
                    status.text = "Scan failed: ${e.message}"
                    refresh()
                }
            }
        }
    }
}

/** Step 6-7: hierarchical numbered preview. A = ALL, 1, 1,3,4, 2-5. */
class PreviewScreen(act: MainActivity) : Screen(act) {
    private lateinit var info: TextView
    private lateinit var go: Button
    private lateinit var selInput: EditText
    private var adapter: BaseAdapter? = null

    private fun files(): List<Item> = act.push.items.filterIndexed { i, it -> act.push.selected[i] && !it.isDir }

    override fun build(): View {
        val st = act.push
        val root = act.vbox(16)
        root.setBackgroundColor(C.BG)
        root.addView(act.header("PREVIEW & SELECT", "Step 3 of 4 · ${st.repo?.full} · selecting a folder selects everything inside it"))
        val top = act.hbox(0)
        top.addView(act.button("A = ALL", C.GREEN) {
            val all = st.selected.all { it }
            st.selected.fill(!all)
            refresh()
        }, act.lp(WRAP, WRAP, end = 8))
        selInput = act.input("A  or  1,3,4  or  2-5", mono = true)
        top.addView(selInput, act.lp(0, WRAP, weight = 1f))
        top.addView(act.ghostButton("APPLY") { apply() }, act.lp(WRAP, WRAP, start = 8))
        root.addView(top, act.lp(top = 10))
        info = act.text("", 12f, C.MUTED, mono = true)
        root.addView(info, act.lp(top = 8))

        val list = ListView(act)
        list.divider = null
        adapter = object : BaseAdapter() {
            override fun getCount() = st.items.size
            override fun getItem(i: Int) = st.items[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
                val it = st.items[i]
                val r = act.hbox(6)
                r.setPadding(act.dp(6 + it.depth * 10), act.dp(7), act.dp(6), act.dp(7))
                r.setBackgroundColor(if (st.selected[i]) Color.parseColor("#12261A") else Color.TRANSPARENT)
                r.addView(act.text(if (st.selected[i]) "☑" else "☐", 16f, if (st.selected[i]) C.GREEN else C.MUTED), act.lp(WRAP, WRAP, end = 8))
                r.addView(act.text("${i + 1} =", 12f, C.MUTED, mono = true), act.lp(WRAP, WRAP, end = 6))
                val tv = TextView(act)
                tv.typeface = android.graphics.Typeface.MONOSPACE
                tv.textSize = 12.5f
                val dirPart = it.dir
                val sb = android.text.SpannableStringBuilder()
                sb.append(dirPart)
                sb.setSpan(android.text.style.ForegroundColorSpan(C.MUTED), 0, sb.length, 0)
                val start = sb.length
                sb.append(it.name + if (it.isDir) "/" else "")
                sb.setSpan(android.text.style.ForegroundColorSpan(if (it.isDir) C.BLUE else C.TEXT), start, sb.length, 0)
                var tag = ""
                if (it.virtual) tag = "  (empty folder → .gitkeep)"
                else if (!it.isDir && it.size > PushEngine.MAX_FILE) tag = "  ⚠ >100 MB, will be skipped"
                else if (!it.isDir && it.size > PushEngine.WARN_FILE) tag = "  ⚠ >50 MB"
                if (tag.isNotEmpty()) {
                    val s2 = sb.length
                    sb.append(tag)
                    sb.setSpan(android.text.style.ForegroundColorSpan(C.AMBER), s2, sb.length, 0)
                }
                tv.text = sb
                r.addView(tv, act.lp(0, WRAP, weight = 1f))
                if (!it.isDir) r.addView(act.text(fmtSize(it.size), 11f, C.MUTED, mono = true), act.lp(WRAP, WRAP, start = 6))
                return r
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ ->
            val it = st.items[i]
            val v = !st.selected[i]
            val to = if (it.isDir) it.end else i + 1
            for (k in i until minOf(to, st.items.size)) st.selected[k] = v
            refresh()
        }
        root.addView(list, act.lp(MATCH, 0, top = 8, weight = 1f))

        if (st.notes.isNotEmpty()) root.addView(act.text("ℹ " + st.notes.take(3).joinToString("  ·  ") + if (st.notes.size > 3) "  (+${st.notes.size - 3} more)" else "", 11f, C.AMBER), act.lp(top = 6))

        val msg = act.input("Commit message")
        msg.setText(st.message)
        root.addView(msg, act.lp(top = 8))
        val br = act.input("Branch", mono = true)
        br.setText(st.branch)
        root.addView(br, act.lp(top = 6))
        go = act.button("CHECK & PUSH →", C.GREEN) {
            val m = msg.text.toString().trim()
            val b = br.text.toString().trim()
            if (m.isEmpty()) {
                act.toast("Enter a commit message")
                return@button
            }
            if (b.isEmpty() || b.any { it.isWhitespace() || it in "~^:?*[\\" } || b.contains("..") || b.startsWith("-") || b.startsWith("/") || b.endsWith("/") || b.endsWith(".lock")) {
                act.toast("Invalid branch name")
                return@button
            }
            st.message = m
            st.branch = b
            act.navigate(RunScreen(act, files()))
        }
        root.addView(go, act.lp(top = 8))
        refresh()
        return root
    }

    private fun apply() {
        val st = act.push
        val (idx, err) = Saf.parseSelection(selInput.text.toString(), st.items.size)
        if (idx == null) {
            act.toast(err ?: "Invalid selection")
            return
        }
        st.selected.fill(false)
        for (i in idx) {
            val it = st.items[i]
            val to = if (it.isDir) it.end else i + 1
            for (k in i until minOf(to, st.items.size)) st.selected[k] = true
        }
        refresh()
    }

    private fun refresh() {
        val st = act.push
        val f = files()
        val bytes = f.sumOf { maxOf(it.size, 0L) }
        info.text = "${st.items.size} items · ${f.size} files selected · ${fmtSize(bytes)}"
        go.isEnabled = f.isNotEmpty()
        go.alpha = if (f.isNotEmpty()) 1f else 0.4f
        adapter?.notifyDataSetChanged()
    }
}

/** Step 8-9: conflict check, then the real Git push with progress, cancel and an accurate report. */
class RunScreen(act: MainActivity, private val files: List<Item>) : Screen(act), PushListener {
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var log: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var actions: LinearLayout
    private lateinit var cancelBtn: Button
    private var job: PushJob? = null
    private var running = false
    private var started = false
    private var cancelRequested = false
    private val lines = ArrayList<String>()

    override fun build(): View {
        val root = act.vbox(16)
        root.setBackgroundColor(C.BG)
        title = act.text("PUSHING TO ${act.push.repo?.full}", 16f, C.GREEN, true, true)
        root.addView(title)
        root.addView(act.text("Step 4 of 4 · branch ${act.push.branch} · ${files.size} files", 12f, C.MUTED), act.lp(top = 3))
        status = act.text("Starting…", 13f, C.TEXT, mono = true)
        root.addView(status, act.lp(top = 14))
        bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true; max = 100 }
        root.addView(bar, act.lp(MATCH, WRAP, top = 6))
        logScroll = ScrollView(act)
        logScroll.background = act.box(C.SURFACE, 10, C.BORDER)
        log = act.text("", 11.5f, C.TEXT, mono = true)
        log.setPadding(act.dp(10), act.dp(10), act.dp(10), act.dp(10))
        logScroll.addView(log)
        root.addView(logScroll, act.lp(MATCH, 0, top = 10, weight = 1f))
        actions = act.vbox(0)
        cancelBtn = act.button("CANCEL UPLOAD", C.RED) { askCancel() }
        actions.addView(cancelBtn, act.lp())
        root.addView(actions, act.lp(top = 10))
        for (l in lines) appendRaw(l)
        act.keepScreenOn(true)
        if (!started) {
            started = true
            thread { flow() }
        }
        return root
    }

    private fun appendRaw(s: String) {
        log.append(s + "\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---- PushListener (called from the worker thread) ----
    override fun status(s: String) {
        act.ui.post { status.text = s }
    }

    override fun log(s: String, level: Int) {
        val prefix = when (level) { 1 -> "✓ "; 2 -> "! "; 3 -> "✗ "; else -> "  " }
        val line = prefix + s
        act.ui.post {
            lines.add(line)
            if (lines.size > 1500) lines.removeAt(0)
            appendRaw(line)
        }
    }

    override fun progress(done: Int, total: Int) {
        act.ui.post {
            if (total <= 0) bar.isIndeterminate = true
            else {
                bar.isIndeterminate = false
                bar.progress = done * 100 / total
                status.text = "Copying $done / $total files"
            }
        }
    }

    private fun askCancel() {
        act.confirm("Cancel upload?", "Nothing is published until the final push completes.", "Cancel upload") {
            cancelRequested = true
            job?.cancel()
            cancelBtn.isEnabled = false
            status("Cancelling…")
        }
    }

    override fun onBack(): Boolean {
        if (running) {
            askCancel()
            return true
        }
        return false
    }

    override fun onClose() {
        act.keepScreenOn(false)
    }

    private class Answer(val decision: Decision?, val all: Boolean)

    private fun ask(c: Conflict, remaining: Int): Answer {
        var ans = Answer(null, false)
        val latch = CountDownLatch(1)
        act.ui.post {
            val box = act.vbox(20)
            val all = CheckBox(act).apply {
                text = "Apply to all remaining ($remaining)"
                setTextColor(C.TEXT)
                visibility = if (remaining > 1) View.VISIBLE else View.GONE
            }
            val blocked = c.kind != Conflict.Kind.FILE_EXISTS
            box.addView(
                act.text(
                    when (c.kind) {
                        Conflict.Kind.FILE_EXISTS -> c.path + "\nalready exists in ${act.push.repo?.full} (${act.push.branch})."
                        Conflict.Kind.DIR_EXISTS_AT_PATH -> c.path + "\nis a FOLDER in the repository, so a file cannot replace it."
                        Conflict.Kind.PARENT_IS_FILE -> c.path + "\ncannot be created because a parent path is a FILE in the repository."
                    }, 13f, C.TEXT, mono = true
                )
            )
            if (!blocked) box.addView(all)
            val b = act.dialog().setTitle((if (blocked) "PATH CONFLICT: " else "FILE ALREADY EXISTS: ") + c.fileName).setView(box).setCancelable(false)
            b.setNegativeButton("CANCEL") { _, _ -> ans = Answer(null, false); latch.countDown() }
            b.setNeutralButton("SKIP") { _, _ -> ans = Answer(Decision.SKIP, all.isChecked); latch.countDown() }
            if (!blocked) b.setPositiveButton("REPLACE") { _, _ -> ans = Answer(Decision.REPLACE, all.isChecked); latch.countDown() }
            b.show()
        }
        latch.await()
        return ans
    }

    private fun flow() {
        running = true
        val st = act.push
        val repo = st.repo!!
        val profile = TokenStore.profile(act)
        try {
            val token = TokenStore.get(act) ?: throw ApiError(401, "Not signed in")
            if (profile == null) throw ApiError(401, "Not signed in")
            status("Checking ${repo.full}@${st.branch} for existing paths…")
            log("Checking repository and existing files via GitHub API…")
            val target = PushEngine.inspect(token, repo, st.branch, files) { cancelRequested }
            if (cancelRequested) {
                done(PushResult(false, true, "CANCELLED", "Upload cancelled. Nothing was pushed."))
                return
            }
            if (target.emptyRepo) log("Destination repository is empty.", 0)
            if (!target.branchExists && !target.emptyRepo) log("Branch '${st.branch}' does not exist yet; it will be created from '${target.baseBranch}'.", 0)
            log("${target.conflicts.size} existing path(s) found.", if (target.conflicts.isEmpty()) 1 else 2)
            val decisions = HashMap<String, Decision>()
            var sticky: Decision? = null
            for ((n, c) in target.conflicts.withIndex()) {
                val blocked = c.kind != Conflict.Kind.FILE_EXISTS
                if (!blocked && sticky != null) {
                    decisions[c.path] = sticky
                    continue
                }
                val a = ask(c, target.conflicts.size - n)
                if (a.decision == null) {
                    done(PushResult(false, true, "CANCELLED", "Upload cancelled at ${c.path}. Nothing was pushed."))
                    return
                }
                decisions[c.path] = a.decision
                if (a.all && !blocked) sticky = a.decision
                log((if (a.decision == Decision.REPLACE) "REPLACE: " else "SKIP: ") + c.path, 2)
            }
            val job = PushJob(act, repo, st.branch, st.message, files, decisions, target, profile, this)
            this.job = job
            if (cancelRequested) job.cancel()
            done(job.run())
        } catch (e: ApiError) {
            done(PushResult(false, false, if (e.code == 401) "AUTHENTICATION ERROR" else "GITHUB ERROR", e.message ?: "Request failed" + if (e.code == 401) "\nUse Replace token on the dashboard." else ""))
        } catch (e: NetError) {
            done(PushResult(false, false, "NETWORK ERROR", e.message ?: "Network failure"))
        } catch (e: Throwable) {
            done(PushResult(false, false, "UNEXPECTED ERROR", e.toString()))
        }
    }

    private fun done(r: PushResult) {
        running = false
        act.ui.post {
            act.keepScreenOn(false)
            val color = when {
                r.cancelled -> C.MUTED
                !r.ok -> C.RED
                r.headline.contains("WARN") || r.failed > 0 || r.tooLarge > 0 -> C.AMBER
                else -> C.GREEN
            }
            title.text = r.headline
            title.setTextColor(color)
            bar.isIndeterminate = false
            bar.progress = if (r.ok) 100 else 0
            status.text = ""
            appendRaw("\n" + r.details)
            actions.removeAllViews()
            if (r.ok && r.commit != null) {
                actions.addView(act.ghostButton("OPEN ON GITHUB") {
                    try {
                        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${act.push.repo?.full}/tree/${Uri.encode(act.push.branch, "/")}")))
                    } catch (_: Exception) {
                    }
                }, act.lp())
            }
            if (!r.ok && !r.cancelled) {
                actions.addView(act.button("RETRY", C.AMBER) { act.reset(DashboardScreen(act)); act.navigate(RepoScreen(act)) }, act.lp(top = 8))
            }
            actions.addView(act.button("DONE", C.GREEN) { act.push.clearSelection(); act.reset(DashboardScreen(act)) }, act.lp(top = 8))
        }
    }
}
