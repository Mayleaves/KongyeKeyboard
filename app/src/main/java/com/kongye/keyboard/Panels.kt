package com.kongye.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

fun Context.dp(v: Float) = v * resources.displayMetrics.density

fun roundBg(color: Int, radiusPx: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radiusPx
}

internal fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
internal const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
internal const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

/** 一个画图标的小按钮 */
class IconButton(context: Context, private val icon: Int, private val tint: Int, private val sizeDp: Float = 21f, onClick: () -> Unit) : View(context) {
    private val icons = Icons(context)
    init { setOnClickListener { onClick() } }
    override fun onDraw(c: Canvas) = icons.draw(c, icon, width / 2f, height / 2f, sizeDp, tint)
}

/** 开关 */
class ToggleView(context: Context, private val skin: Skin, var on: Boolean, private val onChange: (Boolean) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var progress = if (on) 1f else 0f

    init {
        setOnClickListener {
            on = !on
            postInvalidateOnAnimation()
            onChange(on)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((44 * d).toInt(), (26 * d).toInt())

    override fun onDraw(c: Canvas) {
        val target = if (on) 1f else 0f
        progress += (target - progress) * 0.38f
        if (abs(target - progress) < 0.01f) progress = target

        val th = 24 * d
        r.set(1 * d, (height - th) / 2, width - 1 * d, (height + th) / 2)
        val offColor = withAlpha(skin.barFg, if (skin.dark) 72 else 45)
        fill.color = Color.argb(
            (Color.alpha(offColor) + (Color.alpha(skin.candHi) - Color.alpha(offColor)) * progress).toInt(),
            (Color.red(offColor) + (Color.red(skin.candHi) - Color.red(offColor)) * progress).toInt(),
            (Color.green(offColor) + (Color.green(skin.candHi) - Color.green(offColor)) * progress).toInt(),
            (Color.blue(offColor) + (Color.blue(skin.candHi) - Color.blue(offColor)) * progress).toInt(),
        )
        c.drawRoundRect(r, th / 2, th / 2, fill)

        val knobR = th / 2 - 3 * d
        val startX = r.left + th / 2
        val endX = r.right - th / 2
        val cx = startX + (endX - startX) * progress
        fill.color = withAlpha(Color.BLACK, 26)
        c.drawCircle(cx, r.centerY() + 0.8f * d, knobR + 0.4f * d, fill)
        fill.color = Color.WHITE
        c.drawCircle(cx, r.centerY(), knobR, fill)

        if (progress != target) postInvalidateOnAnimation()
    }
}

/** 等宽格子：表情、颜文字 */
class CellGridView(context: Context) : View(context) {
    var items: List<String> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    var columns = 8
    var cellH = 46f
    var textSize = 26f
    var fg = Color.BLACK
    var downBg = Color.LTGRAY
    var onPick: ((Int) -> Unit)? = null
    var adaptiveText = false

    private val d = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var pressed = -1
    private var dx = 0f
    private var dy = 0f
    private val cells = ArrayList<RectF>()

    private fun sizeFor(s:String)=if(adaptiveText&&EmojiData.isKaomoji(s))15f else textSize
    private fun layoutCells(w:Int) {
        cells.clear()
        val cw=w.toFloat()/columns.coerceAtLeast(1);val ch=cellH*d
        var row=0;var col=0
        for(s in items) {
            text.textSize=sizeFor(s)*d
            val span=if(adaptiveText&&cw>0)ceil((text.measureText(s)+12*d)/cw).toInt().coerceIn(1,columns) else 1
            if(col+span>columns){row++;col=0}
            cells.add(RectF(col*cw,row*ch+3*d,(col+span)*cw,(row+1)*ch+3*d))
            col+=span
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w=MeasureSpec.getSize(widthMeasureSpec)
        layoutCells(w)
        setMeasuredDimension(w,((cells.lastOrNull()?.bottom ?: 3*d)+3*d).toInt())
    }

    override fun onDraw(c: Canvas) {
        text.color = fg
        for ((i, s) in items.withIndex()) {
            val box=cells.getOrNull(i) ?: continue
            text.textSize=sizeFor(s)*d
            val room=(box.width()-10*d).coerceAtLeast(1f)
            val measured=text.measureText(s)
            if(measured>room)text.textSize*=room/measured
            val fm=text.fontMetrics
            if (i == pressed) {
                fill.color = downBg
                rect.set(box.left+2*d,box.top+2*d,box.right-2*d,box.bottom-2*d)
                c.drawRoundRect(rect, 10 * d, 10 * d, fill)
            }
            c.save();c.clipRect(box)
            c.drawText(s,box.centerX(),box.centerY()-(fm.ascent+fm.descent)/2,text)
            c.restore()
        }
    }

    private fun indexAt(x: Float, y: Float): Int {
        return cells.indexOfFirst {it.contains(x,y)}
    }

    /** 长按（收藏） */
    var onLong: ((Int) -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private var longFired = false
    private val longTask = Runnable {
        if (pressed >= 0) { longFired = true; onLong?.invoke(pressed); pressed = -1; invalidate() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dx = e.x; dy = e.y; pressed = indexAt(e.x, e.y); longFired = false
                if (pressed >= 0 && onLong != null) handler.postDelayed(longTask, 450)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - dx) > slop || abs(e.y - dy) > slop) { handler.removeCallbacks(longTask); pressed = -1; invalidate() }
            MotionEvent.ACTION_UP -> { handler.removeCallbacks(longTask); if (pressed >= 0 && !longFired) onPick?.invoke(pressed); pressed = -1; invalidate() }
            MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(longTask); pressed = -1; invalidate() }
        }
        return true
    }
}

/** 四列候选共用一块底板，行间以细线区分。 */
class CandFlowView(context: Context, private val skin: Skin, private var items: List<String>, private var subtitles: List<String?> = emptyList(), private val onPick: (Int) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = CANDIDATE_TEXT_DP * d
    }
    private val glyphBounds = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxes = ArrayList<RectF>()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var pressed = -1
    private var dx = 0f
    private var dy = 0f
    var rowHeight:Float=0f
        set(value) {if(field!=value){field=value;requestLayout()}}
    var fitReadings=false
        set(value) {if(field!=value){field=value;requestLayout()}}
    private val cellH get() = if(rowHeight>0)rowHeight else (if(subtitles.any {it!=null}) 80 else 48)*d
    private val hintPaint=android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {textSize=CANDIDATE_READING_DP*d}
    private val hintLayouts=ArrayList<android.text.StaticLayout?>()

    var onOverflow:(String?)->Unit = {}
    var onVisibleWords:(List<String>)->Unit = {}
    private val shown=ArrayList<String>()
    private val clipped=ArrayList<Int>()
    fun submit(items:List<String>,subtitles:List<String?> = emptyList()) {
        // Late handwriting results can arrive while a finger is on the grid.
        val held = if (fitReadings) this.items.getOrNull(pressed) else null
        pressed = if (held == null) -1 else items.indexOf(held)
        this.items=items;this.subtitles=subtitles;clipped.clear();requestLayout();invalidate()
    }
    fun firstClippedCandidate(top:Int,bottom:Int):Int? =
        clipped.firstOrNull {boxes[it].bottom>top && boxes[it].top<bottom}

    private fun layoutBoxes(w: Int): Int {
        boxes.clear();hintLayouts.clear();shown.clear();clipped.clear()
        val cols=4
        val unit=w/cols.toFloat()
        val inset=min(5*d,unit*.10f)
        var column=0
        var row=0
        items.forEachIndexed { i, word ->
            val hint=subtitles.getOrNull(i)
            // Reserve one em even before a missing character's mask reaches the cache.
            val single=fitReadings && word.codePointCount(0,word.length)==1
            val wordWidth=if(single) text.textSize else text.measureText(word)
            // Handwriting is also used to look up pronunciations. Leave room for
            // all the readings of one character, even if it needs several cells.
            val contentWidth=if(fitReadings && !hint.isNullOrBlank())
                maxOf(wordWidth,ceil(hintPaint.measureText(hint))) else wordWidth
            val span=ceil((contentWidth+2*inset)/unit.coerceAtLeast(1f)).toInt().coerceIn(1,cols)
            if(column+span>cols) {row++;column=0}
            val x=column*unit
            val y=row*cellH
            val width=span*unit
            boxes.add(RectF(x,y,x+width,y+cellH))
            val visible=if(single) word else TextUtils.ellipsize(word,text,(width-2*inset).coerceAtLeast(0f),TextUtils.TruncateAt.END).toString()
            shown.add(visible)
            if(visible!=word)clipped.add(i)
            hintLayouts.add(hint?.let {
                android.text.StaticLayout.Builder.obtain(it,0,it.length,hintPaint,(width-2*inset).toInt().coerceAtLeast(1))
                    .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setMaxLines(((cellH-32*d)/(12*d)).toInt().coerceIn(1,3))
                    .setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            })
            column+=span
        }
        val full=clipped.firstOrNull()?.let {items[it]}
        post {if(isAttachedToWindow) onOverflow(full)}
        return if(items.isEmpty())0 else kotlin.math.round((row+1)*cellH).toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, layoutBoxes(w))
    }

    override fun onDraw(c: Canvas) {
        val clip=c.clipBounds
        val visible=boxes.indices.filter {boxes[it].bottom>=clip.top && boxes[it].top<=clip.bottom}.map {items[it]}
        post {onVisibleWords(visible)}
        text.color=skin.keyFg
        val fm=text.fontMetrics
        for ((i, r) in boxes.withIndex()) {
            if(r.bottom<clip.top || r.top>clip.bottom)continue
            if(i==pressed) {
                fill.color=skin.keyDown
                c.drawRect(r,fill)
            }
            if(r.left==0f && r.top>0f) {
                fill.color=withAlpha(skin.keyFg,24)
                c.drawRect(0f,r.top,width.toFloat(),r.top+(d*.5f).coerceAtLeast(1f),fill)
            }
            val hint=hintLayouts.getOrNull(i)
            val cy=if(hint==null)r.centerY() else r.top+cellH*.34f
            val glyph=if(fitReadings) RareHandwriting.glyph(items[i]) else null
            if(glyph==null)c.drawText(shown[i],r.centerX(),cy-(fm.ascent+fm.descent)/2,text)
            else c.drawCandidateGlyph(glyph,r.centerX(),cy,text,glyphBounds)
            if(hint!=null) {
                hintPaint.color=withAlpha(skin.barFg,210)
                c.save()
                c.translate(r.centerX()-hint.width/2f,r.top+min(37*d,cellH*.58f))
                hint.draw(c)
                c.restore()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dx = e.x; dy = e.y; pressed = boxes.indexOfFirst { it.contains(e.x, e.y) }; invalidate() }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - dx) > slop || abs(e.y - dy) > slop) { pressed = -1; invalidate() }
            MotionEvent.ACTION_UP -> { if (pressed >= 0) onPick(pressed); pressed = -1; invalidate() }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
        }
        return true
    }
}

