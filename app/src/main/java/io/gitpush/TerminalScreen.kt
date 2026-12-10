package io.gitpush

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** Keeps the shell alive while the user navigates away from the terminal. */
object TerminalHolder {
    var session: TerminalSession? = null
    var fontPx = 0
}

class TerminalScreen(act: MainActivity) : Screen(act) {
    private var view: TerminalView? = null
    private var ctrl = false
    private var alt = false
    private var ctrlBtn: Button? = null
    private var altBtn: Button? = null

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            view?.onScreenUpdated()
        }

        override fun onTitleChanged(changedSession: TerminalSession) {}
        override fun onSessionFinished(finishedSession: TerminalSession) {
            act.ui.post {
                if (TerminalHolder.session === finishedSession) TerminalHolder.session = null
                act.toast("Shell exited (code ${finishedSession.exitStatus})")
                if (view != null) act.back()
            }
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
            (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("terminal", text))
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(act)?.toString() ?: return
            (session ?: TerminalHolder.session)?.emulator?.paste(t)
        }

        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }

    private val viewClient = object : TerminalViewClient {
        override fun onScale(scale: Float): Float {
            if (scale < 0.9f || scale > 1.1f) {
                val step = act.dp(2)
                val f = (TerminalHolder.fontPx + if (scale > 1f) step else -step).coerceIn(act.dp(8), act.dp(28))
                TerminalHolder.fontPx = f
                view?.setTextSize(f)
                return 1.0f
            }
            return scale
        }

        override fun onSingleTapUp(e: MotionEvent) = showKeyboard()
        override fun shouldBackButtonBeMappedToEscape() = false
        override fun shouldEnforceCharBasedInput() = true
        override fun shouldUseCtrlSpaceWorkaround() = false
        override fun isTerminalViewSelected() = true
        override fun copyModeChanged(copyMode: Boolean) {}
        override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
        override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
        override fun onLongPress(event: MotionEvent) = false
        override fun readControlKey() = ctrl
        override fun readAltKey() = alt
        override fun readShiftKey() = false
        override fun readFnKey() = false
        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
            if (ctrl || alt) act.ui.post { setMods(false, false) }
            return false
        }

        override fun onEmulatorSet() {}
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }

    private fun showKeyboard() {
        val v = view ?: return
        v.requestFocus()
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, 0)
    }

    private fun setMods(c: Boolean, a: Boolean) {
        ctrl = c
        alt = a
        ctrlBtn?.background = act.box(if (c) C.GREEN else C.SURFACE2, 8, C.BORDER)
        altBtn?.background = act.box(if (a) C.GREEN else C.SURFACE2, 8, C.BORDER)
    }

    private fun send(s: String) {
        TerminalHolder.session?.write(s)
    }

    private fun arrow(letter: Char) {
        val app = TerminalHolder.session?.emulator?.isCursorKeysApplicationMode == true
        send(if (app) "\u001bO$letter" else "\u001b[$letter")
    }

    private fun newSession(): TerminalSession =
        TerminalSession("${RT.BIN}/bash", RT.HOME, arrayOf("bash"), RT.terminalEnv(), 4000, sessionClient)

    override fun build(): View {
        RT.prepare()
        if (TerminalHolder.fontPx == 0) TerminalHolder.fontPx = act.dp(13)
        val s = TerminalHolder.session ?: newSession().also { TerminalHolder.session = it }
        s.updateTerminalSessionClient(sessionClient)

        val root = act.vbox(0)
        root.setBackgroundColor(Color.BLACK)
        val head = act.hbox(8)
        head.setBackgroundColor(C.SURFACE)
        head.addView(act.ghostButton("←") { act.back() }.apply { minWidth = act.dp(44); minimumWidth = act.dp(44) }, act.lp(WRAP, WRAP, end = 10))
        head.addView(act.text("TERMINAL · bash · git · python · nano", 13f, C.TEXT, true, true), act.lp(0, WRAP, weight = 1f))
        root.addView(head, act.lp(MATCH, WRAP))

        val tv = TerminalView(act, null)
        view = tv
        tv.setTerminalViewClient(viewClient)
        tv.setTextSize(TerminalHolder.fontPx)
        tv.setTypeface(Typeface.MONOSPACE)
        tv.isFocusable = true
        tv.isFocusableInTouchMode = true
        tv.attachSession(s)
        root.addView(tv, act.lp(MATCH, 0, weight = 1f))

        val keys = act.hbox(4)
        keys.setBackgroundColor(C.SURFACE)
        fun key(label: String, w: Int = 0, action: () -> Unit): Button =
            act.ghostButton(label, action).apply {
                minWidth = act.dp(46); minimumWidth = act.dp(46); minHeight = act.dp(38); minimumHeight = act.dp(38)
                setPadding(act.dp(8), 0, act.dp(8), 0)
                background = act.box(C.SURFACE2, 8, C.BORDER)
            }
        fun add(b: Button) = keys.addView(b, act.lp(WRAP, WRAP, start = 2, end = 2))
        add(key("⌨") { showKeyboard() })
        add(key("ESC") { send("\u001b") })
        add(key("TAB") { send("\t") })
        ctrlBtn = key("CTRL") { setMods(!ctrl, alt) }
        altBtn = key("ALT") { setMods(ctrl, !alt) }
        add(ctrlBtn!!)
        add(altBtn!!)
        add(key("←") { arrow('D') })
        add(key("↓") { arrow('B') })
        add(key("↑") { arrow('A') })
        add(key("→") { arrow('C') })
        add(key("HOME") { send("\u001b[H") })
        add(key("END") { send("\u001b[F") })
        add(key("PGUP") { send("\u001b[5~") })
        add(key("PGDN") { send("\u001b[6~") })
        for (ch in listOf("/", "-", "|", "~", "_", ":", "\"", "'", "=", "$", "&", ">", "<", "*")) add(key(ch) { send(ch) })
        val sc = HorizontalScrollView(act)
        sc.isHorizontalScrollBarEnabled = false
        sc.setBackgroundColor(C.SURFACE)
        sc.addView(keys)
        root.addView(sc, act.lp(MATCH, WRAP))
        tv.post { tv.requestFocus() }
        return root
    }

    override fun onClose() {
        view = null
    }
}
