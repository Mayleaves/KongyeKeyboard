package com.kongye.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max

/** 候选词可附拼音和纠错标记。手写缺字时用单字遮罩绘制，点选仍以原词和消耗的输入长度为准。 */
class CandItem(val w: String, val py: String? = null, val mask: BooleanArray? = null, val consumed:Int=0,
               val glyph: Bitmap? = null) {
    internal fun wordWidth(text: Paint) = if (glyph == null) text.measureText(w) else text.textSize
}

/** ALPHA_8 遮罩沿用当前候选文字的颜色，包括高亮时的白色。 */
internal fun Canvas.drawCandidateGlyph(glyph: Bitmap, cx: Float, cy: Float, text: Paint, bounds: RectF) {
    val half = text.textSize / 2
    bounds.set(cx - half, cy - half, cx + half, cy + half)
    drawBitmap(glyph, null, bounds, text)
}

internal const val CANDIDATE_TEXT_DP = 17f
internal const val CANDIDATE_READING_DP = 11.5f

/**
 * 键盘顶上那一条：空闲时是工具栏（打开面板时那个工具高亮，再点一下收起），
 * 打拼音时是候选词（可横滑，纠错的词后面带拼音、打错的字母标红，右边有展开按钮），上屏后是联想词。
 */
class CandidateBar(context: Context) : View(context) {

    interface Listener {
        fun onCandidate(index: Int)
        fun onAssoc(index: Int)
        fun onTool(id: String)
        fun onExpand()
        /** 联想栏右端的 ×：收起联想，回到工具栏 */
        fun onDismissAssoc()
        /** 候选栏剪贴板快捷条：点击粘贴、分词、关闭 */
        fun onClipPaste() {}
        fun onClipSplit() {}
        fun onClipDismiss() {}
        fun onSmsCodePaste() {}
        fun onSmsCodeDismiss() {}
        /** 长按工具栏的“编辑”后左右滑：每一步移动一格光标 */
        fun onToolCursor(dir: Int) {}
    }

    enum class Mode { TOOLS, CANDS, ASSOC, MESSAGE, CLIP_SUGGEST, ACTIONS, SMS_CODE }

    var onVisibleWords:(List<String>)->Unit = {}
    var reserveSpelling=false
        set(value) {if(field!=value){field=value;requestLayout();invalidate()}}
    var inputSpelling=""
        set(value) {if(field!=value){val resize=!reserveSpelling && field.isEmpty()!=value.isEmpty();field=value;if(resize)requestLayout();invalidate()}}
    var onLongCandidate: (String?) -> Unit = {}
    var listener: Listener? = null
    var skin: Skin = Skins.KONGYE
        set(v) { field = v; invalidate() }
    var cursorMode: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private var smsCode=""
    private var actionPick: (Int) -> Unit = {}
    private var actionClose: () -> Unit = {}
    private var mode = Mode.TOOLS
        set(value) {
            if(field!=value) {
                drawn=null
                previousDrawn=null
                clearCandidatePress()
            }
            field=value
        }
    // A refinement can be applied before the next draw. Keep the old layout
    // references for hit testing, not a second measured copy of the page.
    internal var selectionRevision:()->Int? = {0}
    // Only the composing IME supplies a page. Preserve the actual rendered
    // candidate, including its original reading and native source, on DOWN.
    internal var selectionPage:()->List<Cand>? = {null}
    internal var onReplacedChoice:((Cand,Int)->Unit)?=null
    internal var onRetiredChoice:((Cand,Int)->Unit)?=null
    private class Drawn(val list:List<CandItem>,val starts:FloatArray,val widths:FloatArray,
        val count:Int,val scroll:Float,val revision:Int?,val choices:List<Cand>?,val since:Long)
    private var drawn:Drawn?=null
    private var previousDrawn:Drawn?=null