/**
 * 配色方案网格（照“主题与定制”截图）：每张卡左半浅色、右半深色；只有浅色的整张浅色。
 * 键盘里的换肤面板和设置页共用。
 */
class ThemeGridView(
    context: Context,
    private val themes: List<Theme>,
    var selected: String,
    private var labelFg: Int,
    private var hiFg: Int,
    private var lineColor: Int,
    private val columns: Int = 3,
    private val topPadDp: Float = 12f,
    private val onPick: (Theme) -> Unit,
) : View(context) {
    fun updateAppearance(skin:Skin,selected:String) {
        this.selected=selected;labelFg=skin.candFg;hiFg=skin.candHi;lineColor=withAlpha(skin.candFg,40)
        invalidate()
    }
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val clip = Path()
    private val cards = ArrayList<RectF>()
    private val pad get() = 12 * d
    private val topPad get() = topPadDp * d
    private val gap get() = 12 * d
    private val labelH get() = 30 * d

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val cw = (w - 2 * pad - (columns - 1) * gap) / columns
        val ch = cw * 0.62f
        val rows = ceil(themes.size / columns.toFloat()).toInt()
        cards.clear()
        for (i in themes.indices) {
            val x = pad + (i % columns) * (cw + gap)
            val y = topPad + (i / columns) * (ch + labelH + gap)
            cards.add(RectF(x, y, x + cw, y + ch))
        }
        setMeasuredDimension(w, (topPad + pad + rows * (ch + labelH + gap)).toInt())
    }

    override fun onDraw(c: Canvas) {
        for ((i, t) in themes.withIndex()) {
            val card = cards.getOrNull(i) ?: continue
            val rad = 12 * d
            c.save()
            clip.reset()
            clip.addRoundRect(card, rad, rad, Path.Direction.CW)
            c.clipPath(clip)
            val dark = t.dark
            if (dark != null) {
                val mid = card.centerX()
                mini(c, RectF(card.left, card.top, mid, card.bottom), t.light)
                mini(c, RectF(mid, card.top, card.right, card.bottom), dark)
            } else mini(c, card, t.light)
            c.restore()
            val sel = t.id == selected
            stroke.strokeWidth = (if (sel) 2.5f else 1f) * d
            stroke.color = if (sel) hiFg else lineColor
            if (sel) {
                r.set(card.left - 3 * d, card.top - 3 * d, card.right + 3 * d, card.bottom + 3 * d)
                c.drawRoundRect(r, rad + 3 * d, rad + 3 * d, stroke)
            } else c.drawRoundRect(card, rad, rad, stroke)
            // 名字前面的小色块
            text.textSize = 13 * d
            text.typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val tw = text.measureText(t.name)
            val sq = 10 * d
            val x0 = card.centerX() - (sq + 6 * d + tw) / 2
            val ty = card.bottom + labelH / 2 + 2 * d
            fill.color = t.swatch
            r.set(x0, ty - sq / 2, x0 + sq, ty + sq / 2)
            c.drawRoundRect(r, 2 * d, 2 * d, fill)
            text.color = if (sel) hiFg else labelFg
            val fm = text.fontMetrics
            c.drawText(t.name, x0 + sq + 6 * d, ty - (fm.ascent + fm.descent) / 2, text)
        }
    }

    private fun mini(c: Canvas, area: RectF, s: Skin) {
        if (s.bg2 != 0) {
            fill.shader = LinearGradient(0f, area.top, 0f, area.bottom, s.kbBg, s.bg2, Shader.TileMode.CLAMP)
            c.drawRect(area, fill)
            fill.shader = null
        } else {
            fill.color = s.kbBg
            c.drawRect(area, fill)
        }
        val p = area.width() * 0.09f
        val g = area.width() * 0.035f
        val inner = area.width() - 2 * p
        // 左上角的小色条
        fill.color = s.accBg
        r.set(area.left + p, area.top + p, area.left + p + inner * 0.3f, area.top + p + area.height() * 0.07f)
        c.drawRoundRect(r, 3 * d, 3 * d, fill)
        val top = area.top + p + area.height() * 0.14f
        val rh = (area.bottom - p - top - 2 * g) / 3f
        for (row in 0 until 2) {
            val n = 5
            val kw = (inner - (n - 1) * g) / n
            for (k in 0 until n) {
                val x = area.left + p + k * (kw + g)
                fill.color = s.keyBg
                r.set(x, top + row * (rh + g), x + kw, top + row * (rh + g) + rh)
                c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill)
            }
        }
        val y = top + 2 * (rh + g)
        val ws = floatArrayOf(1f, 3f, 1f)
        val unit = (inner - 2 * g) / ws.sum()
        var x = area.left + p
        for ((k, wgt) in ws.withIndex()) {
            fill.color = when (k) { 0 -> s.modBg; 2 -> if (s.enterMod) s.modBg else s.accBg; else -> s.keyBg }
            r.set(x, y, x + wgt * unit, y + rh)
            c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill)
            x += wgt * unit + g
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            for ((i, card) in cards.withIndex()) {
                r.set(card.left - 4 * d, card.top - 4 * d, card.right + 4 * d, card.bottom + labelH)
                if (r.contains(e.x, e.y)) { selected = themes[i].id; invalidate(); onPick(themes[i]); break }
            }
        }
        return true
    }
}

