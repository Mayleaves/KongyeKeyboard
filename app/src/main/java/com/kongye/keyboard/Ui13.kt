package com.kongye.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 键盘里用的滑条（不依赖 Compose） */
class SliderView(
    context: Context,
    private val skin: Skin,
    private var value: Float,
    private val min: Float,
    private val max: Float,
    private val format: (Float) -> String,
    private val onChange: (Float) -> Unit,
    private val onDone: (Float) -> Unit = {},
    private val onStart: () -> Unit = {},
) : View(context) {
    private val d = resources.displayMetrics.density
    private val drawing = SliderDrawing()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (46 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val fraction = ((value - min) / (max - min)).coerceIn(0f, 1f)
        val labelSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        drawing.draw(canvas, width.toFloat(), 14 * d, d, fraction,
            withAlpha(skin.candFg, if (skin.dark) 38 else 22),
            if (isEnabled) skin.candHi else skin.barFg, skin.barFg, 35 * d, labelSize, format(value))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onStart()
                value = min + (max - min) * drawing.fractionAt(event.x, width.toFloat(), d)
                onChange(value)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onDone(value)
            }
        }
        return true
    }
}


/** 按住连发的按钮（删除） */
@SuppressLint("ClickableViewAccessibility")
internal fun View.repeatOnHold(action: () -> Unit) {
    var held = false
    val task = object : Runnable {
        override fun run() { if (!held || !isAttachedToWindow) return; action(); if (held && isAttachedToWindow) postDelayed(this, 60) }
    }
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { held=true; v.isPressed=true; action(); if (held && v.isAttachedToWindow) v.postDelayed(task,420) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held=false; v.isPressed=false; v.removeCallbacks(task) }
        }
        true
    }
    addOnAttachStateChangeListener(object: View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v:View) {}
        override fun onViewDetachedFromWindow(v:View) { held=false; v.removeCallbacks(task) }
    })
}

/**
 * 符号面板（照截图）：上面是键帽样式的符号网格（7 列，长的符号 3 列），可以上下滑；
 * 最下面一行：回到中文/英文、123、可横滑的分类（常用、最近、中、英……）、删除。输入后不退出。
 */