    // A DOWN can already be queued while the main thread draws a refinement.
    // Keep one preceding page, never a chain or a time-based grace period.
    private fun recordDraw() {
        val old=drawn
        val revision=selectionRevision()
        val page=selectionPage()
        val same=old!=null && old.starts===starts && old.revision==revision &&
            old.scroll==scrollPos && (old.choices==null)==(page==null)
        if(!same) {
            previousDrawn=old?.takeIf {
                !expanded && revision!=null && it.revision==revision && page!=null && it.choices!=null &&
                    it.list!==items && it.scroll==0f && scrollPos==0f
            }
        }
        val since=if(same)checkNotNull(old).since else SystemClock.uptimeMillis()
        drawn=Drawn(items,starts,widths,measuredCount,scrollPos,revision,page,since)
    }
    private fun frameAt(time:Long):Drawn? {
        val latest=drawn ?: return null
        if(time>=latest.since || latest.choices==null || expanded)return latest
        return previousDrawn?.takeIf {time>=it.since && it.revision==selectionRevision()}
    }
    private var downMode:Mode?=null
    private var pressedWord:CandItem?=null
    private var pressedChoice:Cand?=null
    private var drawnIndex=-1
    private var pressedRevision:Int?=null
    private var downOnExpand=false
    private fun clearCandidatePress() {
        pressedWord=null
        pressedChoice=null
        pressedRevision=null
        drawnIndex=-1
    }
    internal fun invalidateSelection() {
        drawn=null
        previousDrawn=null
        clearCandidatePress()
        downOnExpand=false
        pressed=-1
        invalidate()
    }
    private fun currentIndex():Int {
        val target=pressedWord ?: return -1
        if(pressedRevision==null || selectionRevision()!=pressedRevision)return -1
        fun matches(item:CandItem)=item.w==target.w && item.consumed==target.consumed
        if(items.getOrNull(pressed)?.let(::matches)==true)return pressed
        return items.indexOfFirst(::matches)
    }
    private var items: List<CandItem> = emptyList()
    private var starts = FloatArray(0)
    private var widths = FloatArray(0)
    private var tools: List<String> = emptyList()
    private var activeTool: String? = null
    var floatingToolActive=false
        set(value) {if(field!=value){field=value;invalidate()}}
    private var message = ""
    private var clipSuggest = ""
    private var clipPressedZone = 0 // 1: 粘贴胶囊, 2: 分词, 3: 关闭
    private var expanded = false
    // Coordinates are exact for the measured prefix. The tail is measured only
    // as it enters the viewport, so typing "yi" needn't shape hundreds of glyphs.
    private var measuredCount = 0
    private var nextX = 0f
    private var scrollPos = 0f

    var uiScale = 1f
        set(v) { if(field!=v) {invalidateSelection();field=v;icons.scale=v;measuredItems.clear();layoutItems();requestLayout();invalidate() } }
    private val d get() = resources.displayMetrics.density * uiScale
    private val icons = Icons(context)
    private val scroller = OverScroller(context)
    private var vt: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var startScroll = 0f
    private var dragging = false
    private var pressed = -1
    /** 长按“编辑”工具后进入的左右滑动移光标状态 */
    private var toolDrag = false
    private var toolDragAcc = 0f
    private var toolDragLast = 0f
    private val toolLong = Runnable {
        toolDrag = true
        toolDragAcc = 0f
        toolDragLast = downX
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate()
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()
    private val red = Color.parseColor("#E5484D")

    private val measuredItems=object:LinkedHashMap<String,Float>(512,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Float>?)=size>512
    }
    private val pad get() = 12 * d
    var showCandidateExpand = true
        set(value) { if (field != value) { field = value; invalidate() } }
    private val expandW get() = if ((mode == Mode.CANDS && showCandidateExpand) || mode == Mode.ASSOC || mode == Mode.ACTIONS) 44 * d else 0f

    fun showTools(t: List<String>, active: String? = null) {
        if(mode==Mode.SMS_CODE)requestLayout()
        contentDescription=null
        mode = Mode.TOOLS; tools = t; activeTool = active; onLongCandidate(null); invalidate()
    }