/** 一排分段按钮 */
fun segmented(
    context: Context,
    skin: Skin,
    options: List<String>,
    index: Int,
    onSel: (Int) -> Unit,
): LinearLayout = segmented(context, skin, options, index, 12f, 5f, 13.5f, onSel)

fun segmented(
    context: Context,
    skin: Skin,
    options: List<String>,
    index: Int,
    padHDp: Float,
    padVDp: Float,
    textSizeSp: Float,
    onSel: (Int) -> Unit,
): LinearLayout {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        background = roundBg(withAlpha(skin.barFg, if (skin.dark) 64 else 38), context.dp(18f))
        val p = context.dp(3f).toInt()
        setPadding(p, p, p, p)
    }
    // 点了先自己换高亮：有的面板改设置后不重建（语音、键盘调节）
    fun mark(sel: Int) {
        for (j in 0 until row.childCount) (row.getChildAt(j) as TextView).apply {
            setTextColor(if (j == sel) skin.keyFg else skin.barFg)
            typeface = if (j == sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            background = if (j == sel) roundBg(skin.keyBg, context.dp(15f)) else null
        }
    }
    options.forEachIndexed { i, s ->
        row.addView(TextView(context).apply {
            text = s
            textSize = textSizeSp
            gravity = Gravity.CENTER
            val h = context.dp(padHDp).toInt()
            val v = context.dp(padVDp).toInt()
            setPadding(h, v, h, v)
            setOnClickListener { mark(i); onSel(i) }
        }, lp(WRAP, WRAP))
    }
    mark(index)
    return row
}

