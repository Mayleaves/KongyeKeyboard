package com.kongye.keyboard

import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable

/** Same contour for letter keys, symbol keys and grouped side columns. */
internal fun Skin.keyRadii(density:Float,out:FloatArray) {
    val big=radius*density
    val small=if(leafCorners)4*density else big
    for(i in out.indices)out[i]=if(i/2%2==0)big else small
}

internal fun Skin.keyPath(path:Path,rect:RectF,density:Float,radii:FloatArray) {
    keyRadii(density,radii)
    path.reset()
    path.addRoundRect(rect,radii,Path.Direction.CW)
}

internal fun Skin.keyBackground(color:Int,density:Float)=GradientDrawable().apply {
    setColor(color)
    cornerRadii=FloatArray(8).also {keyRadii(density,it)}
}

/** Reserve the same one-dp lower edge as the canvas-drawn number keys. */
internal fun Skin.raisedKeyBackground(color:Int,density:Float):android.graphics.drawable.Drawable {
    if(keyShadow==0)return keyBackground(color,density)
    val drop=kotlin.math.max(1,kotlin.math.round(density).toInt())
    return object:android.graphics.drawable.LayerDrawable(arrayOf(
        keyBackground(keyShadow,density),keyBackground(color,density)
    )) {
        private val clip=Path()
        private val corners=FloatArray(8)
        override fun getOutline(outline:android.graphics.Outline) {
            this@raisedKeyBackground.keyPath(clip,RectF(bounds),density,corners)
            outline.setConvexPath(clip)
        }
    }.apply {
        setLayerInset(0,0,drop,0,0)
        setLayerInset(1,0,0,0,drop)
        setPadding(0,0,0,drop)
    }
}