    fun showCandidates(list: List<CandItem>, expanded: Boolean, handwriting: Boolean = false) {
        if(mode==Mode.SMS_CODE)requestLayout()
        val visible=list
        var glyphChanged=false
        val same=mode==Mode.CANDS && this.expanded==expanded && items.size==visible.size && items.indices.all { i ->
            if(items[i].glyph!==visible[i].glyph)glyphChanged=true
            items[i].w==visible[i].w && items[i].consumed==visible[i].consumed &&
                items[i].py==visible[i].py && items[i].mask.contentEquals(visible[i].mask)
        }
        if(same && !glyphChanged) {
            if(drawn?.revision!=selectionRevision())invalidate()
            return
        }
        // A refinement of the same composition must not jump back to the
        // beginning of the strip while the user is reading or dragging it.
        val refining=same || mode==Mode.CANDS && !expanded && !this.expanded && drawn?.let {
            it.list===items && (handwriting || it.choices!=null) && it.revision!=null && it.revision==selectionRevision()
        }==true
        val old=items
        contentDescription=null
        mode=Mode.CANDS;items=visible;this.expanded=expanded
        if(downMode==Mode.CANDS)pressed=currentIndex()
        if(!refining)resetScroll()
        layoutItems(if(refining)old else emptyList())
        updateLongCandidate();invalidate()
        animate().cancel();alpha=1f
    }

    fun showAssoc(list: List<String>) {
        if(mode==Mode.SMS_CODE)requestLayout()
        contentDescription=null
        mode = Mode.ASSOC; items = list.map { CandItem(it) };onLongCandidate(null)
        resetScroll(); layoutItems(); invalidate()
    }

    fun showActions(labels: List<String>, pick: (Int) -> Unit, close: () -> Unit) {
        if(mode==Mode.SMS_CODE)requestLayout()
        val same = mode == Mode.ACTIONS && items.map { it.w } == labels
        contentDescription=labels.joinToString("；")
        actionPick = pick; actionClose = close; mode = Mode.ACTIONS
        items = labels.map { CandItem(it) }; onLongCandidate(null)
        if (!same) { resetScroll(); layoutItems() }; invalidate()
    }

    fun showMessage(msg: String) {
        if(mode==Mode.SMS_CODE)requestLayout()
        contentDescription=msg
        mode = Mode.MESSAGE; message = msg;onLongCandidate(null); invalidate()
    }

    fun showSmsCode(value:String) {
        val resize=mode!=Mode.SMS_CODE
        mode=Mode.SMS_CODE;smsCode=value;contentDescription="来自「信息」的验证码：$value，点击填入";onLongCandidate(null)
        if(resize)requestLayout()
        invalidate()
    }
    fun showClipSuggestion(text: String) {
        if(mode==Mode.SMS_CODE)requestLayout()
        contentDescription=null
        mode = Mode.CLIP_SUGGEST;onLongCandidate(null); clipSuggest = text; clipPressedZone = 0; invalidate()
    }

    private fun resetScroll() {
        scroller.forceFinished(true)
        scrollPos = 0f
    }

    private fun layoutItems(previous:List<CandItem> = emptyList()) {
        // Reuse the measured prefix only. A drawn snapshot still uses its
        // original arrays to hit-test DOWN events queued before this change.
        val limit=minOf(measuredCount,previous.size,items.size)
        var kept=0
        while(kept<limit && previous[kept].w==items[kept].w && previous[kept].py==items[kept].py &&
            previous[kept].glyph===items[kept].glyph)kept++
        starts=FloatArray(items.size).also {if(kept>0)starts.copyInto(it,endIndex=kept)}
        widths=FloatArray(items.size).also {if(kept>0)widths.copyInto(it,endIndex=kept)}
        measuredCount=kept
        nextX=if(kept==0)4*d else starts[kept-1]+widths[kept-1]
        scrollPos = boundedScroll(scrollPos)
    }

    private fun measureThrough(right: Float) {
        if (measuredCount == items.size || nextX > right) return
        text.textSize = CANDIDATE_TEXT_DP * d
        text.typeface = Typeface.DEFAULT
        small.textSize = CANDIDATE_READING_DP * d
        while (measuredCount < items.size && nextX <= right) {
            val i = measuredCount++
            val item = items[i]
            val key = item.w + (if (item.glyph == null) "\u0000" else "\u0001") + item.py.orEmpty()
            val w = measuredItems.getOrPut(key) {
                item.wordWidth(text) + 2*pad + (item.py?.let {4*d + small.measureText(it)} ?: 0f)
            }
            starts[i] = nextX
            widths[i] = w
            nextX += w
        }
    }

