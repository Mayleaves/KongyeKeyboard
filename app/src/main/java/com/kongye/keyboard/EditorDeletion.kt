package com.kongye.keyboard

import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection

/** UU 的本地代理文本不等于远端全文；按其支持的退格事件删除。 */
@androidx.annotation.Keep
object EditorDeletion {
    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    fun cancel() { pending?.let(main::removeCallbacks); pending = null }
    fun remote(packageName: String?) = packageName == "com.netease.uuremote"

    private fun key(c: InputConnection, code: Int, action: Int, meta: Int = 0): Boolean {
        val now = SystemClock.uptimeMillis()
        return c.sendKeyEvent(KeyEvent(now, now, action, code, 0, meta,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE))
    }

    private fun tap(c: InputConnection, code: Int, meta: Int = 0) {
        key(c, code, KeyEvent.ACTION_DOWN, meta)
        key(c, code, KeyEvent.ACTION_UP, meta)
    }
    /** Update the caller's known tail as each event is sent, including cancellation. */
    fun erase(c:InputConnection,count:Int,deleted:()->Unit,done:()->Unit) {
        cancel()
        var remaining=count
        if(remaining<=0) {done();return}
        val task=object:Runnable {
            override fun run() {
                if(pending!==this) return
                repeat(minOf(16,remaining)) {tap(c,KeyEvent.KEYCODE_DEL);remaining--;deleted()}
                if(remaining>0) main.postDelayed(this,16) else {pending=null;done()}
            }
        }
        pending=task;task.run()
    }

    fun delete(c: InputConnection, packageName: String?) {
        cancel()
        if (remote(packageName)) {
            tap(c, KeyEvent.KEYCODE_DEL)
        } else {
            val selected = c.getSelectedText(0)
            val before=c.getTextBeforeCursor(2,0)
            // Rich note editors may report a successful surrounding-text edit
            // without merging paragraphs. Their native Backspace handler owns
            // paragraph boundaries (including boundaries absent from context).
            // Xiaomi's WebView editor also owns block merging. A surrounding-
            // text deletion at a block boundary can remove the preceding block.
            val notes=packageName in setOf("com.coloros.note","com.oplus.note","com.oneplus.note","com.miui.notes")
            val boundary=!before.isNullOrEmpty() && before.last() in "\r\n\u2028\u2029"
            val launcher=packageName?.contains("launcher")==true || packageName=="com.miui.home"
            if(notes || launcher || selected.isNullOrEmpty() && before.isNullOrEmpty())tap(c,KeyEvent.KEYCODE_DEL)
            else if(selected.isNullOrEmpty() && boundary) {
                // A line separator has a known UTF-16 width. Use the widely
                // supported text-edit API: some landscape dialog connections
                // accept synthetic key events without dispatching them.
                val count=if(before.toString().endsWith("\r\n"))2 else 1
                if(!c.deleteSurroundingText(count,0))tap(c,KeyEvent.KEYCODE_DEL)
            } else if (!selected.isNullOrEmpty()) {
                if(!c.commitText("",1))tap(c,KeyEvent.KEYCODE_DEL)
            } else if (!c.deleteSurroundingTextInCodePoints(1, 0)) {
                val text=before.toString()
                val count=if(text.length>=2 && Character.isSurrogatePair(text[text.length-2],text.last()))2 else 1
                if(!c.deleteSurroundingText(count,0))tap(c,KeyEvent.KEYCODE_DEL)
            }
        }
    }

    fun clearParagraph(c: InputConnection): Boolean {
        cancel()
        val snapshot = c.getExtractedText(android.view.inputmethod.ExtractedTextRequest().apply {
            hintMaxChars = 100000
            hintMaxLines = 10000
        }, 0)
        val text = snapshot?.text
        if (snapshot != null && text != null && snapshot.partialStartOffset < 0 &&
            snapshot.selectionStart in 0..text.length && snapshot.selectionEnd in 0..text.length) {
            val range = ParagraphText.range(text, snapshot.selectionStart, snapshot.selectionEnd)
            // A partial document window must contain both paragraph boundaries.
            if (snapshot.startOffset > 0 && (range.start == 0 || range.end == text.length)) return false
            if (!c.setSelection(snapshot.startOffset + range.start, snapshot.startOffset + range.end)) return false
            return c.commitText("", 1)
        }
        val limit = 100000
        val before = c.getTextBeforeCursor(limit, 0)?.toString() ?: return false
        val after = c.getTextAfterCursor(limit, 0)?.toString() ?: return false
        val left = before.indexOfLast(ParagraphText::separator) + 1
        val right = after.indexOfFirst(ParagraphText::separator).let { if (it < 0) after.length else it }
        if (left == 0 && before.length == limit || right == after.length && after.length == limit) return false
        if (!c.getSelectedText(0).isNullOrEmpty() && !c.commitText("", 1)) return false
        return c.deleteSurroundingText(before.length - left, right)
    }

    fun clear(c: InputConnection, packageName: String?): Boolean {
        cancel()
        if (remote(packageName)) {
            // UU 仅转发 ENTER/DEL 的 ACTION_UP，忽略 Ctrl+A 和批量删除长度。
            // 本地代理输入框提供的是本次输入的文字，不把它当作远端全文。
            val before = c.getTextBeforeCursor(10001, 0)?.toString().orEmpty()
            val selected = c.getSelectedText(0)?.toString().orEmpty()
            val text = before + selected
            val count = text.codePointCount(0, text.length)
            if (count == 0 || count > 10000 || !c.getTextAfterCursor(1, 0).isNullOrEmpty()) return false
            var remaining = count
            val task = object : Runnable {
                override fun run() {
                    if (pending !== this) return
                    repeat(minOf(16, remaining)) { tap(c, KeyEvent.KEYCODE_DEL); remaining-- }
                    if (remaining > 0) main.postDelayed(this, 16) else pending = null
                }
            }
            pending = task
            task.run()
        } else {
            c.commitText("", 1)
            c.deleteSurroundingText(100000, 100000)
        }
        return true
    }
}
