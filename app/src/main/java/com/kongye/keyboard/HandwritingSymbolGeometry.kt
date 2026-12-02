package com.kongye.keyboard

import kotlin.math.abs
import kotlin.math.hypot

/** Conservative shape supplements for symbols whose sparse samples are ambiguous.
 * These add candidates; they never remove model-predicted Chinese characters. */
internal object HandwritingSymbolGeometry {
    private class Stroke(val p:List<FloatArray>) {
        val left=p.minOf {it[0]};val right=p.maxOf {it[0]}
        val top=p.minOf {it[1]};val bottom=p.maxOf {it[1]}
        val w=right-left;val h=bottom-top
        val x=(left+right)/2;val y=(top+bottom)/2
        val length=p.zipWithNext().sumOf {(a,b)->distance(a,b).toDouble()}.toFloat()
        val chord=distance(p.first(),p.last())
    }
    private fun distance(a:FloatArray,b:FloatArray)=hypot(a[0]-b[0],a[1]-b[1])
    fun candidates(input:List<List<FloatArray>>):List<String> {
        if(input.isEmpty() || input.size>6 || input.any {s->s.isEmpty() || s.any {it.size<2 || !it[0].isFinite() || !it[1].isFinite()}})return emptyList()
        val s=input.map(::Stroke);val out=linkedSetOf<String>()
        if(s.size in listOf(3,6)) {
            val dots=s.sortedBy {it.x};val gap=dots.zipWithNext().minOf {(a,b)->b.x-a.x}
            if(gap>1 && dots.maxOf {it.y}-dots.minOf {it.y}<gap*.25f &&
                dots.all {maxOf(it.w,it.h)<gap*.25f && it.length<gap*.8f})out.add("…")
        }
        if(s.size==2) {
            for((line,angle) in listOf(s[0] to s[1],s[1] to s[0])) {
                if(line.w<=1 || line.h>line.w*.12f || line.length>line.chord*1.15f ||
                    angle.w<=1 || angle.h<=1 || line.y<angle.bottom+angle.h*.05f ||
                    line.y>angle.bottom+angle.h*.65f || line.w<angle.w*.6f ||
                    line.right<angle.x || line.left>angle.x)continue
                val a=angle.p.first();val b=angle.p.last();val endX=(a[0]+b[0])/2
                if(abs(a[0]-b[0])>angle.w*.25f || abs(a[1]-b[1])<angle.h*.6f)continue
                val tip=angle.p.maxBy {abs(it[0]-endX)}
                if(abs(tip[0]-endX)<angle.w*.7f || tip[1]<angle.top+angle.h*.2f || tip[1]>angle.bottom-angle.h*.2f)continue
                out.add(if(tip[0]>endX)"≥" else "≤")
            }
            val a=s[0];val b=s[1];val gap=abs(a.x-b.x)
            fun bend(v:Stroke):Int {
                if(v.w<=1 || v.h<v.w*1.2f || v.h>v.w*5f)return 0
                val ends=v.p.first()[0] to v.p.last()[0]
                val left=minOf(ends.first,ends.second)-v.left
                val right=v.right-maxOf(ends.first,ends.second)
                return if(left>v.w*.25f && left>right) -1 else if(right>v.w*.25f && right>left)1 else 0
            }
            val bend=bend(a)
            if(bend!=0 && bend==bend(b) && gap>maxOf(a.w,b.w)*1.5f &&
                gap<maxOf(a.h,b.h)*3 && abs(a.y-b.y)<maxOf(a.h,b.h)*.3f &&
                minOf(a.h,b.h)>maxOf(a.h,b.h)*.6f) {
                out.add(if(bend<0)"“" else "”")
                out.add(if(bend<0)"”" else "“")
            }
        }
        if(s.size==1) {
            val v=s.first();val size=maxOf(v.w,v.h)
            if(size>1 && minOf(v.w,v.h)>size*.55f && v.chord<size*.15f && v.length>size*3) {
                val p=v.p.dropLast(1)
                if(p.size>=10) {
                    val radii=p.map {hypot(it[0]-v.x,it[1]-v.y)}
                    val low=radii.min();val high=radii.max()
                    val peaks=radii.indices.count {n->radii[n]>low+(high-low)*.7f &&
                        radii[n]>radii[(n+radii.size-1)%radii.size] && radii[n]>radii[(n+1)%radii.size]}
                    if(high>low*1.5f && peaks==5)out.add("☆")
                }
            }
        }
        return out.toList()
    }
}