    private fun boundedScroll(position: Float): Float {
        val target = max(0f, position)
        measureThrough(target + (width - expandW))
        return if (measuredCount == items.size) minOf(target, maxScroll()) else target
    }

    private fun updateLongCandidate() {
        text.textSize=CANDIDATE_TEXT_DP*d
        text.typeface=Typeface.DEFAULT
        onLongCandidate(items.firstOrNull()?.takeIf {mode==Mode.CANDS && width>0 && it.wordWidth(text)>width-expandW-2*pad}?.w)
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(drawn!=null)invalidateSelection()
        scrollPos = boundedScroll(scrollPos)
        updateLongCandidate()
    }

    private fun maxScroll() = max(0f, nextX + 4*d - (width - expandW))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ((if(mode==Mode.SMS_CODE)64 else 44+if(reserveSpelling || inputSpelling.isNotEmpty())16 else 0) * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        if (toolDrag) { drawToolDrag(c); return }
        when (mode) {
            Mode.SMS_CODE -> {
                small.textSize=12*d;small.color=skin.barFg
                val source="来自「信息」";c.drawText(source,(width-small.measureText(source))/2,23*d,small)
                text.textSize=25*d;text.color=skin.candFg;text.typeface=Typeface.DEFAULT_BOLD
                c.drawText(smsCode,(width-text.measureText(smsCode))/2,51*d,text);text.typeface=Typeface.DEFAULT
                icons.draw(c,R.drawable.ic_close,width-20*d,height/2f,16f,skin.barFg)
            }
            Mode.TOOLS -> drawTools(c)
            Mode.CANDS, Mode.ASSOC, Mode.ACTIONS -> drawItems(c)
            Mode.CLIP_SUGGEST -> drawClipSuggest(c)
            Mode.MESSAGE -> {
                text.textSize = 13 * d
                text.color = skin.barFg
                text.typeface = Typeface.DEFAULT
                val fm = text.fontMetrics
                c.drawText(message, 16 * d, height / 2f - (fm.ascent + fm.descent) / 2, text)
            }
        }
    }

    private fun clipCloseX() = width - 40 * d
    private fun clipText() = clipSuggest.replace('\n', ' ').replace('\r', ' ').trim()

    private fun clipPillBounds(): RectF {
        text.textSize = 14.5f * d
        text.typeface = Typeface.DEFAULT
        val available = max(0f, width - 100 * d)
        // TextUtils can ellipsize even a short string when subtracting the
        // centered bounds leaves its exact measured width a fraction too small.
        val wanted = kotlin.math.ceil((text.measureText(clipText()) + 48 * d).toDouble()).toFloat()
        val pillWidth = wanted.coerceAtMost(available)
        val left = (width - pillWidth) / 2f
        return RectF(left, 7 * d, left + pillWidth, height - 7 * d)
    }

    private fun clipZone(x: Float, y: Float): Int = when {
        y < 0f || y >= height -> 0
        x >= 0f && x < 44 * d -> 2
        x >= clipCloseX() && x < width -> 3
        clipPillBounds().contains(x, y) -> 1
        else -> 0
    }

    /** 分词在最左侧，复制内容胶囊按内容宽度居中，关闭在最右侧。 */
    private fun drawClipSuggest(c: Canvas) {
        val cy = height / 2f
        val pill = clipPillBounds()
        // Use the same toolbar grey as the bottom strip. A translucent wash
        // follows the keyboard background, including gradient themes.
        val fg = skin.barFg
        val alpha = if (skin.dark) 32 else 24
        fill.color = withAlpha(fg, if (clipPressedZone == 1) alpha * 2 else alpha)
        c.drawRoundRect(pill, 15 * d, 15 * d, fill)
        icons.draw(c, R.drawable.ic_clip, pill.left + 18 * d, cy, 17f, fg)
        text.color = skin.candFg
        val left = pill.left + 34 * d
        val availW = max(0f, pill.right - left - 12 * d)
        val shown = android.text.TextUtils.ellipsize(clipText(), android.text.TextPaint(text), availW, android.text.TextUtils.TruncateAt.END).toString()
        val fm = text.fontMetrics
        c.drawText(shown, left, cy - (fm.ascent + fm.descent) / 2, text)
        if (clipPressedZone == 2) {
            fill.color = skin.keyDown
            c.drawCircle(22 * d, cy, 14 * d, fill)
        }
        icons.draw(c, R.drawable.ic_split, 22 * d, cy, 17f, fg)
        if (clipPressedZone == 3) {
            fill.color = skin.keyDown
            c.drawCircle(width - 20 * d, cy, 14 * d, fill)
        }
        icons.draw(c, R.drawable.ic_close, width - 20 * d, cy, 17f, fg)
    }