/** 换皮肤面板：单行顶栏（左：跟随系统/浅色/深色分段胶囊，右：半透明效果开关）+ 配色网格 */
class SkinPanel(
    context: Context,
    skin: Skin,
    themes: List<Theme>,
    selected: String,
    mode: Int,
    private val onMode: (Int) -> Unit,
    onPick: (Theme) -> Unit,
    glass: Boolean = false,
    private val onGlass: (Boolean) -> Unit = {},
    initialScrollY: Int = 0,
) : LinearLayout(context) {
    private val themeScroll=ScrollView(context)
    val scrollPosition get()=themeScroll.scrollY
    private val headScroller=android.widget.HorizontalScrollView(context).apply {
        isFillViewport=true;isHorizontalScrollBarEnabled=false
    }
    private val grid=ThemeGridView(context,themes,selected,skin.candFg,skin.candHi,withAlpha(skin.candFg,40),3,topPadDp=7f,onPick=onPick)
    private fun header(skin:Skin,mode:Int,glass:Boolean):View {
        val headRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val px = context.dp(12f).toInt()
            setPadding(px, context.dp(5f).toInt(), px, context.dp(2f).toInt())
        }
        // 左侧：跟随系统 / 浅色 / 深色（文案本身即自解释，省去冗余“深色模式”标题）
        headRow.addView(
            segmented(context, skin, listOf("跟随系统", "浅色", "深色"), mode, 10.5f, 4.5f, 13f, onMode),
            lp(WRAP, WRAP),
        )
        headRow.addView(View(context).apply { minimumWidth = context.dp(10f).toInt() }, lp(0, 1, 1f))

        // 右侧：半透明效果标签 + 开关（整组可点击，与右侧卡片边缘对齐）
        val toggle = ToggleView(context, skin, glass, onGlass)
        val glassLabel = TextView(context).apply {
            text = "半透明效果"
            textSize = 13f
            setTextColor(if (glass) skin.candHi else skin.candFg)
            typeface = if (glass) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val glassBox = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(glassLabel, lp(WRAP, WRAP).apply { marginEnd = context.dp(6f).toInt() })
            addView(toggle, lp(WRAP, WRAP))
            setOnClickListener { toggle.performClick() }
        }
        headRow.addView(glassBox, lp(WRAP, WRAP))

        return headRow
    }
    fun updateAppearance(skin:Skin,selected:String,mode:Int,glass:Boolean) {
        val x=headScroller.scrollX
        headScroller.removeAllViews()
        headScroller.addView(header(skin,mode,glass),FrameLayout.LayoutParams(MATCH,WRAP))
        headScroller.post {headScroller.scrollTo(x,0)}
        grid.updateAppearance(skin,selected)
    }
    init {
        orientation=VERTICAL
        headScroller.addView(header(skin,mode,glass),FrameLayout.LayoutParams(MATCH,WRAP))
        addView(headScroller,lp(MATCH,WRAP))
        addView(themeScroll.apply {isVerticalScrollBarEnabled=false;addView(grid)},lp(MATCH,0,1f))
        themeScroll.post {themeScroll.scrollTo(0,initialScrollY)}
    }
}