class SymbolBoard(
    context: Context,
    private val skin: Skin,
    private val catsProvider: () -> List<Pair<String, List<String>>>,
    startCat: Int,
    onCat: (Int) -> Unit,
    private val onSym: (String) -> Unit,
    onBack: () -> Unit,
    onNum: () -> Unit,
    onDel: () -> Unit,
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private var curCat = startCat
    private val pager = CategoryPager(context)

    init {
        orientation = VERTICAL
        val initialCats = catsProvider()
        addView(pager, lp(MATCH, 0, 1f))
        val shadowDrop=if(skin.keyShadow==0)0 else max(1,kotlin.math.round(d).toInt())
        val bottom = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((5 * d).toInt(), (4 * d).toInt(), (5 * d).toInt(), (6 * d).toInt()-shadowDrop)
        }
        val keyH = (44 * d).toInt()+shadowDrop
        fun modKey(label: String?, icon: Int, w: Float, f: () -> Unit, repeat: Boolean = false): View {
            val v: View = if (icon != 0) IconButton(context, icon, skin.modFg, 22f) {} else TextView(context).apply {
                text = label; textSize = 16f; gravity = Gravity.CENTER; setTextColor(skin.modFg)
                if(label=="123")typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            }
            v.background = skin.raisedKeyBackground(skin.modBg,d)
            if (repeat) v.repeatOnHold(f) else v.setOnClickListener { f() }
            bottom.addView(v, lp(0, keyH, w).apply { marginEnd = (5 * d).toInt() })
            return v
        }
        modKey("123", 0, 1.25f, onNum)
        modKey(null, R.drawable.ic_back, 1.25f, onBack).contentDescription="返回"
        val tabs=CategoryLabels(initialCats.map {it.first},curCat) {pager.select(it)}
        val scroller=HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled=false
            background=skin.raisedKeyBackground(skin.modBg,d)
            clipToOutline=true
        }
        fun centered(index:Int):Float {
            val center=tabs.centerOf(index)
            return (center-scroller.width/2f).coerceIn(0f,(tabs.width-scroller.width).coerceAtLeast(0).toFloat())
        }
        pager.onProgress={from,to,fraction ->
            tabs.progress(from,to,fraction)
            val target=centered(from)+(centered(to)-centered(from))*fraction
            scroller.scrollTo(kotlin.math.round(target).toInt(),0)
        }
        scroller.addView(tabs)
        bottom.addView(scroller, lp(0, keyH, 4.6f).apply { marginEnd = (5 * d).toInt() })
        modKey(null, R.drawable.ic_del, 1.25f, onDel, repeat = true).let { (it.layoutParams as LayoutParams).marginEnd = 0 }
        addView(bottom, lp(MATCH, WRAP))
        pager.pages(initialCats.size, curCat, { index ->
            ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(SymGrid(catsProvider().getOrNull(index)?.second.orEmpty())) }
        }) { index -> curCat=index;onCat(index);tabs.progress(index,index,0f) }
        scroller.post {scroller.scrollTo(kotlin.math.round(centered(curCat)).toInt(),0)}
    }

    /** Fixed label widths; the pill, underline and scrolling share the page's progress. */
    private inner class CategoryLabels(names:List<String>,selected:Int,onPick:(Int)->Unit):LinearLayout(context) {
        private val fill=Paint(Paint.ANTI_ALIAS_FLAG)
        private val contour=Path()
        private val corners=FloatArray(8)
        private var from=selected
        private var to=selected
        private var fraction=0f
        init {
            orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setWillNotDraw(false)
            val measure=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=15.5f*d;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)}
            names.forEachIndexed {i,name ->
                addView(TextView(context).apply {
                    text=name;textSize=15.5f;gravity=Gravity.CENTER;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
                    setTextColor(if(i==selected) skin.candFg else skin.barFg)
                    setOnClickListener {onPick(i)}
                },lp(kotlin.math.ceil(measure.measureText(name)+30*d).toInt(),(44*d).toInt()))
            }
        }
        fun centerOf(index:Int):Float=getChildAt(index)?.let {(it.left+it.right)/2f} ?: 0f
        fun progress(start:Int,end:Int,value:Float) {
            from=start;to=end;fraction=value
            for(i in 0 until childCount) {
                val weight=when {from==to -> if(i==from) 1f else 0f;i==from -> 1f-fraction;i==to -> fraction;else -> 0f}
                (getChildAt(i) as TextView).setTextColor(mix(skin.barFg,skin.candFg,weight))
            }
            invalidate()
        }
        override fun onDraw(c:Canvas) {
            super.onDraw(c)
            val start=getChildAt(from) ?: return
            val end=getChildAt(to) ?: return
            val left=start.left+(end.left-start.left)*fraction
            val right=start.right+(end.right-start.right)*fraction
            fill.color=withAlpha(skin.candFg,22)
            skin.keyPath(contour,RectF(left,0f,right,height.toFloat()),d,corners)
            c.drawPath(contour,fill)
            fill.color=skin.candHi
            val center=(left+right)/2f
            c.drawRoundRect(RectF(center-10*d,height-4*d,center+10*d,height-2*d),d,d,fill)
        }
    }

    private inner class SymGrid(var items: List<String>) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val contour=Path()
        private val corners=FloatArray(8)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val cols get() = if (items.any { it.length > 3 }) 3 else 7
        private val pad get() = 5 * d
        private val gap get() = 5 * d
        private val cellH get() = 44 * d
        private var pressed = -1
        private var downX = 0f
        private var downY = 0f
        private val slop = ViewConfiguration.get(context).scaledTouchSlop

        fun updateItems(newItems: List<String>) {
            items = newItems
            pressed = -1
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val rows = max(1, ceil(items.size / cols.toFloat()).toInt())
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (2 * pad + rows * cellH + (rows - 1) * gap).toInt())
        }

        private fun cell(i: Int): RectF {
            val cw = (width - 2 * pad - (cols - 1) * gap) / cols
            val x = pad + (i % cols) * (cw + gap)
            val y = pad + (i / cols) * (cellH + gap)
            return RectF(x, y, x + cw, y + cellH)
        }

        override fun onDraw(c: Canvas) {
            if (items.isEmpty()) {
                text.textSize = 13.5f * d
                text.color = skin.barFg
                c.drawText("还没有用过的符号", width / 2f, 40 * d, text)
                return
            }
            for ((i, s) in items.withIndex()) {
                val r = cell(i)
                skin.keyPath(contour,r,d,corners)
                if (skin.keyShadow != 0) {
                    fill.color = skin.keyShadow
                    c.save();c.translate(0f,d);c.drawPath(contour,fill);c.restore()
                }
                fill.color = if (i == pressed) skin.keyDown else skin.keyBg
                c.drawPath(contour,fill)
                text.color = skin.keyFg
                text.textSize = (if (s.length > 6) 13 else if (s.length > 2) 16 else 21) * d
                val fm = text.fontMetrics
                c.drawText(s, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, text)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    pressed = items.indices.firstOrNull { cell(it).contains(e.x, e.y) } ?: -1
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> if (pressed >= 0 && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) { pressed = -1; invalidate() }
                MotionEvent.ACTION_UP -> {
                    items.getOrNull(pressed)?.let(onSym)
                    pressed = -1
                    invalidate()
                }
                MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
            }
            return true
        }
    }
}

/** 键盘调节时的临时设置；点“完成”才保存 */
data class Adjust(
    var scale: Float, var opacity: Float, var padL: Int, var padR: Int, var padB: Int,
    var split: Boolean = false, var floating: Boolean = false,
    var floatWidth: Float = .86f, var floatX: Float = 0f, var floatY: Float = 0f,
    var splitGap:Float=72f,var splitSize:Float=1f,
)

/**
 * 键盘调节：盖在键盘上。顶上的手柄上下拖改高度，左右两边的手柄横拖把键盘收窄；
 * 上下边调高度，左右边调宽度，四角同时缩放；悬浮时另有移动手柄。
 */