    /** 长按编辑工具后：整条变成一个提示，左右滑移动光标 */
    private fun drawToolDrag(c: Canvas) {
        val h = height.toFloat()
        fill.color = withAlpha(skin.barFg, if (skin.dark) 32 else 18)
        rect.set(10 * d, 7 * d, width - 10 * d, h - 7 * d)
        c.drawRoundRect(rect, 15 * d, 15 * d, fill)
        val fg = skin.barFg
        icons.draw(c, R.drawable.ic_chevron_left, 30 * d, h / 2, 20f, fg)
        icons.draw(c, R.drawable.ic_chevron_right, width - 30 * d, h / 2, 20f, fg)
        icons.draw(c, R.drawable.ic_cursor, width / 2f, h / 2, 21f, fg)
    }

    private fun drawTools(c: Canvas) {
        if (tools.isEmpty()) return
        val p = 6 * d
        val slot = (width - 2 * p) / tools.size
        val cy = height / 2f
        for ((i, t) in tools.withIndex()) {
            val cx = p + slot * i + slot / 2
            var tint = skin.barFg
            if (t == activeTool || t=="float" && floatingToolActive) {
                fill.color = if (skin.toolHiBg != 0) skin.toolHiBg else skin.modBg
                rect.set(cx - 22 * d, cy - 15 * d, cx + 22 * d, cy + 15 * d)
                c.drawRoundRect(rect, 15 * d, 15 * d, fill)
                tint = if (skin.toolHiFg != 0) skin.toolHiFg else skin.candFg
            }
            icons.draw(c, Prefs.ICONS[t] ?: R.drawable.ic_settings, cx, cy, 21f, tint)
        }
    }