/** “更多”面板：图标 + 名字的格子 */
class TileGridView(context: Context, private val skin: Skin, private val items: List<Triple<String, String, Int>>, private val activeItems:Set<String> = emptySet(), private val onPick: (String) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val icons = Icons(context)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private val cols = 4
    private var pressed = -1
    private val tileH get() = 70 * d

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rows = ceil(items.size / cols.toFloat()).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (rows * tileH + 12 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val cw = width / cols.toFloat()
        for ((i, it) in items.withIndex()) {
            val cx = (i % cols) * cw + cw / 2
            val top = (i / cols) * tileH + 6 * d
            val box = 44 * d
            r.set(cx - box / 2, top, cx + box / 2, top + box)
            fill.color = if (i == pressed) skin.keyDown else skin.keyBg
            c.drawRoundRect(r, 14 * d, 14 * d, fill)
            icons.draw(c, it.third, cx, r.centerY(), 24f, if(it.first in activeItems) Color.rgb(240,73,44) else skin.keyFg)
            text.textSize = 12 * d
            text.color = skin.candFg
            c.drawText(it.second, cx, r.bottom + 16 * d, text)
        }
    }

    private fun indexAt(x: Float, y: Float): Int {
        val col = (x / (width / cols.toFloat())).toInt()
        val row = ((y - 6 * d) / tileH).toInt()
        val i = row * cols + col
        return if (row >= 0 && i in items.indices) i else -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = indexAt(e.x, e.y); invalidate() }
            MotionEvent.ACTION_UP -> { val i = pressed; pressed = -1; invalidate(); if (i >= 0 && i == indexAt(e.x, e.y)) onPick(items[i].first) }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
        }
        return true
    }
}

/**
 * 编辑面板：两侧操作列、四个弧形内凹按钮和独立方向盘，悬浮与停靠共用布局。
 */
class EditPanelView(context: Context, private val skin: Skin, var selecting: Boolean, private val onAction: (String) -> Unit) : View(context) {
    private var compact=false
    private val d = resources.displayMetrics.density
    private val icons = Icons(context)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val handler = Handler(Looper.getMainLooper())
    private var repeat: Runnable? = null
    private var pressed: String? = null

    private class Tile(val id: String, val label: String, val icon: Int, val mod: Boolean, val rect: RectF = RectF())

    private val tiles = listOf(
        Tile("undo", "撤销", R.drawable.ic_undo, false), Tile("redo", "重做", R.drawable.ic_redo, false), Tile("cut", "剪切", R.drawable.ic_cut, false),
        Tile("home", "段首", R.drawable.ic_home, false), Tile("end", "段尾", R.drawable.ic_end, false),
        Tile("copy", "复制", R.drawable.ic_copy, false), Tile("paste", "粘贴", R.drawable.ic_paste, false),
        Tile("del", "删除", R.drawable.ic_del, true), Tile("all", "全选", R.drawable.ic_select_all, false), Tile("enter", "换行", R.drawable.ic_enter, true),
    )
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f

