package io.gitpush

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Toast

abstract class Screen(val act: MainActivity) {
    abstract fun build(): View
    open fun onBack(): Boolean = false
    open fun onClose() {}
    open fun onResult(req: Int, res: Int, data: Intent?) {}
}

/** State shared by the Direct Folder & File Push screens. */
class PushState {
    var repo: Repo? = null
    val sources = ArrayList<Source>()
    var items: List<Item> = emptyList()
    var selected = BooleanArray(0)
    var notes: List<String> = emptyList()
    var message = "Add files via Git Folder & File Push"
    var branch = ""
    fun clearSelection() {
        sources.clear()
        items = emptyList()
        selected = BooleanArray(0)
        notes = emptyList()
    }
}

class MainActivity : Activity() {
    val ui = Handler(Looper.getMainLooper())
    val push = PushState()
    private var current: Screen? = null
    private val stack = ArrayList<Screen>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(C.BG))
        CredentialServer.start(this)
        reset(BootScreen(this))
    }

    fun navigate(s: Screen) {
        current?.let { stack.add(it) }
        current = s
        setContentView(s.build())
    }

    fun reset(s: Screen) {
        current?.onClose()
        for (x in stack) x.onClose()
        stack.clear()
        current = s
        setContentView(s.build())
    }

    fun back() {
        if (stack.isEmpty()) {
            finish()
            return
        }
        current?.onClose()
        val prev = stack.removeAt(stack.size - 1)
        current = prev
        setContentView(prev.build())
    }

    override fun onBackPressed() {
        if (current?.onBack() == true) return
        if (stack.isNotEmpty()) back() else super.onBackPressed()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        current?.onResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        current?.onResult(requestCode, 0, null)
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun dialog(): AlertDialog.Builder = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    fun confirm(title: String, msg: String, yes: String, onYes: () -> Unit) {
        dialog().setTitle(title).setMessage(msg).setNegativeButton("Back", null)
            .setPositiveButton(yes) { _, _ -> onYes() }.show()
    }
}