    private fun drawItems(c: Canvas) {
        val viewW = width - expandW
        scrollPos = boundedScroll(scrollPos)
        if(mode==Mode.CANDS)recordDraw()
        val visible = if (mode == Mode.CANDS) ArrayList<String>() else null
        val h = height.toFloat()
        c.save()
        c.clipRect(0f, 0f, viewW, h)
        c.translate(-scrollPos, 0f)
        text.textSize = CANDIDATE_TEXT_DP * d
        val fm = text.fontMetrics
        val spellingHeight=if(inputSpelling.isNotEmpty())16*d else 0f
        if(spellingHeight>0) {
            small.textSize=12*d;small.color=skin.barFg
            val value=android.text.TextUtils.ellipsize(inputSpelling,android.text.TextPaint(small),viewW-16*d,android.text.TextUtils.TruncateAt.START).toString()
            c.drawText(value,scrollPos+8*d,13*d,small)
        }
        val cy = (h+spellingHeight) / 2
        val base = cy - (fm.ascent + fm.descent) / 2
        for (i in 0 until measuredCount) {
            val x = starts[i]
            val w = widths[i]
            if (x > scrollPos + viewW) break
            if (x + w < scrollPos) continue
            val it = items[i]
            visible?.add(it.w)
            val hi = mode == Mode.CANDS && i == 0
            val kongyeHi = hi && skin.style == SkinStyle.KONGYE
            rect.set(x + 3 * d, spellingHeight+7 * d, x + w - 3 * d, h - 7 * d)
            // 只有第一个候选有底色（空叶是朱红底白字，其他配色是主题浅色底）；按下的候选给一点按下色
            if (kongyeHi) {
                fill.color = if (i == pressed) darken(Color.rgb(240, 73, 44), 0.88f) else Color.rgb(240, 73, 44)
                c.drawRoundRect(rect, 11 * d, 11 * d, fill)
            } else if (hi || i == pressed) {
                fill.color = if (i == pressed) skin.keyDown else if (skin.toolHiBg != 0) skin.toolHiBg else skin.modBg
                c.drawRoundRect(rect, 11 * d, 11 * d, fill)
            }
            text.color = if (kongyeHi) Color.WHITE else skin.candFg
            text.typeface = Typeface.DEFAULT
            text.textSize = CANDIDATE_TEXT_DP * d
            if (it.glyph == null) c.drawText(it.w, x + pad, base, text)
            else c.drawCandidateGlyph(it.glyph, x + pad + text.textSize / 2, cy, text, rect)
            val py = it.py ?: continue
            // 拼音：打错的字母标红
            var px = x + pad + it.wordWidth(text) + 4 * d
            small.textSize = CANDIDATE_READING_DP * d
            // Draw tone marks as a shaped string (including combining marks).
            if (it.mask == null) {
                small.color = withAlpha(if (kongyeHi) Color.WHITE else skin.barFg, 200)
                c.drawText(py, px, base, small)
                continue
            }
            for ((j, ch) in py.withIndex()) {
                val err = it.mask?.getOrNull(j) == true
                small.color = when {
                    kongyeHi && err -> Color.parseColor("#FFE066")
                    kongyeHi -> withAlpha(Color.WHITE, 200)
                    err -> red
                    else -> withAlpha(skin.barFg, 200)
                }
                val s = ch.toString()
                c.drawText(s, px, base, small)
                px += small.measureText(s)
            }
        }
        c.restore()
        if (visible != null) post {onVisibleWords(visible)}
        if (expandW > 0) {
            fill.color = skin.kbBg
            c.drawRect(viewW, 0f, width.toFloat(), h, fill)
            val ic = when {
                mode == Mode.ASSOC || mode == Mode.ACTIONS -> R.drawable.ic_close
                expanded -> R.drawable.ic_chevron_up
                else -> R.drawable.ic_chevron_down
            }
            icons.draw(c, ic, viewW + expandW / 2, h / 2, if (mode == Mode.ASSOC || mode == Mode.ACTIONS) 18f else 22f, skin.barFg)
        }
    }