    private val diskGutter=Path()
    private fun inner(t:Tile)=t.id in setOf("home","end","copy","paste")
    private fun contentScale(t:Tile)=min(1f,min(t.rect.width()/(52*d),t.rect.height()/(48*d)))
    private fun innerAnchor(t:Tile,scale:Float):PointF {
        text.typeface=Typeface.DEFAULT;text.textSize=14*d*scale
        val half=max(11*d*scale,text.measureText(t.label)/2)
        val offset=max(t.rect.width()*.28f,half+5*d*scale).coerceAtMost(t.rect.width()/2)
        val x=if(t.id=="home" || t.id=="copy")t.rect.left+offset else t.rect.right-offset
        val y=if(t.id=="home" || t.id=="end")t.rect.top+18*d*scale else t.rect.bottom-32*d*scale
        return PointF(x,y)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val gap=8*d
        val contentW=min((w-16*d).coerceAtLeast(1f),680*d)
        val left=(w-contentW)/2
        val right=left+contentW
        val top=8*d
        val bottom=h-8*d
        val outerW=contentW*.18f
        val rowH=((bottom-top-2*gap)/3).coerceAtLeast(1f)
        val innerLeft=left+outerW+gap
        val innerRight=right-outerW-gap
        val innerW=(innerRight-innerLeft)*.32f
        val innerH=(bottom-top)*.42f
        compact=rowH<48*d
        cx=w/2f;cy=h/2f
        fun outer(index:Int,x:Float,row:Int) {
            val y=top+row*(rowH+gap)
            tiles[index].rect.set(x,y,x+outerW,y+rowH)
        }
        outer(0,left,0);outer(1,left,1);outer(2,left,2)
        outer(7,right-outerW,0);outer(8,right-outerW,1);outer(9,right-outerW,2)
        tiles[3].rect.set(innerLeft,top,innerLeft+innerW,top+innerH)
        tiles[4].rect.set(innerRight-innerW,top,innerRight,top+innerH)
        tiles[5].rect.set(innerLeft,bottom-innerH,innerLeft+innerW,bottom)
        tiles[6].rect.set(innerRight-innerW,bottom-innerH,innerRight,bottom)
        // The four inner tiles keep their curved cutouts. Limit the disk by
        // the actual label/icon bounds, rather than covering those contents.
        val desired=min(88*d,min((innerRight-innerLeft)*.38f,(bottom-top)*.44f))
        val clearance=tiles.minOf {t->
            val bounds=if(inner(t)) {
                val scale=contentScale(t);val at=innerAnchor(t,scale)
                val half=max(11*d*scale,text.measureText(t.label)/2)
                RectF(at.x-half,at.y-11*d*scale,at.x+half,at.y+22*d*scale+text.fontMetrics.descent)
            } else t.rect
            val nearX=cx.coerceIn(bounds.left,bounds.right)
            val nearY=cy.coerceIn(bounds.top,bounds.bottom)
            hypot(cx-nearX,cy-nearY)-8*d
        }
        radius=min(desired,clearance).coerceAtLeast(1f)
        diskGutter.reset();diskGutter.addCircle(cx,cy,radius+8*d,Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        val rad = (if (skin.leafCorners) 12f else 10f) * d
        for (t in tiles) {
            val saved=c.save()
            if(inner(t))c.clipOutPath(diskGutter)
            fill.color = if (pressed == t.id) skin.keyDown else if (t.mod) skin.modBg else skin.keyBg
            c.drawRoundRect(t.rect,rad,rad,fill)
            val x=t.rect.centerX();val y=t.rect.centerY()
            val fg=if(t.mod)skin.modFg else skin.keyFg
            if(inner(t)) {
                val scale=contentScale(t);val at=innerAnchor(t,scale)
                icons.draw(c,t.icon,at.x,at.y,22f*scale,fg)
                label(c,t.label,at.x,at.y+22*d*scale,14f*scale,fg)
            } else if(compact && t.rect.width()>=64*d) {
                val scale=min(1f,min(t.rect.width()/(76*d),t.rect.height()/(32*d)))
                icons.draw(c,t.icon,x-20*d*scale,y,18f*scale,fg)
                label(c,t.label,x+13*d*scale,y+4*d*scale,12f*scale,fg)
            } else {
                val scale=contentScale(t)
                icons.draw(c,t.icon,x,y-10*d*scale,22f*scale,fg)
                label(c,t.label,x,y+17*d*scale,14f*scale,fg)
            }
            c.restoreToCount(saved)
        }
        // 圆盘：先画一圈底色做出缝隙，再画键色圆
        fill.color = skin.kbBg
        c.drawCircle(cx, cy, radius + 8 * d, fill)
        fill.color = skin.keyBg
        c.drawCircle(cx, cy, radius, fill)
        pressed?.let { p ->
            if (p in setOf("up", "down", "left", "right")) {
                fill.color = skin.keyDown
                val ang = when (p) { "right" -> 0f; "down" -> 90f; "left" -> 180f; else -> 270f }
                c.drawArc(RectF(cx - radius, cy - radius, cx + radius, cy + radius), ang - 45, 90f, true, fill)
            }
        }
        val a = radius * 0.68f
        val arrowSize=min(22f,radius/d*.46f)
        icons.draw(c, R.drawable.ic_chevron_up, cx, cy - a, arrowSize, skin.keyFg)
        icons.draw(c, R.drawable.ic_chevron_down, cx, cy + a, arrowSize, skin.keyFg)
        icons.draw(c, R.drawable.ic_chevron_left, cx - a, cy, arrowSize, skin.keyFg)
        icons.draw(c, R.drawable.ic_chevron_right, cx + a, cy, arrowSize, skin.keyFg)
        // 中间的“选择”
        val sr = RectF(cx - radius * 0.3f, cy - radius * 0.26f, cx + radius * 0.3f, cy + radius * 0.3f)
        fill.color = if (selecting) skin.accBg else if (pressed == "select") skin.keyDown else skin.keyBg
        c.drawRoundRect(sr, 12 * d, 12 * d, fill)
        val fg = if (selecting) skin.accFg else skin.keyFg
        val centerScale=min(1f,radius/(48*d))
        text.textSize = 20 * d * centerScale
        text.typeface = Typeface.DEFAULT_BOLD
        text.color = fg
        c.drawText("Tт", cx, cy + 2 * d, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = 12 * d * centerScale
        c.drawText(if (selecting) "选择中" else "选择", cx, cy + 20 * d * centerScale, text)
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size:Float=13f, color:Int=skin.keyFg) {
        text.textSize = size * d
        text.color = color
        text.typeface = Typeface.DEFAULT
        c.drawText(s, x, y, text)
    }

    private fun hit(x: Float, y: Float): String? {
        val dist = hypot(x - cx, y - cy)
        if (dist <= radius) {
            if (dist < radius * 0.32f) return "select"
            val ang = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble()))
            return when {
                ang >= -45 && ang < 45 -> "right"
                ang >= 45 && ang < 135 -> "down"
                ang >= -135 && ang < -45 -> "up"
                else -> "left"
            }
        }
        if(dist<radius+8*d)return null
        return tiles.firstOrNull { it.rect.contains(x, y) }?.id
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val id = hit(e.x, e.y) ?: return true
                pressed = id
                invalidate()
                onAction(id)
                if (id in setOf("up", "down", "left", "right", "del")) {
                    val task = object : Runnable {
                        override fun run() { onAction(id); handler.postDelayed(this, 60) }
                    }
                    repeat = task
                    handler.postDelayed(task, 420)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                repeat?.let { handler.removeCallbacks(it) }
                repeat = null
                pressed = null
                invalidate()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        repeat?.let { handler.removeCallbacks(it) }
    }
}

/** 设置类面板的一行 */
sealed class Opt {
    class Toggle(val title: String, val sub: String?, val on: Boolean, val onChange: (Boolean) -> Unit) : Opt()
    class Segment(val title: String, val options: List<String>, val index: Int, val onSel: (Int) -> Unit) : Opt()
    class Action(val title: String, val sub: String?, val button: String, val onClick: () -> Unit) : Opt()
    class Note(val text: String) : Opt()
}

fun optionList(context: Context, skin: Skin, opts: List<Opt>): ScrollView {
    val col = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = context.dp(10f).toInt()
        setPadding(p, context.dp(4f).toInt(), p, p)
    }
    for (o in opts) {
        if (o is Opt.Note) {
            col.addView(TextView(context).apply {
                text = o.text
                textSize = 12.5f
                setTextColor(skin.barFg)
                setPadding(context.dp(6f).toInt(), context.dp(8f).toInt(), context.dp(6f).toInt(), context.dp(4f).toInt())
            }, lp(MATCH, WRAP))
            continue
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(skin.keyBg, context.dp(12f))
            val p = context.dp(14f).toInt()
            setPadding(p, context.dp(10f).toInt(), context.dp(10f).toInt(), context.dp(10f).toInt())
        }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val title = when (o) { is Opt.Toggle -> o.title; is Opt.Segment -> o.title; is Opt.Action -> o.title; else -> "" }
        val sub = when (o) { is Opt.Toggle -> o.sub; is Opt.Action -> o.sub; else -> null }
        texts.addView(TextView(context).apply { text = title; textSize = 15f; setTextColor(skin.keyFg) })
        if (sub != null) texts.addView(TextView(context).apply { text = sub; textSize = 12f; setTextColor(skin.barFg) })
        row.addView(texts, lp(0, WRAP, 1f))
        when (o) {
            is Opt.Toggle -> row.addView(ToggleView(context, skin, o.on, o.onChange), lp(WRAP, WRAP))
            is Opt.Segment -> row.addView(segmented(context, skin, o.options, o.index, o.onSel), lp(WRAP, WRAP))
            is Opt.Action -> row.addView(TextView(context).apply {
                text = o.button
                textSize = 13.5f
                setTextColor(skin.accFg)
                background = roundBg(skin.accBg, context.dp(16f))
                val p = context.dp(14f).toInt()
                setPadding(p, context.dp(6f).toInt(), p, context.dp(6f).toInt())
                setOnClickListener { o.onClick() }
            }, lp(WRAP, WRAP))
            else -> Unit
        }
        col.addView(row, lp(MATCH, WRAP).apply { topMargin = context.dp(6f).toInt() })
    }
    return ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(col) }
}