class AdjustOverlay(
    context: Context, private val skin: Skin, private val a: Adjust,
    floating: Boolean, private val onLive: () -> Unit,
    onFloating: () -> Unit, onMove: (Float, Float) -> Unit,
    onReset: () -> Unit, onDone: () -> Unit,
) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val accent = skin.candHi
    private val cardBg = if (skin.dark) android.graphics.Color.parseColor("#F224262C") else android.graphics.Color.parseColor("#F7FFFFFF")
    private val cardBorder = if (skin.dark) withAlpha(android.graphics.Color.WHITE, 28) else withAlpha(android.graphics.Color.BLACK, 18)
    private val titleFg = if (skin.dark) android.graphics.Color.parseColor("#F1F3F6") else android.graphics.Color.parseColor("#1F2329")
    private val subFg = if (skin.dark) android.graphics.Color.parseColor("#9AA1AC") else android.graphics.Color.parseColor("#6B7280")
    private val pillBg = if (skin.dark) android.graphics.Color.parseColor("#343741") else android.graphics.Color.parseColor("#EFF1F5")
    private val pillFg = if (skin.dark) android.graphics.Color.parseColor("#E5E7EB") else android.graphics.Color.parseColor("#374151")

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f * d; strokeCap = Paint.Cap.ROUND }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG)

    private val card = LinearLayout(context)
    private val sizeInfo = TextView(context)
    private val controls=LinearLayout(context).apply {orientation=LinearLayout.VERTICAL}
    private val buttonViews = ArrayList<LinearLayout>()
    private var resizing = false

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false

        // 悬浮毛玻璃感控制卡片：带圆角描边与柔和投影，拖动边框时自动变透明方便观察底下键盘
        card.orientation = LinearLayout.VERTICAL
        card.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(cardBg)
            cornerRadius = 20 * d
            setStroke((1 * d).toInt().coerceAtLeast(1), cardBorder)
        }
        card.elevation = (if (skin.dark) 12 else 9) * d
        card.setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())

        // 1. 顶部尺寸状态栏（悬浮模式下按住此栏可直接拖动键盘位置）
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (4 * d).toInt())
        }
        sizeInfo.textSize = 11.5f
        sizeInfo.setTextColor(subFg)
        header.addView(sizeInfo, lp(0, WRAP, 1f))
        val hintChip = TextView(context).apply {
            text = if (floating) "✥ 按住移位" else "拖动边框缩放"
            textSize = 11f
            setTextColor(if (floating) accent else withAlpha(subFg, 190))
            if (floating) {
                typeface = Typeface.DEFAULT_BOLD
                background = roundBg(withAlpha(accent, if (skin.dark) 40 else 22), 10 * d)
                setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
            }
        }
        header.addView(hintChip, lp(WRAP, WRAP))
        if (floating) {
            var hx = 0f; var hy = 0f; var hStart = a.copy()
            @SuppressLint("ClickableViewAccessibility")
            header.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        hx = e.rawX; hy = e.rawY; hStart = a.copy()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        fadeCard(0.22f)
                    }
                    MotionEvent.ACTION_MOVE -> onMove(hStart.floatX + (e.rawX - hx), hStart.floatY + (e.rawY - hy))
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fadeCard(1f)
                }
                true
            }
        }
        card.addView(header, lp(MATCH, WRAP))
        card.addView(ScrollView(context).apply {isFillViewport=false;isVerticalScrollBarEnabled=true;addView(controls,lp(MATCH,WRAP))},lp(MATCH,0,1f))

        // 2. 底部留白滑条行（悬浮模式下自动置灰）
        val blankSlider = SliderView(
            context, skin, a.padB.toFloat(), 0f, 120f,
            format = { "${kotlin.math.round(it).toInt()} dp" },
            onChange = {
                val next = kotlin.math.round(it).toInt()
                if (a.padB != next) { a.padB = next; refresh(); onLive() }
            },
            onDone = { fadeCard(1f) },
            onStart = { if (!floating) fadeCard(0.28f) },
        ).apply { isEnabled = !floating }
        controls.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = if(floating)View.GONE else View.VISIBLE
            addView(TextView(context).apply {
                text = "底部留白"
                textSize = 13f
                setTextColor(titleFg)
            }, lp((58 * d).toInt(), WRAP))
            addView(blankSlider, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP))

        fun splitControl(title:String,min:Float,max:Float,value:Float,format:(Float)->String,onValue:(Float)->Unit) {
            val line=LinearLayout(context).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            val label=TextView(context).apply {text=title;textSize=12f;setTextColor(titleFg)}
            line.addView(label,lp((68*d).toInt(),WRAP))
            line.addView(SliderView(context, skin, value, min, max, format, onChange = { onValue(it); onLive() }), lp(0, WRAP, 1f))
            controls.addView(line,lp(MATCH,WRAP))
        }
        splitControl("分体间距",24f,220f,a.splitGap, { "${kotlin.math.round(it).toInt()} dp" }) {
            a.splitGap=kotlin.math.round(it)
        }
        splitControl("按键尺寸",.7f,1f,a.splitSize, { "${kotlin.math.round(it * 100).toInt()}%" }) {
            a.splitSize=it
        }

        // 3. 底部操作按钮行：重置 / 悬浮 / 分体 / 确认（与重置统一灰底）
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        fun styleButton(view: LinearLayout, kind: Int, active: Boolean) {
            val iconView = view.getChildAt(0) as ImageView
            val textView = view.getChildAt(1) as TextView
            when {
                kind == 2 -> {
                    view.background = roundBg(skin.accBg, 12 * d)
                    iconView.setColorFilter(skin.accFg)
                    textView.setTextColor(skin.accFg)
                    textView.typeface = Typeface.DEFAULT_BOLD
                }
                active -> {
                    view.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(withAlpha(accent, if (skin.dark) 48 else 24))
                        cornerRadius = 12 * d
                        setStroke((1.2f * d).toInt().coerceAtLeast(1), withAlpha(accent, 150))
                    }
                    iconView.setColorFilter(accent)
                    textView.setTextColor(accent)
                    textView.typeface = Typeface.DEFAULT_BOLD
                }
                else -> {
                    view.background = roundBg(pillBg, 12 * d)
                    iconView.setColorFilter(pillFg)
                    textView.setTextColor(pillFg)
                    textView.typeface = Typeface.DEFAULT
                }
            }
        }
        fun addActionButton(title: String, icon: Int, kind: Int, active: Boolean = false, isLast: Boolean = false, action: () -> Unit): LinearLayout {
            val b = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(ImageView(context).apply { setImageResource(icon) }, lp((15 * d).toInt(), (15 * d).toInt()))
                addView(TextView(context).apply {
                    text = title
                    textSize = 13f
                    maxLines = 1
                    gravity = Gravity.CENTER
                }, lp(WRAP, WRAP).apply { leftMargin = (4 * d).toInt() })
                contentDescription=title
                setOnClickListener { action() }
            }
            styleButton(b, kind, active)
            buttonViews.add(b)
            buttons.addView(b, lp(0, (36 * d).toInt(), 1f).apply {
                if (!isLast) marginEnd = (6 * d).toInt()
            })
            return b
        }
        addActionButton("重置", R.drawable.ic_reset, kind = 0, action = onReset)
        addActionButton("悬浮", R.drawable.ic_float, kind = 1, active = floating, action = onFloating)
        lateinit var splitBtn: LinearLayout
        splitBtn = addActionButton("分体", R.drawable.ic_split_layout, kind = 1, active = a.split) {
            a.split = !a.split
            onLive()
            styleButton(splitBtn, kind = 1, active = a.split)
        }
        addActionButton("确认", R.drawable.ic_done, kind = 0, isLast = true, action = onDone)
        card.addView(buttons, lp(MATCH, WRAP))

        addView(card, LayoutParams(MATCH, WRAP, Gravity.CENTER).apply {
            leftMargin = (22 * d).toInt()
            rightMargin = (22 * d).toInt()
        })

        // 四边与四角缩放手柄（悬浮模式下顶部留给拖动条区域同样支持移位）
        addView(Handle { _, dy, start -> resize(start, 0f, dy, vertical = -1) },
            LayoutParams((90 * d).toInt(), (24 * d).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        if (floating) {
            addView(Handle { dx, dy, start ->
                onMove(start.floatX + dx, start.floatY + dy)
            }, LayoutParams((140 * d).toInt(), (28 * d).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (24 * d).toInt() })
        }
        addView(Handle { dx, _, start -> resize(start, dx, 0f, horizontal = -1) },
            LayoutParams((22 * d).toInt(), MATCH, Gravity.START).apply { topMargin = (28 * d).toInt(); bottomMargin = (28 * d).toInt() })
        addView(Handle { dx, _, start -> resize(start, dx, 0f, horizontal = 1) },
            LayoutParams((22 * d).toInt(), MATCH, Gravity.END).apply { topMargin = (28 * d).toInt(); bottomMargin = (28 * d).toInt() })
        addView(Handle { _, dy, start -> resize(start, 0f, dy, vertical = 1) },
            LayoutParams((90 * d).toInt(), (24 * d).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        for (right in listOf(false, true)) for (bottom in listOf(false, true)) addView(Handle { dx, dy, start ->
            resize(start, dx, dy, if (right) 1 else -1, if (bottom) 1 else -1)
        }, LayoutParams((28 * d).toInt(), (28 * d).toInt(), (if (right) Gravity.END else Gravity.START) or (if (bottom) Gravity.BOTTOM else Gravity.TOP)))
        refresh()
    }



    private fun fadeCard(targetAlpha: Float) {
        card.animate().alpha(targetAlpha).setDuration(if (targetAlpha < 1f) 110L else 160L).start()
    }

    private fun setResizing(active: Boolean) {
        if (resizing == active) return
        resizing = active
        fadeCard(if (active) 0.12f else 1f)
        invalidate()
    }

    private fun resize(start: Adjust, dx: Float, dy: Float, horizontal: Int = 0, vertical: Int = 0) {
        val screen = resources.displayMetrics.widthPixels.toFloat()
        if (vertical != 0) {
            val scalePixels = 4 * skin.keyH * d
            a.scale = (start.scale + vertical * dy / scalePixels).coerceIn(.7f, 1.5f)
            if (a.floating && vertical < 0) a.floatY = start.floatY - (a.scale - start.scale) * scalePixels
        }
        if (horizontal != 0) {
            if (a.floating) {
                a.floatWidth = (start.floatWidth + horizontal * dx / screen).coerceIn(FloatingKeyboard.widthRange(screen,resources.displayMetrics.heightPixels.toFloat()))
                if (horizontal < 0) a.floatX = start.floatX + (start.floatWidth - a.floatWidth) * screen
            } else {
                val maxTotalPad = (screen / d * .45f).toInt()
                if (horizontal < 0) a.padL = kotlin.math.round(start.padL + dx / d).toInt().coerceIn(0, (maxTotalPad - start.padR).coerceAtLeast(0))
                else a.padR = kotlin.math.round(start.padR - dx / d).toInt().coerceIn(0, (maxTotalPad - start.padL).coerceAtLeast(0))
            }
        }
        onLive()
    }

    private fun refresh() {
        val screenDp = (resources.displayMetrics.widthPixels / d).coerceAtLeast(1f)
        val widthPct = if (a.floating) kotlin.math.round(a.floatWidth * 100).toInt()
        else kotlin.math.round((screenDp - a.padL - a.padR) / screenDp * 100).toInt().coerceIn(55, 100)
        sizeInfo.text = "高度 ${kotlin.math.round(a.scale * 100).toInt()}%  ·  宽度 $widthPct%"
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val w=MeasureSpec.getSize(widthMeasureSpec)
        val available=MeasureSpec.getSize(heightMeasureSpec)
        val compact=w<275*d
        val lpCard=card.layoutParams as LayoutParams
        lpCard.height=minOf((300*d).toInt(),(available-24*d).toInt()).coerceAtLeast(1)
        lpCard.leftMargin=((if(compact)14 else 22)*d).toInt()
        lpCard.rightMargin=lpCard.leftMargin
        buttonViews.forEach { b ->
            b.orientation=if(compact)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            val label=b.getChildAt(1) as TextView
            label.visibility=View.VISIBLE;label.textSize=if(compact)11f else 13f
            (label.layoutParams as LinearLayout.LayoutParams).apply {leftMargin=if(compact)0 else (4*d).toInt();topMargin=if(compact)(3*d).toInt() else 0}
            b.layoutParams.height=((if(compact)48 else 36)*d).toInt()
        }
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val edge = (24 * d).toInt(); val half = (48 * d).toInt()
            systemGestureExclusionRects = listOf(
                android.graphics.Rect(0, (h / 2 - half).coerceAtLeast(0), edge, (h / 2 + half).coerceAtMost(h)),
                android.graphics.Rect((w - edge).coerceAtLeast(0), (h / 2 - half).coerceAtLeast(0), w, (h / 2 + half).coerceAtMost(h)),
            )
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = 2.5f * d
        val r = 14 * d

        // 1. 柔和细线外框，清晰标示当前键盘边界而不遮挡工具栏与底栏图标
        borderPaint.color = withAlpha(accent, if (resizing) 190 else if (skin.dark) 105 else 80)
        c.drawRoundRect(RectF(inset, inset, w - inset, h - inset), r, r, borderPaint)

        // 2. 四角小巧精致的圆弧角标（总跨度仅 16dp，完全避开角落图标）
        cornerPaint.color = withAlpha(accent, if (resizing) 255 else 215)
        val path = Path()
        val arm = 16 * d
        for (right in listOf(false, true)) for (bottom in listOf(false, true)) {
            val x = if (right) w - inset else inset
            val y = if (bottom) h - inset else inset
            val sx = if (right) -1 else 1
            val sy = if (bottom) -1 else 1
            path.moveTo(x + sx * arm, y)
            path.lineTo(x + sx * r, y)
            path.quadTo(x, y, x, y + sy * r)
            path.lineTo(x, y + sy * arm)
        }
        c.drawPath(path, cornerPaint)

        // 3. 四边中点胶囊手柄
        handleFill.color = withAlpha(accent, if (resizing) 255 else 210)
        val pillLen = 28 * d
        val pillThick = 3.6f * d
        val pr = pillThick / 2
        c.drawRoundRect(RectF(w / 2 - pillLen / 2, inset - pr, w / 2 + pillLen / 2, inset + pr), pr, pr, handleFill)
        c.drawRoundRect(RectF(w / 2 - pillLen / 2, h - inset - pr, w / 2 + pillLen / 2, h - inset + pr), pr, pr, handleFill)
        c.drawRoundRect(RectF(inset - pr, h / 2 - pillLen / 2, inset + pr, h / 2 + pillLen / 2), pr, pr, handleFill)
        c.drawRoundRect(RectF(w - inset - pr, h / 2 - pillLen / 2, w - inset + pr, h / 2 + pillLen / 2), pr, pr, handleFill)
    }

    private inner class Handle(private val drag: (Float, Float, Adjust) -> Unit) : View(context) {
        private var x0 = 0f
        private var y0 = 0f
        private var start = a.copy()

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; start = a.copy()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    setResizing(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    drag(e.rawX - x0, e.rawY - y0, start)
                    refresh()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setResizing(false)
            }
            return true
        }
    }
}

/** 剪贴板搜索时，输入条下面一排实时的搜索结果（还是剪贴板卡片的样子），点一下上屏 */
class ClipSearchRow(context: Context, private val skin: Skin, list: List<Clip>, query: String, onPaste: (Clip) -> Unit) : HorizontalScrollView(context) {
    private val d = resources.displayMetrics.density

    init {
        isHorizontalScrollBarEnabled = false
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (2 * d).toInt()) }
        if (list.isEmpty()) row.addView(TextView(context).apply {
            text = if (query.isBlank()) "输入要找的内容，结果会显示在这里" else "没有找到“$query”"
            textSize = 13f
            setTextColor(skin.barFg)
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), 0, 0, 0)
        }, LinearLayout.LayoutParams(WRAP, (72 * d).toInt()))
        for (c in list.take(40)) {
            val card = FrameLayout(context).apply {
                background = roundBg(skin.keyBg, 12 * d)
                setPadding((9 * d).toInt(), (7 * d).toInt(), (9 * d).toInt(), (7 * d).toInt())
                setOnClickListener { onPaste(c) }
            }
            val img = ClipStore.imageFile(c)
            if (img != null && img.exists()) {
                BitmapFactory.decodeFile(img.path, BitmapFactory.Options().apply { inSampleSize = 6 })?.let { bmp ->
                    card.addView(ImageView(context).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = roundBg(skin.modBg, 8 * d) })
                }
            } else card.addView(TextView(context).apply {
                text = c.text; textSize = 13f; setLines(3); ellipsize = TextUtils.TruncateAt.END; setTextColor(skin.keyFg)
            })
            row.addView(card, LinearLayout.LayoutParams((140 * d).toInt(), (72 * d).toInt()).apply { marginEnd = (6 * d).toInt() })
        }
        addView(row)
    }
}