    private fun indexAt(x: Float): Int {
        measureThrough(x)
        for (i in 0 until measuredCount) if (x >= starts[i] && x < starts[i] + widths[i]) return i
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val scrollable = mode == Mode.CANDS || mode == Mode.ASSOC || mode == Mode.ACTIONS
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                startScroll = scrollPos
                dragging = false
                scroller.forceFinished(true)
                vt?.recycle()
                vt = VelocityTracker.obtain().also { it.addMovement(e) }
                pressed = if (scrollable && e.x < width - expandW) indexAt(e.x + scrollPos) else -1
                downMode=mode
                downOnExpand=e.x>=width-expandW
                clearCandidatePress()
                if(mode==Mode.CANDS && !downOnExpand) {
                    val frame=frameAt(e.eventTime)
                    if(frame!=null) {
                        val x=e.x+frame.scroll
                        val hit=(0 until frame.count).firstOrNull {j->
                            x>=frame.starts[j] && x<frame.starts[j]+frame.widths[j]
                        }
                        pressedRevision=frame.revision
                        pressedWord=hit?.let {frame.list[it]}
                        if(hit!=null && !expanded && frame.revision!=null && frame.revision==selectionRevision()) {
                            val item=frame.list[hit]
                            drawnIndex=hit
                            pressedChoice=frame.choices?.getOrNull(hit)?.takeIf {
                                it.w==item.w && it.n>0 && it.n==item.consumed
                            }
                        }
                    } else if(drawn==null && !isAttachedToWindow) {
                        pressedRevision=selectionRevision()
                        pressedWord=items.getOrNull(pressed)
                    }
                    pressed=currentIndex()
                }
                toolDrag = false
                removeCallbacks(toolLong)
                if (mode == Mode.TOOLS && !cursorMode && tools.isNotEmpty()) {
                    val p = 6 * d
                    val i = ((e.x - p) / ((width - 2 * p) / tools.size)).toInt().coerceIn(0, tools.size - 1)
                    if (tools[i] == "edit") postDelayed(toolLong, 380)
                }
                clipPressedZone = if (mode == Mode.CLIP_SUGGEST) clipZone(e.x, e.y) else 0
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (toolDrag) {
                    toolDragAcc += e.x - toolDragLast
                    toolDragLast = e.x
                    val step = 9 * d
                    while (abs(toolDragAcc) >= step) {
                        val dir = if (toolDragAcc > 0) 1 else -1
                        listener?.onToolCursor(dir)
                        toolDragAcc -= dir * step
                    }
                    return true
                }
                if (abs(e.x - downX) > slop) removeCallbacks(toolLong)
                val dx = e.x - downX
                if (!dragging && scrollable && abs(dx) > slop) {
                    dragging = true
                    pressed = -1
                    clearCandidatePress()
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    scrollPos = boundedScroll(startScroll - dx)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                vt?.addMovement(e)
                removeCallbacks(toolLong)
                if (toolDrag) {
                    toolDrag = false
                    vt?.recycle()
                    vt = null
                    invalidate()
                    return true
                }
                if (dragging) {
                    vt?.computeCurrentVelocity(1000)
                    val v = -(vt?.xVelocity ?: 0f)
                    val limit = if (measuredCount == items.size) maxScroll().toInt() else Int.MAX_VALUE
                    scroller.fling(scrollPos.toInt(), 0, v.toInt(), 0, 0, limit, 0, 0)
                    postInvalidateOnAnimation()
                } else if(downMode==Mode.CANDS) {
                    if(mode==Mode.CANDS && abs(e.x-downX)<=slop) {
                        if(downOnExpand && e.x>=width-expandW)listener?.onExpand()
                        else if(!downOnExpand && e.x<width-expandW) {
                            val target=currentIndex()
                            val original=pressedChoice
                            val replaced=onReplacedChoice
                            // Even an identical label and span can have a new
                            // pronunciation or native source after refinement.
                            if(target>=0 && original!=null && replaced!=null &&
                                (target!=drawnIndex || selectionPage()?.getOrNull(target)!==original)) {
                                replaced(original,drawnIndex)
                            } else if(target>=0)listener?.onCandidate(target)
                            else if(!expanded && pressedRevision!=null && pressedRevision==selectionRevision()) {
                                pressedChoice?.let {onRetiredChoice?.invoke(it,drawnIndex)}
                            }
                        }
                    }
                } else if (mode!=Mode.CANDS && (mode != Mode.CLIP_SUGGEST || clipZone(e.x, e.y) == clipPressedZone)) tap(e.x, e.y)
                downMode=null
                clearCandidatePress()
                pressed = -1
                clipPressedZone = 0
                vt?.recycle()
                vt = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                downMode=null
                clearCandidatePress()
                removeCallbacks(toolLong)
                toolDrag = false
                pressed = -1
                clipPressedZone = 0
                dragging = false
                vt?.recycle()
                vt = null
                invalidate()
            }
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        when (mode) {
            Mode.SMS_CODE -> if(x>=width-42*d)listener?.onSmsCodeDismiss() else listener?.onSmsCodePaste()
            Mode.TOOLS -> {
                if (tools.isEmpty()) return
                val p = 6 * d
                val i = ((x - p) / ((width - 2 * p) / tools.size)).toInt().coerceIn(0, tools.size - 1)
                listener?.onTool(tools[i])
            }
            Mode.CANDS -> Unit // Resolved from the drawn word in ACTION_DOWN.
            Mode.ASSOC -> {
                if (x >= width - expandW) listener?.onDismissAssoc()
                else indexAt(x + scrollPos).takeIf { it >= 0 }?.let { listener?.onAssoc(it) }
            }
            Mode.ACTIONS -> {
                if (x >= width - expandW) actionClose()
                else indexAt(x + scrollPos).takeIf { it >= 0 }?.let(actionPick)
            }
            Mode.CLIP_SUGGEST -> when (clipZone(x, y)) {
                1 -> listener?.onClipPaste()
                2 -> listener?.onClipSplit()
                3 -> listener?.onClipDismiss()
            }
            Mode.MESSAGE -> Unit
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val next = scroller.currX.toFloat()
            scrollPos = boundedScroll(next)
            if (scrollPos < next) scroller.forceFinished(true)
            postInvalidateOnAnimation()
        }
    }
}