/** 键盘最下面一条：左边切换输入法，右边剪贴板（照截图 1 的红框） */
class BottomStrip(context: Context, private val onKeyboard: () -> Unit, private val onClip: () -> Unit) : View(context) {
    var floating=false
        set(value) {if(field!=value){field=value;cancelCursorGesture();floatPointer=MotionEvent.INVALID_POINTER_ID;requestLayout();invalidate()}}
    var onFloatMove:(Float,Float)->Unit={_,_->}
    var onFloatEnd:()->Unit={}
    var onFloatStart:()->Unit={}
    var onFloatReset:()->Unit={}
    var floatingAdjusting=false
        set(value) {field=value;contentDescription=if(value)"悬浮调节：右下角重置，中间拖动" else "收起键盘，拖动中间灰条移动，剪贴板";invalidate()}
    private var floatGrabbed=false
    private var floatPointer=MotionEvent.INVALID_POINTER_ID
    private var floatZone=0
    private var floatDownX=0f
    private var floatDownY=0f
    private var floatLastX=0f
    private var floatLastY=0f
    private val touchSlop=android.view.ViewConfiguration.get(context).scaledTouchSlop
    var cursorEnabled=false
        set(value) {field=value;if(!value)cancelCursorGesture()}
    var onCursor:(Int,Int)->Unit = {_,_->}
    var onCursorModeChange:(Boolean)->Unit = {}
    private var cursorDragging=false
    private var cursorTouch=false
    fun cancelCursorGesture() {
        if(cursorDragging) {
            cursorDragging=false
            onCursorModeChange(false)
        }
        cursorTouch=false
    }
    private var dragX=0f
    private var dragY=0f
    private var moved=false
    var uiScale = 1f
        set(v) { if(field!=v) {field=v;icons.scale=v;requestLayout();invalidate() } }
    private val d get() = resources.displayMetrics.density * uiScale
    private val icons = Icons(context)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    var skin: Skin = Skins.KONGYE
        set(v) { field = v; invalidate() }
    var cursorMode: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** 系统手势区或导航栏的高度：图标画在它上面 */
    var inset = 0
        set(v) { field = v; requestLayout() }
    /** 键盘调节里的“底部留白”：加在图标下面 */
    var extra = 0
        set(v) { if (v != field) { field = v; requestLayout() } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),if(floating)(40*d).toInt() else max((40 * d).toInt(), inset + (24 * d).toInt()) + extra)
    }

    override fun onDraw(c: Canvas) {
        val cy = if(floating)height/2f else (height - inset - extra) / 2f + (if (inset < 30 * d) inset / 4f else 0f)
        if(floating && floatingAdjusting) {
            icons.draw(c,R.drawable.ic_reset,width-30*d,cy,18f,skin.barFg)
        } else {
            icons.draw(c, R.drawable.ic_chevron_down, 30 * d, cy, 22f, skin.barFg)
            icons.draw(c, R.drawable.ic_clip, width - 30 * d, cy, 22f, skin.barFg)
        }
        if(floating) {
            fill.color=withAlpha(skin.barFg,115)
            val half=min(24*d,width*.11f)
            c.drawRoundRect(width/2f-half,cy-1.8f*d,width/2f+half,cy+1.8f*d,2*d,2*d,fill)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if(floating)return floatingTouch(e)
        if(e.actionMasked==MotionEvent.ACTION_DOWN) {
            cancelCursorGesture()
            dragX=e.x;dragY=e.y;moved=false
            cursorTouch=cursorEnabled && e.x>70*d && e.x<width-70*d
        }
        if(e.actionMasked==MotionEvent.ACTION_MOVE && cursorTouch) {
            val dx=e.x-dragX;val dy=e.y-dragY
            if(kotlin.math.abs(dx)>12*d || kotlin.math.abs(dy)>22*d) {
                if(!cursorDragging) {
                    cursorDragging=true
                    onCursorModeChange(true)
                }
                moved=true
                onCursor(if(kotlin.math.abs(dx)>12*d)if(dx>0)1 else -1 else 0,
                    if(kotlin.math.abs(dy)>22*d)if(dy>0)1 else -1 else 0)
                dragX=e.x;dragY=e.y
            }
        }
        if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) {
            cancelCursorGesture()
            if(e.actionMasked==MotionEvent.ACTION_UP && !moved) {
                if(e.x<70*d)onKeyboard() else if(e.x>width-70*d)onClip()
            }
        }
        return true
    }

    private fun floatingTouch(e:MotionEvent):Boolean {
        if(e.actionMasked==MotionEvent.ACTION_DOWN) {
            floatPointer=e.getPointerId(0);moved=false;floatGrabbed=false
            floatZone=if(e.x<min(70*d,width*.3f))1 else if(e.x>width-min(70*d,width*.3f))2 else 0
            floatDownX=e.rawX;floatDownY=e.rawY;floatLastX=e.rawX;floatLastY=e.rawY
            if(floatZone==0) {
                floatGrabbed=true;onFloatStart()
            }
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if(floatPointer==MotionEvent.INVALID_POINTER_ID)return true
        val index=e.findPointerIndex(floatPointer)
        val finishing=e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL ||
            e.actionMasked==MotionEvent.ACTION_POINTER_UP && e.getPointerId(e.actionIndex)==floatPointer
        if(index>=0 && (e.actionMasked==MotionEvent.ACTION_MOVE || finishing && e.actionMasked!=MotionEvent.ACTION_CANCEL)) {
            val x=e.rawX+e.getX(index)-e.x;val y=e.rawY+e.getY(index)-e.y
            if(kotlin.math.abs(x-floatDownX)>touchSlop || kotlin.math.abs(y-floatDownY)>touchSlop)moved=true
            if(floatZone==0 && floatGrabbed) {
                onFloatMove(x-floatLastX,y-floatLastY)
                floatLastX=x;floatLastY=y
            }
        }
        if(finishing) {
            if(floatZone==0 && floatGrabbed)onFloatEnd()
            else if(e.actionMasked!=MotionEvent.ACTION_CANCEL && !moved && index>=0) {
                if(!floatingAdjusting && floatZone==1 && e.getX(index)<min(70*d,width*.3f))onKeyboard()
                else if(floatZone==2 && e.getX(index)>width-min(70*d,width*.3f)) {if(floatingAdjusting)onFloatReset() else onClip()}
            }
            floatPointer=MotionEvent.INVALID_POINTER_ID
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        floatPointer=MotionEvent.INVALID_POINTER_ID
        cancelCursorGesture()
        super.onDetachedFromWindow()
    }
}

/** 面板容器：面板和键盘一样高，叠在键盘位置上。高度固定取键盘的，免得面板内容把输入法撑高 */
class PanelHost(context: Context) : FrameLayout(context) {
    var heightOf: () -> Int = { 0 }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(heightOf(), MeasureSpec.EXACTLY))
    }
}