/**
 * 语音面板：用中央声波显示音量，底部主按钮随录音状态变化。
 */
class VoiceBoard(
    context: Context,
    private val skin: Skin,
    dialect: Int,
    private val needPermission: Boolean,
    onDialect: (Int) -> Unit,
    onStart: () -> Unit,
    onFinish: () -> Unit,
    onPermission: () -> Unit,
    onCollapse: (() -> Unit)? = null,
    onPolish: (() -> Unit)? = null,
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val statusView = TextView(context)
    private val primary = TextView(context)
    private var polishButton: TextView? = null
    private var cancelPolishButton: TextView? = null
    private val wave = Wave()
    private var active = false
    private var hasText = false
    private var stopping = false
    private var polishing = false

    init {
        orientation = VERTICAL
        val inset = (12 * d).toInt()
        val iconSize = (38*d).toInt()
        val controls = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(inset, (8*d).toInt(), inset, 0)
        }
        controls.addView(segmented(context, skin, listOf("普通话", "四川话"), dialect, 10f, 5f, 13f, onDialect), lp(WRAP, WRAP))
        controls.addView(View(context), lp(0, 1, 1f))
        if (onCollapse != null) controls.addView(IconButton(context,R.drawable.ic_voice_minimize,skin.keyFg,20f,onCollapse).apply {
            contentDescription="收起"
            tooltipText="收起听写面板"
        },lp(iconSize,iconSize))
        addView(controls, lp(MATCH, WRAP))
        addView(wave, lp(MATCH, 0, 1f))

        statusView.apply {
            textSize=12f
            gravity=Gravity.CENTER
            setTextColor(skin.barFg)
            maxLines=2
            ellipsize=TextUtils.TruncateAt.END
            setPadding(inset,0,inset,0)
            visibility=GONE
        }
        addView(statusView,lp(MATCH,WRAP))

        fun action(label: String, onClick: () -> Unit) = TextView(context).apply {
            text = label
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER
            minHeight = (36 * d).toInt()
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            setTextColor(skin.candHi)
            background = null
            setOnClickListener { onClick() }
        }
        if (onPolish != null) {
            val polishControls=LinearLayout(context).apply {gravity=Gravity.CENTER}
            polishButton = action("润色", onPolish).also {
                it.visibility=GONE
                polishControls.addView(it,lp(WRAP,WRAP))
            }
            cancelPolishButton = action("取消润色", onPolish).also {
                it.visibility = GONE
                polishControls.addView(it, lp(WRAP, WRAP))
            }
            addView(polishControls,lp(MATCH,WRAP))
        }

        val footer = FrameLayout(context).apply {
            // 让按钮的投影在留白内自然消退，避免沿按钮底边被裁平。
            clipToPadding = false
            setPadding(inset, (4*d).toInt(), inset, (11*d).toInt())
        }
        primary.apply {
            gravity=Gravity.CENTER
            maxLines=1
            textSize=16f
            typeface=Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(skin.accFg)
            background=roundBg(skin.accBg,22*d)
            elevation=3*d
            setOnClickListener {
                when {
                    active || hasText -> onFinish()
                    needPermission -> onPermission()
                    else -> onStart()
                }
            }
        }
        footer.addView(primary,FrameLayout.LayoutParams(WRAP,(44*d).toInt(),Gravity.CENTER))
        addView(footer,lp(MATCH,WRAP))
        update(false, "", false, false, false)
    }

    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val width=MeasureSpec.getSize(widthMeasureSpec)
        val available=(width-(24*d).toInt()).coerceAtLeast(1)
        val buttonWidth=(width*.38f).toInt().coerceAtLeast((132*d).toInt()).coerceAtMost(available)
        primary.layoutParams.width=buttonWidth
        val size=(buttonWidth/(6.2f*d)).coerceIn(11f,16.5f)
        val unit=android.util.TypedValue.COMPLEX_UNIT_SP
        if (primary.textSize!=android.util.TypedValue.applyDimension(unit,size,resources.displayMetrics)) {
            primary.setTextSize(unit,size)
        }
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }

    fun polishState(busy: Boolean, restore: Boolean) {
        polishing=busy
        polishButton?.apply {
            visibility = if (!busy && hasText && !active && !stopping) VISIBLE else GONE
            text = if (restore) "恢复原文" else "润色"
        }
        cancelPolishButton?.visibility = if (busy) VISIBLE else GONE
        refreshActions()
    }

    fun update(hasText: Boolean, status: String, listening: Boolean, active: Boolean, stopping: Boolean) {
        this.hasText=hasText
        this.active=active
        this.stopping=stopping
        val showStatus=status.isNotBlank() && status!="已暂停" && !status.startsWith("正在聆听") &&
            status!="请说话" && !(hasText && status.startsWith("需要麦克风权限"))
        statusView.visibility=if(showStatus)VISIBLE else GONE
        if(showStatus)statusView.text=status
        wave.active = listening
        refreshActions()
    }

    private fun refreshActions() {
        val label=when {
            stopping -> "正在识别…"
            active -> "说完了"
            hasText -> "返回键盘"
            needPermission -> "授权麦克风"
            else -> "开始说话"
        }
        if(primary.text!=label)primary.text=label
        primary.isEnabled=!polishing && !stopping
        primary.alpha=if(primary.isEnabled)1f else .55f
    }

    /** 系统与离线录音统一到约 0–10 的音量；底噪不抬高声波。 */
    fun level(rmsDb: Float) {
        wave.sample(((rmsDb - 1.2f) / 7f).coerceIn(0f, 1f))
    }

    fun spectrum(values: FloatArray) { wave.bands(values) }

    private class RibbonLayer(
        val amp: Float,
        val freq: Float,
        val speed: Float,
        val phase: Float,
        val widthDp: Float,
        val colorA: Int,
        val colorB: Int,
        val strokeAlpha: Float,
        val fillAlpha: Float,
    )

    /** 三层声波沿用皮肤的强调色和主按钮色，随音谱起伏。 */
    private inner class Wave : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val topPath = Path()
        private val ribbonPath = Path()
        private val steps = 72
        private val xs = FloatArray(steps + 1)
        private val ysTop = FloatArray(steps + 1)
        private val ysBot = FloatArray(steps + 1)
        private val envTable = FloatArray(steps + 1) { i ->
            val u = i.toFloat() / steps
            val s = kotlin.math.sin(Math.PI * u)
            (s * s).toFloat()
        }
        private val bandGoals = FloatArray(3)
        private val bandSmooth = FloatArray(3)
        private var lastSpectrum = 0L
        private var startedAt = android.os.SystemClock.uptimeMillis()
        private var lastFrameMs = 0L
        private var simTime = 0.0
        private var cachedW = 0
        private val strokeShaders = arrayOfNulls<LinearGradient>(3)
        private val fillShaders = arrayOfNulls<LinearGradient>(3)
        private var idleShader: LinearGradient? = null

        private val softAccent = mix(skin.accBg, skin.kbBg, .22f)
        private val layers = arrayOf(
            RibbonLayer(.62f, 2.1f, 2.5f, 1.5f, 1.8f, softAccent, skin.candHi, .52f, .07f),
            RibbonLayer(.84f, 3.1f, -2.8f, 0.6f, 2.1f, skin.accBg, softAccent, .68f, .08f),
            RibbonLayer(1.00f, 2.6f, 3.7f, 2.4f, 2.7f, skin.candHi, skin.accBg, .96f, .11f),
        )

        var active = false
            set(v) {
                if (field == v) return
                field = v
                if (!v) {
                    bandGoals.fill(0f)
                    lastSpectrum = 0L
                } else {
                    startedAt = android.os.SystemClock.uptimeMillis()
                    lastFrameMs = startedAt
                }
                postInvalidateOnAnimation()
            }

        private fun rgb(color: Int, alpha: Float): Int = withAlpha(color, (alpha * 255f).toInt())

        private fun ensureShaders(w: Float) {
            val wi = w.toInt()
            if (cachedW == wi && idleShader != null) return
            cachedW = wi
            val margin = w * .05f
            val end = w - margin
            for (idx in layers.indices) {
                val l = layers[idx]
                strokeShaders[idx] = LinearGradient(
                    margin, 0f, end, 0f,
                    intArrayOf(rgb(l.colorA, 0f), rgb(l.colorA, l.strokeAlpha), rgb(l.colorB, l.strokeAlpha), rgb(l.colorB, 0f)),
                    floatArrayOf(0f, .28f, .72f, 1f),
                    Shader.TileMode.CLAMP,
                )
                fillShaders[idx] = LinearGradient(
                    margin, 0f, end, 0f,
                    intArrayOf(rgb(l.colorA, 0f), rgb(l.colorA, 1f), rgb(l.colorB, 1f), rgb(l.colorB, 0f)),
                    floatArrayOf(0f, .35f, .68f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            val idleRgb = skin.candHi
            idleShader = LinearGradient(
                w * .08f, 0f, w * .92f, 0f,
                intArrayOf(rgb(idleRgb, 0f), rgb(idleRgb, .36f), rgb(idleRgb, 0f)),
                floatArrayOf(0f, .5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        fun bands(values: FloatArray) {
            if (!active || values.isEmpty()) return
            lastSpectrum = android.os.SystemClock.uptimeMillis()
            val mirrored = VoiceSpectrum.mirrored(values)
            var low = 0f; var mid = 0f; var high = 0f
            for (i in 0..4) high += mirrored[i] + mirrored[16 - i]
            for (i in 5..6) mid += mirrored[i] + mirrored[16 - i]
            for (i in 7..9) low += mirrored[i]
            bandGoals[0] = (high / 10f).coerceIn(0f, 1f)
            bandGoals[1] = (mid / 4f).coerceIn(0f, 1f)
            bandGoals[2] = (low / 3f).coerceIn(0f, 1f)
            postInvalidateOnAnimation()
        }

        fun sample(value: Float) {
            if (!active || (lastSpectrum != 0L && android.os.SystemClock.uptimeMillis() - lastSpectrum < 600)) return
            val v = value.coerceIn(0f, 1f)
            bandGoals[0] = (v * .82f).coerceIn(0f, 1f)
            bandGoals[1] = (v * .94f).coerceIn(0f, 1f)
            bandGoals[2] = v
            postInvalidateOnAnimation()
        }

        override fun onDraw(c: Canvas) {
            if (width <= 0 || height <= 0) return
            val w = width.toFloat()
            val h = height.toFloat()
            val cy = h / 2f
            ensureShaders(w)

            val now = android.os.SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) .016 else ((now - lastFrameMs) / 1000.0).coerceIn(.008, .05)
            lastFrameMs = now
            simTime += dt

            var moving = active
            for (idx in 0..2) {
                val goal = if (active) bandGoals[idx] else 0f
                val rate = if (goal > bandSmooth[idx]) .34f else .18f
                bandSmooth[idx] += (goal - bandSmooth[idx]) * rate
                if (abs(goal - bandSmooth[idx]) > .002f) moving = true
            }
            val energy = (bandSmooth[0] * .22f + bandSmooth[1] * .33f + bandSmooth[2] * .45f).coerceIn(0f, 1f)

            if (!active && energy <= .004f) {
                strokePaint.shader = idleShader
                strokePaint.strokeWidth = 1.8f * d
                strokePaint.alpha = 255
                c.drawLine(w * .08f, cy, w * .92f, cy, strokePaint)
                return
            }

            val margin = w * .05f
            val span = w - margin * 2f
            val maxAmp = min(40f * d, h * .40f)
            val quietAmp = 3.2f * d

            for (idx in layers.indices) {
                val l = layers[idx]
                val layerEnergy = (energy * .65f + bandSmooth[idx] * .35f).coerceIn(0f, 1f)
                val baseAmp = (quietAmp + kotlin.math.sqrt(layerEnergy) * maxAmp) * l.amp
                topPath.rewind()
                ribbonPath.rewind()
                for (i in 0..steps) {
                    val u = i.toFloat() / steps
                    val x = margin + u * span
                    val env = envTable[i]
                    val s = .64 * sin(u * Math.PI * l.freq * 2.0 + simTime * l.speed + l.phase) +
                        .36 * sin(u * Math.PI * (l.freq * 1.55) - simTime * l.speed * .65 + idx)
                    val yOff = (s * baseAmp * env).toFloat()
                    xs[i] = x
                    ysTop[i] = cy + yOff
                    ysBot[i] = cy - yOff * .45f
                    if (i == 0) {
                        topPath.moveTo(x, ysTop[i])
                        ribbonPath.moveTo(x, ysTop[i])
                    } else {
                        topPath.lineTo(x, ysTop[i])
                        ribbonPath.lineTo(x, ysTop[i])
                    }
                }
                for (i in steps downTo 0) ribbonPath.lineTo(xs[i], ysBot[i])
                ribbonPath.close()

                fillPaint.shader = fillShaders[idx]
                fillPaint.alpha = ((l.fillAlpha * (.45f + layerEnergy * .85f)) * 255f).toInt().coerceIn(0, 255)
                c.drawPath(ribbonPath, fillPaint)

                strokePaint.shader = strokeShaders[idx]
                strokePaint.strokeWidth = l.widthDp * d
                strokePaint.alpha = 255
                c.drawPath(topPath, strokePaint)
            }

            if (moving) postInvalidateOnAnimation()
        }
    }
}
