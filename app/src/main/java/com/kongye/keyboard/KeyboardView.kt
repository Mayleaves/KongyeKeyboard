package com.kongye.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 颜色压暗一点，用作按下态 */
fun darken(c: Int, f: Float = 0.88f): Int =
    Color.argb(Color.alpha(c), (Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())

/** 两种颜色按比例混合 */
fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
    (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
)

fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

/** 图标缓存与绘制，键盘、候选栏和面板共用 */
class Icons(private val ctx: Context) {
    private val cache = HashMap<Int, Drawable>()
    var scale = 1f
    private val d get() = ctx.resources.displayMetrics.density * scale

    fun draw(c: Canvas, id: Int, cx: Float, cy: Float, sizeDp: Float, tint: Int?) {
        val dr = cache.getOrPut(id) { ctx.getDrawable(id)!!.mutate() }
        val s = (sizeDp * d).toInt()
        val l = (cx - s / 2f).toInt()
        val t = (cy - s / 2f).toInt()
        dr.setBounds(l, t, l + s, t + s)
        if (tint != null) dr.setTint(tint) else dr.setTintList(null)
        dr.draw(c)
    }
}

class KeyboardView(context: Context) : View(context) {
    private var oldNormalKeys: Bitmap? = null
    private var languageAnimator: ValueAnimator? = null
    private var languageProgress = 1f
    private val transitionPaint = Paint()

    fun finishLanguageTransition() {
        languageAnimator?.cancel();oldNormalKeys?.recycle();oldNormalKeys=null
        languageAnimator=null
        languageProgress=1f
    }

    /** Keep the board, toolbar and modifier keys opaque during language changes. */
    fun transitionNormalKeys(change: () -> Unit) {
        finishLanguageTransition()
        if(!ValueAnimator.areAnimatorsEnabled() || width<=0 || height<=0 || visibility!=VISIBLE) {change();return}
        val before=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(before)
        rows.forEach {row -> row.keys.filter {it.look==Look.NORMAL}.forEach {drawKey(canvas,it,null)}}
        change()
        oldNormalKeys=before;languageProgress=0f
        languageAnimator=ValueAnimator.ofFloat(0f,1f).apply {
            duration=NativeMotion.DURATION
            addUpdateListener {
                languageProgress=it.animatedValue as Float
                if(languageProgress>=1f) {oldNormalKeys?.recycle();oldNormalKeys=null}
                invalidate()
            }
            start()
        }
    }

    interface Listener {
        fun onGlide(trace:GlideTrace) {}
        fun onGlidePreview(trace:GlideTrace) {}
        fun onGlideCancel() {}
        fun onKey(key: Key)
        fun onLongKey(key: Key)
        fun onPress(key: Key)
        /** 移动光标：dx 左右一步，dy 上下一步 */
        fun onCursorMove(dx: Int, dy: Int)
        /** 删除键下滑清空（down=true），上滑撤回 */
        fun onDeleteGesture(direction:String) {onSwipeDel(direction=="down")}
        fun onSwipeDel(down: Boolean)
        /** 光标模式开关状态变化 */
        fun onCursorModeChange(active: Boolean) {}
        /** Only enabled explicitly for non-sensitive diagnostics. */
        fun onTouchDiagnostic(message:String) {}
    }

    var listener: Listener? = null
    var touchDiagnostics=false
    var touchContext:String=""
    var touchContextEnabled=false
    var calibrationTarget:String?=null
    var onCalibrationTap:((String,Float,Float)->Unit)?=null
    private val touchCalibration=TouchCalibration(context)
    val touchProfile:String get()=(if(resources.configuration.orientation==2)"land" else "port")+"."+
        (width/resources.displayMetrics.density/40).toInt()+"."+(if(splitLayout)"split" else "normal")
    private var touchSyllables:Set<String>?=null
    /** 设置页里的预览：只画，不响应触摸 */
    var preview = false
    var skin: Skin = Skins.KONGYE
        private set
    private var rows: List<Row> = emptyList()
    var shiftState = 0
    var zh = true
    /** 中文组字时大写键变成“分词” */
    var splitMode = false
    var clearCompositionOnHold = false
    var letterLong=0
    var showGlideTrace=true
    var splitGap=72f
    var splitSize=1f
    var fillGaps=true
    var glideEnabled = false
    var swipeEnabled = true
    var enterIcon = R.drawable.ic_enter
    var heightScale = 1f
        set(v) { if (v != field) { field = v; icons.scale=v; requestLayout(); invalidate() } }
    var longMs = 360L
    /** 空格长按：0 光标模式，1 连续输入空格，2 开关语音 */
    var spaceLong = 0

    /** 数字键盘、九键左边那一列可滚动的符号 */
    private var side: List<String>? = null
    private val sideRect = RectF()
    private var sideScroll = 0f
    private var sideDownY = 0f
    private var sideStart = 0f
    private var sideDragging = false
    private var sideTouch = false
    private var sidePressed = -1

    var splitLayout = false
    var cursorMode = false
        private set
    private var externalCursorMode = false

    fun setExternalCursorMode(active: Boolean) {
        if (externalCursorMode == active) return
        externalCursorMode = active
        cursorMode = active || presses.values.any {
            it.key.kind == Kind.SPACE && it.dragging && it.long
        }
        listener?.onCursorModeChange(cursorMode)
        invalidate()
    }

    private val d get() = resources.displayMetrics.density * heightScale
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val icons = Icons(context)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val radii = FloatArray(8)
    private val handler = Handler(Looper.getMainLooper())

    private val padTop get() = 6 * d
    private val padBottom get() = 6 * d
    private fun rowH() = skin.keyH * d

    fun setup(skin: Skin, source: List<Row>, side: List<String>? = null) {
        val rows=if(splitLayout && side==null)Layouts.splitRows(source) else source
        val relayout = rows.size != this.rows.size || skin.keyH != this.skin.keyH || skin.rowGap != this.skin.rowGap
        val compatible=!relayout && side==this.side && rows.indices.all {i->
            rows[i].keys.size==this.rows[i].keys.size && rows[i].keys.indices.all {j->
                val a=rows[i].keys[j];val b=this.rows[i].keys[j]
                a.kind==b.kind && a.out==b.out && a.letters==b.letters && a.w==b.w
            }
        }
        if(compatible && presses.isNotEmpty()) {
            // Candidate refresh after the first finger lifts must not cancel the other finger.
            this.skin=skin
            this.rows=rows.mapIndexed {i,row->Row(row.keys.mapIndexed {j,k->
                val previous=this.rows[i].keys[j]
                if(presses.values.any {it.key===previous})previous else k
            },row.indent)}
            layoutKeys();invalidate();return
        }
        this.skin = skin
        this.rows = rows
        if (side != this.side) sideScroll = 0f
        this.side = side
        // 光标模式中编辑器重启输入（比如空叶文档光标跨段换了输入框）会重新 setup：
        // 保住按着的空格和光标模式，不然手指还没松开就退出了
        val keep = presses.values.firstOrNull {
            cursorMode && it.key.kind==Kind.SPACE || it.key.kind==Kind.DEL && it.swipe==0
        }
        val replacement=keep?.let {old ->
            val matches=rows.flatMap {it.keys}.filter {it.kind==old.key.kind}
            if(old.x0>width/2f)matches.lastOrNull() else matches.firstOrNull()
        }
        val activeRepeat=if(keep?.key?.kind==Kind.DEL && replacement!=null) repeatTask else null
        cancelAll(activeRepeat)
        if(keep!=null && replacement!=null) {
            keep.key=replacement;presses[keep.id]=keep
            if(replacement.kind==Kind.SPACE) cursorMode=true
        }
        if (relayout) requestLayout()
        layoutKeys()
        invalidate()
    }

    fun desiredHeight(): Int {
        val n = max(4, rows.size)
        return (padTop + padBottom + n * rowH() + (n - 1) * skin.rowGap * d).toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), desiredHeight())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutKeys()
    }

    private val seam:Float get()=if(splitLayout && side==null)
        (splitGap*resources.displayMetrics.density).coerceIn(0f,width*.35f) else 0f
    private fun inSeam(x:Float)=seam>0 && abs(x-width*.5f)<seam*.5f

    /** Fit both halves independently. The top row hugs the outside and
     * the home row hugs the inside, offset by half a letter key. */
    private fun layoutHalves(row:Row,ri:Int,y:Float,rh:Float,pad:Float,gap:Float) {
        val half=(width-seam)/2
        val inset=max(pad,2*d).coerceAtMost(half*.08f)
        val span=half-2*inset
        val spacing=min(gap,span*.045f)
        val mid=row.keys.size/2
        val full=rows.first().keys.size==10
        for(right in listOf(false,true)) {
            val keys=if(right)row.keys.subList(mid,row.keys.size) else row.keys.subList(0,mid)
            val weight=keys.sumOf {it.w.toDouble()}.toFloat()
            val unit=if(full)(span-4*spacing)/5.5f else (span-(keys.size-1)*spacing)/weight
            val spare=span-unit*weight-spacing*(keys.size-1)
            val offset=when {
                ri==rows.lastIndex->0f
                (ri==0)==right->spare
                else->0f
            }
            var x=(if(right)width-half else 0f)+inset+offset
            for(k in keys) {
                val w=unit*k.w+if(k.kind==Kind.SPACE)spare else 0f
                val shrink=w*(1-splitSize.coerceIn(.7f,1f))/2
                k.rect.set(x+shrink,y,x+w-shrink,y+rh)
                x+=w+spacing
            }
        }
    }

    private fun layoutKeys() {
        val wv = width.toFloat()
        if (wv <= 0f || rows.isEmpty()) return
        val pad = skin.padH * d
        val gap = skin.keyGap * d
        val rg = skin.rowGap * d
        val rh = rowH()
        val ref = (wv - 2 * pad - 9 * gap) / 10f
        val sideList = side
        val last = rows.last().keys
        val lastUnit = (wv - 2 * pad - (last.size - 1) * gap) / last.sumOf { it.w.toDouble() }.toFloat()
        val sideW = if (sideList != null) last[0].w * lastUnit else 0f
        var y = padTop
        for ((ri, row) in rows.withIndex()) {
            val n = row.keys.size
            val withSide = sideList != null && ri < rows.size - 1
            if(seam>0f && n>=4) {
                layoutHalves(row,ri,y,rh,pad,gap)
            } else if (row.indent) {
                val total = row.keys.sumOf { (it.w * ref).toDouble() }.toFloat() + (n - 1) * gap
                var x = (wv - total) / 2f
                for (k in row.keys) { val kw = k.w * ref; k.rect.set(x, y, x + kw, y + rh); x += kw + gap }
            } else if (withSide) {
                var x = pad + sideW + gap
                for (k in row.keys) { val kw = k.w * lastUnit; k.rect.set(x, y, x + kw, y + rh); x += kw + gap }
            } else {
                val sumW = row.keys.sumOf { it.w.toDouble() }.toFloat()
                val unit = (wv - 2 * pad - (n - 1) * gap) / sumW
                var x = pad
                for (k in row.keys) { val kw = k.w * unit; k.rect.set(x, y, x + kw, y + rh); x += kw + gap }
            }
            if (seam==0f && ri == rows.lastIndex && row.keys.lastOrNull()?.kind == Kind.ENTER) {
                val delete=rows.dropLast(1).flatMap { it.keys }.lastOrNull { it.kind==Kind.DEL }
                val spaceIndex=row.keys.indexOfFirst { it.kind==Kind.SPACE }
                if(delete!=null && spaceIndex>=0) {
                    val enter=row.keys.last()
                    val left=enter.rect.right-delete.rect.width()
                    val delta=left-enter.rect.left
                    val space=row.keys[spaceIndex]
                    if(space.rect.width()+delta>8*d) {
                        space.rect.right+=delta
                        for(i in spaceIndex+1 until row.keys.lastIndex) row.keys[i].rect.offset(delta,0f)
                        enter.rect.left=left
                    }
                }
            }
            for ((i, k) in row.keys.withIndex()) {
                val l = if (i == 0) (if (withSide) k.rect.left - gap / 2 else 0f) else k.rect.left - gap / 2
                val r = if (i == n - 1) wv else k.rect.right + gap / 2
                val t = if (ri == 0) 0f else y - rg / 2
                val b = if (ri == rows.size - 1) Float.MAX_VALUE else y + rh + rg / 2
                k.hit.set(if(seam>0 && i>=n/2)max(l,(wv+seam)/2) else l,t,
                    if(seam>0 && i<n/2)min(r,(wv-seam)/2) else r,b)
            }
            y += rh + rg
        }
        if (sideList != null) {
            sideRect.set(pad, rows[0].keys[0].rect.top, pad + sideW, rows[rows.size - 2].keys[0].rect.bottom)
        }
    }

    /** The form picker and fill comparison use the same split edges as the IME. */
    fun drawSilhouette(c:Canvas,box:RectF,background:Int,normal:Int,modifier:Int) {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val save=c.save();c.translate(box.left,box.top);c.scale(box.width()/width,box.height()/height)
        if(background!=0) {
            paint.color=background
            if(!fillGaps && seam>0) {
                c.drawRoundRect(0f,0f,(width-seam)/2,height.toFloat(),8*d,8*d,paint)
                c.drawRoundRect((width+seam)/2,0f,width.toFloat(),height.toFloat(),8*d,8*d,paint)
            } else c.drawRoundRect(RectF(0f,0f,width.toFloat(),height.toFloat()),8*d,8*d,paint)
        }
        for(row in rows)for(key in row.keys){paint.color=if(key.look==Look.MOD)modifier else normal;c.drawRoundRect(key.rect,6*d,6*d,paint)}
        if(seam>0 && rows.firstOrNull()?.keys?.size==10) {
            paint.color=0xff57677a.toInt();paint.textAlign=Paint.Align.CENTER
            for(row in rows)for(k in row.keys)if(k.letters=="g" || k.letters=="v") {
                paint.textSize=min(k.rect.height()*.74f,k.rect.width()*.88f)
                c.drawText(k.letters,k.rect.centerX(),k.rect.centerY()-(paint.ascent()+paint.descent())/2,paint)
            }
        }
        if(side!=null){paint.color=modifier;c.drawRoundRect(sideRect,6*d,6*d,paint)}
        c.restoreToCount(save)
    }

    fun previewSideBounds():RectF = RectF(sideRect)

    /** Edit outlines follow the same key contour, including the leaf-shaped corners. */
    fun drawPreviewOutline(canvas:Canvas,rect:RectF,sideColumn:Boolean,paint:Paint) {
        if(sideColumn) {
            val radius=skin.radius*d
            canvas.drawRoundRect(rect,radius,radius,paint)
        } else {
            buildShape(rect)
            canvas.drawPath(path,paint)
        }
    }

    private fun findKey(x: Float, y: Float): Key? {
        if(x<0 || x>=width || y<0 || y>=height)return null
        for (row in rows) for (k in row.keys) if (k.hit.contains(x, y)) return k
        return null
    }

    private fun touchDecision(s:TouchResolver.Sample):TouchResolver.Decision {
        if(inSeam(s.x))return TouchResolver.Decision(null,emptyList(),"split-gap")
        val letters=rows.flatMap {it.keys}.filter {it.kind==Kind.LETTER}
        if(touchContextEnabled && touchSyllables==null)touchSyllables=context.assets.open("pinyin-syllables.txt").bufferedReader().use {it.readLines().toSet()}
        val prefix=touchContext.takeLastWhile {it in 'a'..'z'}.takeLast(6)
        return TouchResolver.resolve(rows.flatMap {it.keys},width.toFloat(),height.toFloat(),resources.displayMetrics.density,s,
            bias={k->if(k.kind==Kind.LETTER && k.letters.length==1 && (letters.size==26 || letters.size==28))touchCalibration.bias(touchProfile,k.letters) else TouchCalibration.Bias(0f,0f,0f)},
            context={k->if(touchContextEnabled && zh && prefix.isNotEmpty() && touchSyllables.orEmpty().any {it.startsWith(prefix+k.letters)}) .02f else 0f},
            separator={it.kind==Kind.SEP || splitMode && it.kind==Kind.SHIFT})
    }

    // —————————— 绘制 ——————————

    override fun onDraw(c: Canvas) {
        fill.color=skin.kbBg
        if(!fillGaps && seam>0) {
            val center=width/2f;val halfGap=seam/2
            c.drawRect(0f,0f,center-halfGap,height.toFloat(),fill)
            c.drawRect(center+halfGap,0f,width.toFloat(),height.toFloat(),fill)
        } else c.drawRect(0f,0f,width.toFloat(),height.toFloat(),fill)
        if (cursorMode) {
            drawCursorMode(c)
            return
        }
        val pressMap = HashMap<Key, Press>()
        for (p in presses.values) pressMap[p.key] = p
        val previous=oldNormalKeys
        if(previous==null) {
            for (row in rows) for (k in row.keys) drawKey(c, k, pressMap[k])
        } else {
            for(row in rows) for(k in row.keys) if(k.look==Look.NORMAL) drawKey(c,k,pressMap[k])
            transitionPaint.alpha=(255*(1-languageProgress)).toInt()
            c.drawBitmap(previous,0f,0f,transitionPaint)
            for(row in rows) for(k in row.keys) if(k.look==Look.MOD) drawKey(c,k,pressMap[k])
        }
        val trace=presses.values.firstOrNull {it.gliding}?.trace
        if(showGlideTrace && trace!=null && trace.size>1) {
            val line=Path();line.moveTo(trace[0].x,trace[0].y);trace.drop(1).forEach {line.lineTo(it.x,it.y)}
            stroke.color=withAlpha(skin.candHi,150);stroke.strokeWidth=3*d;stroke.strokeCap=Paint.Cap.ROUND;c.drawPath(line,stroke)
        }
        side?.let { drawSide(c, it) }
        syncPopupOverlay()
    }

    /** 长按字母弹出的一排：小写、大写和角标符号；左右滑选，松手输入 */
    private fun popupRect(p: Press, n: Int): RectF {
        val k = p.key.rect
        val cw = max(min(k.width(), 46 * d), 34 * d)
        val total = n * cw
        val h = rowH()
        // 默认选中的那格（大写）对准按下的键
        var left = k.centerX() - cw * (p.popDefault + 0.5f)
        left = left.coerceIn(2 * d, width - total - 2 * d)
        val top = k.top - h - 6 * d
        return RectF(left, top, left + total, top + h)
    }

    val popupAboveKeyboard:Int
        get()=if(rows.firstOrNull()?.keys?.any {it.kind==Kind.LETTER}==true) rowH().toInt() else 0
    private var popupRoot:View?=null
    private val popupOverlay=object:android.graphics.drawable.Drawable() {
        override fun draw(canvas:Canvas) {
            val host=popupRoot ?: return
            val origin=IntArray(2);val base=IntArray(2)
            getLocationOnScreen(origin);host.getLocationOnScreen(base)
            canvas.save();canvas.translate((origin[0]-base[0]).toFloat(),(origin[1]-base[1]).toFloat())
            for(press in presses.values) press.popup?.let {drawPopup(canvas,press,it)}
            canvas.restore()
        }
        override fun setAlpha(alpha:Int) {}
        override fun setColorFilter(filter:android.graphics.ColorFilter?) {}
        @Deprecated("Legacy Drawable API")
        override fun getOpacity()=android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun syncPopupOverlay() {
        if(presses.values.none {it.popup!=null}) {
            popupRoot?.overlay?.remove(popupOverlay);popupRoot=null
            return
        }
        val host=rootView
        if(popupRoot!==host) {
            popupRoot?.overlay?.remove(popupOverlay);popupRoot=host
            host.overlay.add(popupOverlay)
        }
        popupOverlay.setBounds(0,0,host.width,host.height)
        popupOverlay.invalidateSelf()
    }

    private fun drawPopup(c: Canvas, p: Press, items: List<String>) {
        val r = popupRect(p, items.size)
        val rad = 10 * d
        fill.color = withAlpha(Color.BLACK, 40)
        c.drawRoundRect(RectF(r.left, r.top + 2 * d, r.right, r.bottom + 2 * d), rad, rad, fill)
        fill.color = skin.popBg
        c.drawRoundRect(r, rad, rad, fill)
        val cw = r.width() / items.size
        for ((i, s) in items.withIndex()) {
            val x = r.left + i * cw
            if (i == p.popSel) {
                fill.color = skin.accBg
                c.drawRoundRect(RectF(x + 3 * d, r.top + 3 * d, x + cw - 3 * d, r.bottom - 3 * d), 8 * d, 8 * d, fill)
            }
            drawText(c, s, x + cw / 2, r.centerY(), if (s.length > 1) 15f else 21f, if (i == p.popSel) skin.accFg else skin.popFg)
        }
    }

    private fun buildShape(r: RectF) {
        path.reset()
        val big: Float
        val small: Float
        if (skin.leafCorners) { big = skin.radius * d; small = 4 * d } else { big = skin.radius * d; small = big }
        radii[0] = big; radii[1] = big; radii[2] = small; radii[3] = small
        radii[4] = big; radii[5] = big; radii[6] = small; radii[7] = small
        path.addRoundRect(r, radii, Path.Direction.CW)
    }

    private fun drawKey(c: Canvas, k: Key, p: Press?) {
        val s = skin
        val r = k.rect
        val down = p != null && !cursorMode
        val capsLocked = k.kind == Kind.SHIFT && shiftState == 2 && !splitMode
        val base = if (capsLocked) s.accBg else if (k.look == Look.MOD) s.modBg else s.keyBg
        val fg = if (capsLocked) s.accFg else if (k.look == Look.MOD) s.modFg else s.keyFg
        // 按下：底色变深，再描一圈边
        val bg = if (down) (if (k.look == Look.MOD) darken(base, if (s.dark) 1.25f else 0.86f) else s.keyDown) else base
        buildShape(r)
        if (s.keyShadow != 0) {
            c.save(); c.translate(0f, d)
            fill.color = s.keyShadow
            c.drawPath(path, fill)
            c.restore()
        }
        fill.color = bg
        c.drawPath(path, fill)
        if (s.glass) drawGlass(c, r)
        if (down) {
            stroke.strokeWidth = 1.6f * d
            stroke.color = withAlpha(fg, 110)
            c.drawPath(path, stroke)
        }
        val cx = r.centerX()
        val cy = r.centerY()
        val prog = p?.prog ?: 0f
        val dir = p?.swipe ?: 0
        val minLabel=when(k.kind) {
            Kind.LANG,Kind.NUM,Kind.SYM->34f
            Kind.LETTER->if(k.label.length==2)34f else 22f
            else->24f
        }*d
        val shrinkLabel=splitLayout && r.width()<minLabel
        if(shrinkLabel) {
            c.save()
            val factor=r.width()/minLabel
            c.scale(factor,factor,cx,cy)
        }
        when (k.kind) {
            Kind.ACTION -> drawText(c,k.label,cx,cy,14f,fg)
            Kind.LETTER -> {
                val label = when {
                    k.label.length > 1 -> k.label.uppercase()
                    shiftState > 0 -> k.label.uppercase()
                    else -> k.label
                }
                val size = if (k.label.length > 2) 17f else if (k.label.length == 2) 19f else s.letterSize
                drawText(c, label, cx, cy + d, size, withAlpha(fg, (255 * (1 - prog)).toInt()))
                drawHints(c, k, r, prog, dir, size)
            }
            Kind.CHAR -> {
                val size = if (k.label.length > 2) 14f else if (r.width() > 60 * d) 24f else 20f
                drawText(c, k.label, cx, cy, size, withAlpha(fg, (255 * (1 - prog)).toInt()))
                drawHints(c, k, r, prog, dir, size)
            }
            Kind.SHIFT -> if (splitMode) icons.draw(c, R.drawable.ic_split, cx, cy, 22f, fg) else icons.draw(
                c, when (shiftState) { 1 -> R.drawable.ic_shift_on; 2 -> R.drawable.ic_shift_lock; else -> R.drawable.ic_shift },
                cx, cy, 22f, fg,
            )
            Kind.DEL -> {
                // 下滑红色清空，上滑蓝色撤回——平滑过渡位移、缩放与透明度
                val raw = if (p != null && dir != 0) prog else delReleaseProg
                val activeDir = if (p != null && dir != 0) dir else delReleaseDir
                if (raw > 0.01f && activeDir != 0) {
                    val t = (raw * 1.15f).coerceIn(0f, 1f)
                    val ease = t * t * (3f - 2f * t)
                    val preference=when(activeDir){2->V3Prefs.DEL_RIGHT;-2->V3Prefs.DEL_LEFT;1->V3Prefs.DEL_DOWN;else->V3Prefs.DEL_UP}
                    val command=Prefs.of(context).getString(preference,when(activeDir){1->"clear";-1->"undo";else->"none"})
                    val label=mapOf("none" to "无动作","clear" to "清空","undo" to "撤回","redo" to "重做","delete" to "删除","left" to "左移","right" to "右移")[command] ?: "删除"
                    val tintColor = if (command=="clear") RED else BLUE
                    // 清空用红色，撤回用深蓝色，均配白色文字
                    fill.color = withAlpha(tintColor, (ease * 255).toInt())
                    c.drawPath(path, fill)
                    // 原删除图标随手势方向顺滑移出并淡出
                    val iconAlpha = ((1f - ease * 1.45f).coerceIn(0f, 1f) * 255).toInt()
                    if (iconAlpha > 8) {
                        val iconY = cy + activeDir * ease * 10f * d
                        icons.draw(c, R.drawable.ic_del, cx, iconY, 22f * (1f - 0.18f * ease), withAlpha(fg, iconAlpha))
                    }
                    // “清空 / 撤回”文字从反方向顺滑移入并放大
                    val labelAlpha = ((ease - 0.05f).coerceIn(0f, 1f) / 0.95f * 255).toInt()
                    if (labelAlpha > 8) {
                        val textY = cy - activeDir * (1f - ease) * 11f * d
                        val textSize = 11f + 4.5f * ease
                        drawText(c, label, cx, textY, textSize, withAlpha(Color.WHITE, labelAlpha))
                    }
                } else {
                    icons.draw(c, R.drawable.ic_del, cx, cy, 22f, fg)
                }
            }
            Kind.ENTER -> icons.draw(c, enterIcon, cx, cy, 22f, fg)
            Kind.SPACE -> if (k.icon != 0) icons.draw(c, k.icon, cx, cy, 24f, withAlpha(fg, 170))
            Kind.SYM, Kind.NUM, Kind.ABC, Kind.SEP, Kind.RESET -> {
                if (k.icon != 0) icons.draw(c, k.icon, cx, cy, 22f, fg)
                else drawText(c, k.label, cx, cy, if (k.label.any { it.code > 0x2E80 }) 16f else 15f, fg)
                k.hint?.let { drawHint(c, it, r.right - 5 * d, r.top + 3 * d, Paint.Align.RIGHT, 10f, s.hintFg) }
            }
            Kind.LANG -> drawLang(c, cx, cy, fg)
        }
        if(shrinkLabel)c.restore()
    }

    /** 半透明键帽只保留均匀细边，不添加渐变。 */
    private fun drawGlass(c: Canvas, r: RectF) {
        glassStroke.shader = null
        glassStroke.strokeWidth = .8f * d
        glassStroke.color = withAlpha(if (skin.dark) Color.WHITE else Color.GRAY, if (skin.dark) 68 else 62)
        c.drawPath(path, glassStroke)
    }

    /** 两个角标；滑动时被选中的那个随进度移到按键中间、变大 */
    private fun drawHints(c: Canvas, k: Key, r: RectF, prog: Float, dir: Int, bigSize: Float) {
        val hintDir=if(k.reversedSwipe)-dir else dir
        fun hint(value:String?,icon:Int,top:Boolean) {
            if(value==null&&icon==0)return
            val selected=if(top)hintDir>0 else hintDir<0
            if(icon!=0) {
                val progress=if(selected)prog else 0f
                val startX=if(top)r.right-10*d else r.left+10*d
                val startY=if(top)r.top+9*d else r.bottom-9*d
                val color=if(selected)mix(skin.hintFg,skin.keyFg,progress) else withAlpha(skin.hintFg,(255*(1-prog)).toInt())
                icons.draw(c,icon,startX+(r.centerX()-startX)*progress,startY+(r.centerY()-startY)*progress,10f+(bigSize-10f)*progress,color)
            } else if(value!=null) {
                val x=if(top)r.right-5*d else r.left+5*d
                val y=if(top)r.top+3*d else r.bottom-14*d
                val align=if(top)Paint.Align.RIGHT else Paint.Align.LEFT
                if(selected&&prog>0f)moving(c,value,x,y,align,r,prog,bigSize)
                else drawHint(c,value,x,y,align,if(top)10f else 9.5f,withAlpha(skin.hintFg,(255*(1-prog)).toInt()))
            }
        }
        hint(k.hint,k.hintIcon,true)
        if(swipeEnabled)hint(k.hint2,k.hint2Icon,false)
    }

    private fun moving(c: Canvas, h: String, x0: Float, y0: Float, align: Paint.Align, r: RectF, prog: Float, bigSize: Float) {
        hintPaint.textAlign = align
        hintPaint.textSize = 10 * d
        val w0 = hintPaint.measureText(h)
        val sx = if (align == Paint.Align.RIGHT) x0 - w0 / 2 else x0 + w0 / 2
        val sy = y0 - hintPaint.ascent() / 2
        val x = sx + (r.centerX() - sx) * prog
        val y = sy + (r.centerY() - sy) * prog
        val size = 10f + (bigSize - 10f) * prog
        drawText(c, h, x, y, size, mix(skin.hintFg, skin.keyFg, prog))
    }

    private fun drawHint(c: Canvas, h: String, x: Float, top: Float, align: Paint.Align, sizeDp: Float, color: Int) {
        hintPaint.textSize = sizeDp * d
        hintPaint.color = color
        hintPaint.textAlign = align
        c.drawText(h, x, top - hintPaint.ascent(), hintPaint)
    }

    private fun drawText(c: Canvas, s: String, cx: Float, cy: Float, sizeDp: Float, color: Int, bold: Boolean = false) {
        text.textSize = sizeDp * d
        text.color = color
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val fm = text.fontMetrics
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2, text)
    }

    private fun drawLang(c: Canvas, cx: Float, cy: Float, fg: Int) {
        val a = if (zh) "中" else "中/"
        val b = if (zh) "/英" else "英"
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = (if (zh) 16 else 11) * d
        val wa = text.measureText(a)
        text.typeface = Typeface.DEFAULT
        text.textSize = (if (zh) 11 else 16) * d
        val wb = text.measureText(b)
        val x0 = cx - (wa + wb) / 2
        val dim = withAlpha(fg, 140)
        drawText(c, a, x0 + wa / 2, cy, if (zh) 16f else 11f, if (zh) fg else dim, bold = zh)
        drawText(c, b, x0 + wa + wb / 2, cy, if (zh) 11f else 16f, if (zh) dim else fg, bold = !zh)
    }

    private fun sideItemH() = rowH() * 0.78f

    private fun drawSide(c: Canvas, list: List<String>) {
        val r = sideRect
        val rad = skin.radius * d
        fill.color = skin.keyBg
        c.drawRoundRect(r, rad, rad, fill)
        c.save()
        c.clipRect(r)
        val ih = sideItemH()
        for ((i, s) in list.withIndex()) {
            val top = r.top + i * ih - sideScroll
            if (top + ih < r.top || top > r.bottom) continue
            if (i == sidePressed) {
                fill.color = skin.keyDown
                c.drawRect(r.left, top, r.right, top + ih, fill)
            }
            drawText(c, if (s == "-") "−" else s, r.centerX(), top + ih / 2, 18f, skin.keyFg)
            if (i > 0) {
                fill.color = withAlpha(skin.keyFg, 22)
                c.drawRect(r.left + 6 * d, top, r.right - 6 * d, top + d * 0.8f, fill)
            }
        }
        c.restore()
    }

    private fun drawCursorMode(c: Canvas) {
        // 光标模式（照图2）：所有按键画成纯净的无字空白键帽，不叠文字遮罩
        val blankColor = if (skin.dark) withAlpha(skin.keyBg, 210) else withAlpha(skin.keyBg, 235)
        for (row in rows) {
            for (k in row.keys) {
                buildShape(k.rect)
                fill.color = blankColor
                c.drawPath(path, fill)
                if (skin.glass) drawGlass(c, k.rect)
            }
        }
        side?.let {
            val rad = skin.radius * d
            fill.color = blankColor
            c.drawRoundRect(sideRect, rad, rad, fill)
        }
    }

    // —————————— 触摸 ——————————

    private class Press(val id: Int, var key: Key, val x0: Float, val y0: Float) {
        var sample:TouchResolver.Sample?=null
        var decision:TouchResolver.Decision?=null
        var calibration:String?=null
        var completed=false
        var cancelled=false
        val trace=ArrayList<GlidePoint>().apply {add(GlidePoint(x0,y0))}
        var gliding=false
        var long = false
        var fired = false
        var dragging = false
        /** 1 下滑，-1 上滑，0 没滑 */
        var swipe = 0
        /** 滑动进度 0–1：角标往中间移动的程度 */
        var prog = 0f
        var lastX = x0
        var lastY = y0
        var accX = 0f
        var accY = 0f
        /** 长按字母弹出的选项和当前选中的 */
        var popup: List<String>? = null
        var popSel = 0
        var popDefault = 0
        /** 空格长按连续输入中 */
        var repeating = false
    }

    private val presses = LinkedHashMap<Int, Press>()
    // Pointer IDs can be reused before an earlier finger lifts. Completed
    // letters must remain in DOWN order independently of the active ID map.
    private val orderedLetters = ArrayList<Press>()
    private var longTask: Runnable? = null
    private var repeatTask: Runnable? = null
    /** 删除键松手后的平滑回弹动画 */
    private var delReleaseProg = 0f
    private var delReleaseDir = 0
    private val delReleaseAnim = object : Runnable {
        override fun run() {
            delReleaseProg *= 0.68f
            if (delReleaseProg < 0.02f) {
                delReleaseProg = 0f
                delReleaseDir = 0
                invalidate()
            } else {
                invalidate()
                postOnAnimation(this)
            }
        }
    }

    private fun cancelAll(retainRepeat: Runnable?=null) {
        if(presses.values.any {it.gliding}) listener?.onGlideCancel()
        longTask?.let { handler.removeCallbacks(it) }
        repeatTask?.takeIf {it!==retainRepeat}?.let { handler.removeCallbacks(it) }
        removeCallbacks(delReleaseAnim)
        delReleaseProg = 0f
        delReleaseDir = 0
        longTask = null
        repeatTask = retainRepeat
        presses.clear()
        orderedLetters.clear()
        syncPopupOverlay()
        if (cursorMode && !externalCursorMode) {
            cursorMode = false
            listener?.onCursorModeChange(false)
        }
        sideTouch = false
        sidePressed = -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (preview) return false
        if (handleSide(e)) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (cursorMode) return true
                val i = e.actionIndex
                val sample=TouchResolver.sample(e,i)
                val decision=touchDecision(sample)
                val k = decision.key ?: run {
                    if(touchDiagnostics)listener?.onTouchDiagnostic("down id=${e.getPointerId(i)} x=${sample.x} y=${sample.y} reason=${decision.reason}")
                    return true
                }
                val p = Press(e.getPointerId(i), k, e.getX(i), e.getY(i))
                p.sample=sample;p.decision=decision;p.calibration=calibrationTarget
                presses[p.id] = p
                if(k.kind in listOf(Kind.LETTER,Kind.CHAR,Kind.SEP))orderedLetters.add(p)
                down(p)
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val p = presses[e.getPointerId(i)] ?: continue
                if(p.completed || p.cancelled)continue
                if(TouchResolver.palm(TouchResolver.sample(e,i),resources.displayMetrics.density)) {p.cancelled=true;release(p,false);flushCompletedPresses();continue}
                for(h in 0 until e.historySize)move(p,e.getHistoricalX(i,h),e.getHistoricalY(i,h))
                move(p, e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> presses[e.getPointerId(e.actionIndex)]?.let {
                // 快速轻扫时中途的移动事件很少，抬手的位置也要算一次滑动
                if(TouchResolver.palm(TouchResolver.sample(e,e.actionIndex),resources.displayMetrics.density))it.cancelled=true
                if (it.key.kind != Kind.SPACE) {
                    for(h in 0 until e.historySize)move(it,e.getHistoricalX(e.actionIndex,h),e.getHistoricalY(e.actionIndex,h))
                    move(it, e.getX(e.actionIndex), e.getY(e.actionIndex))
                }
                if(android.os.Build.VERSION.SDK_INT>=33 && e.flags and MotionEvent.FLAG_CANCELED!=0)it.cancelled=true
                it.completed=true
                if(it.key.kind !in listOf(Kind.LETTER,Kind.CHAR,Kind.SEP))release(it,!it.cancelled)
                flushCompletedPresses()
            }
            MotionEvent.ACTION_CANCEL -> (orderedLetters+presses.values).distinct().forEach { release(it, false) }
        }
        return true
    }

    private fun flushCompletedPresses() {
        while(true) {
            val p=orderedLetters.firstOrNull() ?: return
            if(!p.completed)return
            release(p,!p.cancelled)
        }
    }

    /** 左边的符号列：可以上下滑，点一下输入 */
    private fun handleSide(e: MotionEvent): Boolean {
        val list = side ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!sideRect.contains(e.x, e.y)) return false
                sideTouch = true
                sideDragging = false
                sideDownY = e.y
                sideStart = sideScroll
                sidePressed = ((e.y - sideRect.top + sideScroll) / sideItemH()).toInt().takeIf { it in list.indices } ?: -1
                list.getOrNull(sidePressed)?.let { listener?.onPress(Key(Kind.CHAR, it)) }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!sideTouch) return false
                val dy = e.y - sideDownY
                if (!sideDragging && abs(dy) > slop) { sideDragging = true; sidePressed = -1 }
                if (sideDragging) sideScroll = (sideStart - dy).coerceIn(0f, max(0f, list.size * sideItemH() - sideRect.height()))
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!sideTouch) return false
                if (e.actionMasked == MotionEvent.ACTION_UP && !sideDragging) list.getOrNull(sidePressed)?.let { listener?.onKey(Key(Kind.CHAR, it)) }
                sideTouch = false
                sidePressed = -1
                invalidate()
                return true
            }
        }
        return sideTouch
    }

    private fun down(p: Press) {
        val k = p.key
        listener?.onPress(k)
        invalidate()
        if (k.kind == Kind.DEL || k.repeat) {
            // 删除在抬手时才删一个：留出判断上下滑的时间；按住 0.42 秒后开始连删
            val task = object : Runnable {
                override fun run() {
                    if(presses[p.id]!==p || p.swipe!=0) return
                    p.fired = true
                    if(clearCompositionOnHold && !p.long) {p.long=true;listener?.onLongKey(p.key);return}
                    listener?.onKey(p.key)
                    if(presses[p.id]===p && repeatTask===this) handler.postDelayed(this,55)
                }
            }
            repeatTask = task
            handler.postDelayed(task, 420)
            return
        }
        scheduleLong(p)
    }

    private fun scheduleLong(p: Press) {
        longTask?.let { handler.removeCallbacks(it) }
        longTask = null
        val k = p.key
        val popLong = k.kind == Kind.LETTER
        if(popLong && letterLong==2 && k.letters.length==1)return
        val hintLong = k.hint != null && k.kind == Kind.CHAR && !k.longEmoji
        val actionLong = k.longEmoji || k.kind == Kind.SPACE || k.kind == Kind.SHIFT || popLong
        if (!hintLong && !actionLong) return
        val task = Runnable {
            if (presses[p.id]!==p || p.completed || p.cancelled || p.key !== k || p.dragging || p.swipe != 0) return@Runnable
            p.long = true
            when {
                popLong && letterLong==1 && k.letters.length==1 -> {p.fired=true;listener?.onKey(Key(Kind.CHAR,k.letters.uppercase()))}
                popLong -> {
                    // 小写、大写，再加上角标的符号
                    val letters = k.letters.map { it.toString() }
                    val topAction=if(k.reversedSwipe)k.upAction else k.downAction
                    val bottomAction=if(k.reversedSwipe)k.downAction else k.upAction
                    val opts = (letters + letters.map { it.uppercase() } + listOfNotNull(k.hint.takeIf {topAction?.command==null}, k.hint2.takeIf {bottomAction?.command==null})).distinct()
                    p.popup = opts
                    p.popDefault = if (letters.size == 1 && opts.size > 1) 1 else 0
                    p.popSel = p.popDefault
                    listener?.onPress(k)
                    invalidate()
                }
                hintLong -> { p.swipe = if(k.reversedSwipe)-1 else 1; p.prog = 1f; invalidate() }
                k.kind == Kind.SPACE && spaceLong == 1 -> {
                    // 连续输入空格
                    p.fired = true
                    p.repeating = true
                    val task = object : Runnable {
                        override fun run() { listener?.onKey(k); handler.postDelayed(this, 70) }
                    }
                    repeatTask = task
                    handler.post(task)
                }
                k.kind == Kind.SPACE && spaceLong == 2 -> {
                    p.fired = true
                    listener?.onLongKey(k)
                }
                k.kind == Kind.SPACE -> {
                    // 长按空格：进入光标模式，上下左右滑都能移动光标
                    p.fired = true
                    p.dragging = true
                    cursorMode = true
                    listener?.onCursorModeChange(true)
                    listener?.onLongKey(k)
                    invalidate()
                }
                else -> {
                    p.fired = true
                    listener?.onLongKey(k)
                }
            }
        }
        longTask = task
        handler.postDelayed(task, longMs)
    }

    private fun canSwipe(k: Key) = when (k.kind) {
        Kind.LETTER, Kind.CHAR -> swipeEnabled && (k.hint != null || k.hint2 != null)
        Kind.DEL -> k.hint != null
        else -> false
    }

    private fun glideTrace(p:Press):GlideTrace? {
        val letters=rows.flatMap {it.keys}.filter {it.kind==Kind.LETTER && it.letters.length==1}
        val centers=letters.associate {it.letters[0] to GlidePoint(it.rect.centerX(),it.rect.centerY())}.toMutableMap()
        if(centers.size!=26)return null
        if(letters.size>26)for(ch in "gv") {
            // Keep one decoder centre per letter, nearest to the actual stroke.
            val nearest=letters.filter {it.letters[0]==ch}.minByOrNull {k->
                p.trace.minOf {v->val dx=v.x-k.rect.centerX();val dy=v.y-k.rect.centerY();dx*dx+dy*dy}
            } ?: continue
            centers[ch]=GlidePoint(nearest.rect.centerX(),nearest.rect.centerY())
        }
        return GlideTrace(p.trace.toList(),centers,letters.first().rect.width())
    }

    private fun move(p: Press, x: Float, y: Float) {
        if(p.cancelled)return
        if(glideEnabled && p.key.kind==Kind.LETTER && !p.long) {
            val last=p.trace.last()
            if(kotlin.math.hypot(x-last.x,y-last.y)>2*d && p.trace.size<512) p.trace.add(GlidePoint(x,y))
            val next=findKey(x,y)
            val dx=abs(x-p.x0);val dy=abs(y-p.y0)
            val crossed=next?.kind==Kind.LETTER && next!==p.key &&
                ((dx>p.key.rect.width()*.7f) || (dy>rowH()*1.15f))
            if(!p.gliding && crossed) {
                p.gliding=true;p.swipe=0;p.prog=0f
                longTask?.let {handler.removeCallbacks(it)};longTask=null
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            if(p.gliding) {
                glideTrace(p)?.let { listener?.onGlidePreview(it) }
                invalidate();return
            }
        }

        val k = p.key
        p.popup?.let { items ->
            val r = popupRect(p, items.size)
            val sel = ((x - r.left) / (r.width() / items.size)).toInt().coerceIn(0, items.size - 1)
            if (sel != p.popSel) { p.popSel = sel; listener?.onPress(k); invalidate() }
            return
        }
        if(k.kind==Kind.DEL && abs(x-p.x0)>18*d && abs(x-p.x0)>abs(y-p.y0)*1.2f) {
            p.swipe=if(x>p.x0) 2 else -2;p.prog=(abs(x-p.x0)/(40*d)).coerceAtMost(1f)
            repeatTask?.let {handler.removeCallbacks(it)};repeatTask=null
            invalidate();return
        }
        if (k.kind == Kind.SPACE) {
            if (p.repeating) return
            if (!p.dragging && abs(x - p.x0) > 12 * d) {
                p.dragging = true
                longTask?.let { handler.removeCallbacks(it) }
                p.lastX = x; p.lastY = y
            }
            if (p.dragging) {
                p.accX += x - p.lastX
                p.accY += y - p.lastY
                p.lastX = x; p.lastY = y
                val sx = (if (cursorMode) 8 else 10) * d
                while (abs(p.accX) >= sx) {
                    val dir = if (p.accX > 0) 1 else -1
                    listener?.onCursorMove(dir, 0)
                    p.accX -= dir * sx
                }
                if (cursorMode) {
                    val sy = 22 * d
                    while (abs(p.accY) >= sy) {
                        val dir = if (p.accY > 0) 1 else -1
                        listener?.onCursorMove(0, dir)
                        p.accY -= dir * sy
                    }
                } else p.accY = 0f
            }
            return
        }
        if (p.long && (k.kind == Kind.LETTER || k.kind == Kind.CHAR)) return
        val dx = x - p.x0
        val dy = y - p.y0
        val minDy = (if (k.kind == Kind.DEL) 4f else 6f) * d
        val ratio = if (k.kind == Kind.DEL) 0.75f else 1.2f
        if (canSwipe(k) && abs(dy) > minDy && (p.swipe != 0 || abs(dy) > abs(dx) * ratio)) {
            val dir = if (dy > 0) 1 else -1
            if (p.swipe != dir) {
                p.swipe = dir
                longTask?.let { handler.removeCallbacks(it) }
                repeatTask?.let { handler.removeCallbacks(it) }
            }
            val span = rowH() * (if (k.kind == Kind.DEL) 0.58f else 0.7f)
            val targetProg = ((abs(dy) - minDy) / span).coerceIn(0f, 1f)
            p.prog = if (k.kind == Kind.DEL) p.prog + (targetProg - p.prog) * 0.65f else targetProg
            invalidate()
            return
        }
        if (p.swipe != 0 && abs(dy) <= minDy) {
            p.swipe = 0
            p.prog = 0f
            invalidate()
        }
        if (p.swipe != 0 || k.kind == Kind.DEL || k.repeat) return
        if(!(glideEnabled && k.kind==Kind.LETTER) &&
            (abs(dx)>max(18*d,k.rect.width()*.65f) || abs(dy)>max(20*d,k.rect.height()*.65f))) {
            p.cancelled=true
            longTask?.let {handler.removeCallbacks(it)};longTask=null
            invalidate()
        }
        // Ordinary taps keep the key captured on DOWN. Swipes and glides
        // are resolved above, so release drift cannot select a neighbour.

    }

    private fun release(p: Press, fire: Boolean) {
        if(presses[p.id]===p)presses.remove(p.id)
        orderedLetters.remove(p)
        syncPopupOverlay()
        longTask?.let { handler.removeCallbacks(it) }
        longTask = null
        if (p.key.kind == Kind.DEL || p.key.repeat || p.repeating) {
            repeatTask?.let { handler.removeCallbacks(it) }
            repeatTask = null
        }
        if (p.key.kind == Kind.DEL && p.swipe != 0 && p.prog > 0.02f) {
            delReleaseProg = p.prog
            delReleaseDir = p.swipe
            removeCallbacks(delReleaseAnim)
            postOnAnimation(delReleaseAnim)
        }
        if (cursorMode && p.key.kind == Kind.SPACE) {
            cursorMode = false
            listener?.onCursorModeChange(false)
        }
        invalidate()
        if(!fire && p.gliding) listener?.onGlideCancel()
        val accepted=fire && !p.cancelled
        if(touchDiagnostics) {
            val s=p.sample;val choice=p.decision
            listener?.onTouchDiagnostic("up id=${p.id} x=${s?.x} y=${s?.y} major=${s?.major} minor=${s?.minor} tool=${s?.tool} key=${p.key.kind}:${p.key.letters} reason=${choice?.reason} choices=${choice?.choices?.map {it.key.letters to it.score}} accepted=$accepted swipe=${p.swipe} glide=${p.gliding}")
        }
        if (!accepted || p.fired) return
        if(p.calibration!=null && !p.long && !p.dragging && p.swipe==0 && !p.gliding) {
            val intended=rows.flatMap {it.keys}.firstOrNull {it.kind==Kind.LETTER && it.letters==p.calibration}
            if(intended!=null)onCalibrationTap?.invoke(p.calibration!!,(p.x0-intended.rect.centerX())/intended.rect.width(),(p.y0-intended.rect.centerY())/intended.rect.height())
            return
        }
        if(p.gliding) {
            glideTrace(p)?.let { listener?.onGlide(it) }
            parent?.requestDisallowInterceptTouchEvent(false)
            return
        }
        val k = p.key
        p.popup?.let { items -> items.getOrNull(p.popSel)?.let { listener?.onKey(Key(Kind.CHAR, it)) }; return }
        // 滑得够远（进度过 0.12）才算滑动输入，不够就当普通点击
        val swiped = p.swipe != 0 && p.prog > 0.12f
        if(p.long && k.hint!=null) {
            val action=if(k.gestureId!=null && k.kind==Kind.CHAR) {if(k.reversedSwipe)k.upAction else k.downAction} else null
            if(action?.command!=null)listener?.onKey(Key(Kind.ACTION,action.label,out=action.command!!))
            else listener?.onKey(Key(Kind.CHAR,action?.text ?: k.hint))
            return
        }
        if (swiped) {
            if (k.kind == Kind.DEL) listener?.onDeleteGesture(when(p.swipe){2->"right";-2->"left";1->"down";else->"up"})
            else {
                val action=if(p.swipe>0) k.downAction else k.upAction
                if(action?.command!=null) listener?.onKey(Key(Kind.ACTION,action.label,out=action.command!!))
                else (action?.text ?: if((p.swipe>0)!=k.reversedSwipe) k.hint else k.hint2)?.let {listener?.onKey(Key(Kind.CHAR,it))}
            }
            return
        }
        if (!p.dragging) listener?.onKey(k)
    }

    override fun onDetachedFromWindow() {
        finishLanguageTransition()
        super.onDetachedFromWindow()
        cancelAll()
    }

    companion object {
        private val RED = Color.parseColor("#B32635")
        private val BLUE = Color.parseColor("#2166AC")
    }
}
