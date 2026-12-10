package io.gitpush

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import java.io.File

object Storage {
    fun root(): File = Environment.getExternalStorageDirectory()

    fun granted(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun request(act: MainActivity, code: Int) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                act.startActivityForResult(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + act.packageName)), code)
            } catch (e: Exception) {
                act.startActivityForResult(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), code)
            }
        } else {
            act.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), code)
        }
    }
}

/** Direct internal-storage browser (java.io.File): shows hidden entries, folder navigation, multi-select. */
class FileBrowserScreen(act: MainActivity) : Screen(act) {
    private val REQ = 7201
    private val root = Storage.root()
    private var cwd: File = root
    private val sel = LinkedHashSet<String>()
    private var entries: List<File> = emptyList()
    private var adapter: BaseAdapter? = null
    private var pathView: TextView? = null
    private var addBtn: Button? = null

    override fun build(): View {
        if (!Storage.granted(act)) return permissionView()
        val rootV = act.vbox(16)
        rootV.setBackgroundColor(C.BG)
        rootV.addView(act.header("BROWSE STORAGE", "Tick folders/files to push · tap a folder name to open it · hidden items are shown"))
        pathView = act.text("", 12f, C.BLUE, mono = true)
        rootV.addView(pathView, act.lp(top = 8))
        val bar = act.hbox(0)
        bar.addView(act.ghostButton("↑ UP") { up() }, act.lp(0, WRAP, weight = 1f, end = 4))
        bar.addView(act.ghostButton("TICK ALL HERE") {
            val all = entries.all { sel.contains(it.path) }
            for (f in entries) if (all) sel.remove(f.path) else sel.add(f.path)
            refresh()
        }, act.lp(0, WRAP, weight = 1f, start = 4, end = 4))
        bar.addView(act.ghostButton("CLEAR") { sel.clear(); refresh() }, act.lp(0, WRAP, weight = 1f, start = 4))
        rootV.addView(bar, act.lp(top = 8))
        val list = ListView(act)
        list.divider = null
        adapter = object : BaseAdapter() {
            override fun getCount() = entries.size
            override fun getItem(i: Int) = entries[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
                val f = entries[i]
                val on = sel.contains(f.path)
                val r = act.hbox(8)
                r.setBackgroundColor(if (on) android.graphics.Color.parseColor("#12261A") else android.graphics.Color.TRANSPARENT)
                val box = act.text(if (on) "☑" else "☐", 22f, if (on) C.GREEN else C.MUTED)
                box.setPadding(act.dp(6), act.dp(6), act.dp(14), act.dp(6))
                box.setOnClickListener {
                    if (sel.contains(f.path)) sel.remove(f.path) else sel.add(f.path)
                    refresh()
                }
                r.addView(box)
                r.addView(act.text((if (f.isDirectory) "📁 " else "📄 ") + f.name + if (f.isDirectory) "/" else "", 14f, if (f.isDirectory) C.BLUE else C.TEXT, mono = true), act.lp(0, WRAP, weight = 1f))
                if (f.isFile) r.addView(act.text(fmtSize(f.length()), 11f, C.MUTED, mono = true), act.lp(WRAP, WRAP, start = 6))
                return r
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ ->
            val f = entries[i]
            if (f.isDirectory) {
                cwd = f
                load()
            } else {
                if (sel.contains(f.path)) sel.remove(f.path) else sel.add(f.path)
                refresh()
            }
        }
        rootV.addView(list, act.lp(MATCH, 0, top = 6, weight = 1f))
        addBtn = act.button("ADD SELECTED", C.GREEN) { addSelected() }
        rootV.addView(addBtn, act.lp(top = 8))
        load()
        return rootV
    }

    private fun permissionView(): View {
        val col = act.vbox(0)
        col.addView(act.spacer(20))
        col.addView(act.text("STORAGE ACCESS NEEDED", 18f, C.GREEN, true, true))
        col.addView(
            act.text("To browse internal storage directly (including hidden folders like .github) the app needs the 'All files access' permission. It is used only here, to read the files you choose to push.", 13f, C.MUTED),
            act.lp(top = 10)
        )
        col.addView(act.button("GRANT STORAGE ACCESS", C.GREEN) { Storage.request(act, REQ) }, act.lp(top = 18))
        col.addView(act.ghostButton("Back") { act.back() }, act.lp(top = 10))
        return act.page(col)
    }

    override fun onResult(req: Int, res: Int, data: android.content.Intent?) {
        if (req != REQ) return
        if (Storage.granted(act)) act.setContentView(build()) else act.toast("Storage access was not granted")
    }

    private fun load() {
        val l = cwd.listFiles()
        if (l == null) act.toast("Cannot read ${cwd.path}")
        entries = (l?.toList() ?: emptyList())
            .filter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        refresh()
    }

    private fun up() {
        val p = cwd.parentFile
        if (cwd.path != root.path && p != null) {
            cwd = p
            load()
        }
    }

    private fun refresh() {
        pathView?.text = cwd.path
        addBtn?.text = "ADD SELECTED (${sel.size})"
        addBtn?.isEnabled = sel.isNotEmpty()
        addBtn?.alpha = if (sel.isNotEmpty()) 1f else 0.4f
        adapter?.notifyDataSetChanged()
    }

    private fun addSelected() {
        val chosen = sel.map { File(it) }.filter { it.exists() }
        fun addAll(includeRoot: Boolean) {
            for (f in chosen) {
                if (act.push.sources.none { it.file?.path == f.path }) {
                    act.push.sources.add(Source(null, f.isDirectory, f.name, if (f.isDirectory) includeRoot else true, f))
                }
            }
            act.back()
        }
        if (chosen.none { it.isDirectory }) {
            addAll(true)
            return
        }
        act.dialog().setTitle("What do you want to upload from the selected folder(s)?")
            .setMessage("WHOLE FOLDER: each selected folder itself is uploaded, with everything inside it.\n\nONLY THE CONTENTS: the folders and files inside each selected folder are uploaded directly, without the outer folder name.")
            .setPositiveButton("Whole folder") { _, _ -> addAll(true) }
            .setNeutralButton("Only the contents") { _, _ -> addAll(false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onBack(): Boolean {
        if (Storage.granted(act) && cwd.path != root.path && cwd.parentFile != null) {
            up()
            return true
        }
        return false
    }
}
