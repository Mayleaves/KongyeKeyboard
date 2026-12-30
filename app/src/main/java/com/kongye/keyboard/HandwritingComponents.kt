package com.kongye.keyboard

import android.content.Context

/** Supplement a closed-label recognizer using general IDS geometry, not word overrides. */
@androidx.annotation.Keep
object HandwritingComponents {
    private val splits=mapOf('⿰' to 2,'⿱' to 2,'⿲' to 3,'⿳' to 3)
    private val arity=splits + mapOf('⿵' to 2,'⿴' to 2)
    @Volatile private var words:Map<String,List<String>> = emptyMap()
    @Volatile private var subtrees:Set<String> = emptySet()
    @Synchronized fun load(ctx:Context) {
        if(words.isNotEmpty())return
        val map=HashMap<String,MutableList<String>>();val parts=HashSet<String>()
        ctx.assets.open("handwriting-components.tsv").bufferedReader().useLines {lines->lines.forEach {line->
            val f=line.split('\t');if(f.size!=2)return@forEach
            map.getOrPut(f[0]){ArrayList()}.add(f[1])
            val codes=f[0].codePoints().toArray();var at=0
            fun node():String {
                val c=String(Character.toChars(codes[at++]));val n=arity[c.first()] ?: return c
                val value=c+(0 until n).joinToString(""){node()};parts.add(value);return value
            }
            node()
        }}
        subtrees=parts;words=map
    }
    fun release() {words=emptyMap();subtrees=emptySet()}

    private data class Box(val left:Float,val top:Float,val right:Float,val bottom:Float) {
        fun min(axis:Int)=if(axis==0)left else top
        fun max(axis:Int)=if(axis==0)right else bottom
    }

    /** Separate both outer posts before trying to cut the ink along either axis.
     * A closed box normally gets its bottom stroke after the interior. A 門 has
     * two short groups at the top, while a 门 has a dot and a single hooked roof. */
    private fun enclosure(bounds:List<Box>):Pair<String,IntRange>? {
        val x=bounds.minOf {it.left}; val y=bounds.minOf {it.top}
        val w=bounds.maxOf {it.right}-x; val h=bounds.maxOf {it.bottom}-y
        if(w<1f || h<1f)return null
        fun tall(b:Box)=b.top<y+.27f*h && b.bottom>y+.72f*h && b.bottom-b.top>.62f*h
        val left=(0..2).firstOrNull {i->tall(bounds[i]) && bounds[i].right<x+.36f*w} ?: return null
        val right=(0..minOf(bounds.lastIndex-1,9)).firstOrNull {i->
            tall(bounds[i]) && bounds[i].right>x+.78f*w
        } ?: return null
        val roof=bounds[right]
        val last=bounds.last()
        var start=maxOf(left,right)+1
        var end=bounds.lastIndex
        val prefix=when {
            left==0 && right==1 && roof.left<x+.25f*w &&
                last.top>y+.73f*h && last.left<x+.24f*w && last.right>x+.76f*w -> {
                end--
                "⿴囗"
            }
            left<2 && right==2 && roof.left in (x+.13f*w)..(x+.59f*w) &&
                bounds[1-left].let {it.bottom<y+.31f*h && it.right<x+.46f*w} -> "⿵门"
            right>=3 && roof.left>x+.36f*w -> {
                var leftBars=0; var rightBars=0
                for(i in 0..minOf(end-1,10)) {
                    if(i==left || i==right)continue
                    val b=bounds[i]
                    // The inner upright of a wing can be a separate stroke.
                    val upright=b.top<y+.2f*h && b.bottom-b.top>.11f*h && b.right-b.left<.18f*w
                    when {
                        b.bottom>y+.46f*h -> break
                        b.right<x+.59f*w && b.left<x+.27f*w -> leftBars++
                        b.left>x+.39f*w && b.right>x+.73f*w -> rightBars++
                        upright && b.right<x+.5f*w -> leftBars++
                        upright && b.left>x+.5f*w -> rightBars++
                        i<start -> return null
                        else -> break
                    }
                    start=maxOf(start,i+1)
                }
                if(leftBars<2 || rightBars<1 || start<6)return null
                "⿵門"
            }
            else -> return null
        }
        val inside=start..end
        if(inside.isEmpty() || inside.any {bounds[it].top<y+.12f*h})return null
        val center=(inside.minOf {bounds[it].left}+inside.maxOf {bounds[it].right})/2
        if(center !in (x+.27f*w)..(x+.73f*w) || inside.maxOf {bounds[it].bottom}<y+.42f*h)return null
        return prefix to inside
    }

    fun recognize(strokes:List<List<FloatArray>>,known:Set<String>,current:()->Boolean,
                  predict:(List<List<FloatArray>>)->List<String>):List<String> {
        if(strokes.size<4 || words.isEmpty() || !current())return emptyList()
        val dictionary=words;val trees=subtrees
        val bounds=strokes.map {s->Box(s.minOf {it[0]},s.minOf {it[1]},s.maxOf {it[0]},s.maxOf {it[1]})}
        val cache=HashMap<List<Int>,List<String>>();var budget=32
        fun split(ids:List<Int>,axis:Int,count:Int):List<List<Int>>? {
            val sorted=ids.sortedBy {(bounds[it].min(axis)+bounds[it].max(axis))/2}
            val low=ids.minOf {bounds[it].min(axis)};val high=ids.maxOf {bounds[it].max(axis)}
            val span=(high-low).coerceAtLeast(1f)
            val gaps=(0 until sorted.lastIndex).map {i->
                val a=(bounds[sorted[i]].min(axis)+bounds[sorted[i]].max(axis))/2
                val b=(bounds[sorted[i+1]].min(axis)+bounds[sorted[i+1]].max(axis))/2
                Triple(i,b-a,(a+b)/2)
            }.filter {(_,gap,cut)->gap>span*.08f && ids.none {bounds[it].min(axis)<cut-span*.20f && bounds[it].max(axis)>cut+span*.20f}}
                .sortedByDescending {it.second*minOf(it.first+1,ids.size-it.first-1)}.take(count-1).sortedBy {it.first}
            if(gaps.size!=count-1)return null
            val limits=listOf(-1)+gaps.map {it.first}+listOf(sorted.lastIndex)
            return limits.zipWithNext {a,b->sorted.subList(a+1,b+1).sorted()}.takeIf {it.all {part->part.isNotEmpty()}}
        }
        fun visit(ids:List<Int>,depth:Int):List<String> {
            cache[ids]?.let {return it}
            if(!current() || budget--<=0)return emptyList()
            val result=LinkedHashSet<String>()
            if(depth>0)result.addAll(predict(ids.map {strokes[it]}).take(2))
            // Small components are often written with two adjacent strokes in
            // the opposite order. Keep geometry unchanged and test those local
            // alternatives, rather than substituting a particular character.
            if(depth==2 && ids.size in 2..4)for(at in 0 until ids.lastIndex) {
                if(!current())return emptyList()
                val order=ids.toMutableList();val previous=order[at]
                order[at]=order[at+1];order[at+1]=previous
                result.addAll(predict(order.map {strokes[it]}).take(1))
            }
            if(depth<2 && ids.size>=4)for((op,n) in splits) {
                val groups=split(ids,if(op in "⿰⿲")0 else 1,n) ?: continue
                val choices=groups.map {visit(it,depth+1).take(18)}
                fun combine(at:Int,key:String) {
                    if(!current())return
                    if(at==choices.size) {
                        dictionary[key]?.take(4)?.let {result.addAll(it)}
                        if(key in trees)result.add(key)
                    } else choices[at].forEach {combine(at+1,key+it)}
                }
                combine(0,op.toString())
            }
            return result.take(18).also {cache[ids]=it}
        }
        val enclosed=enclosure(bounds)?.let { (prefix,range) ->
            val inside=range.map {strokes[it]}
            // The inner glyph can have only two touch events per stroke. Match
            // the model's regular eight-point input before trying raw events.
            val sampled=predict(OpenHandwriting.uniformStrokes(inside,8))
            val raw=if(current())predict(inside) else emptyList()
            val parts=(sampled.take(2)+raw.take(2)).distinct()
            val hits=parts.flatMap {dictionary[prefix+it].orEmpty()}.distinct()
            if(hits.isNotEmpty() && hits.first() in known)emptyList() else {
                // Sparse inner strokes can rank a component just below two
                // visually similar ones. Reuse the same inference and prefer
                // results with an offline reading over unannotated alternatives.
                val annotated=hits.filter(HandwritingPinyin::hasReading).ifEmpty {
                    sampled.drop(2).take(4).flatMap {dictionary[prefix+it].orEmpty()}
                        .filter(HandwritingPinyin::hasReading)
                }
                (annotated+hits).distinct().take(3)
            }
        }.orEmpty()
        if(!current())return emptyList()
        return (enclosed+visit(strokes.indices.toList(),0)).filter {it.codePointCount(0,it.length)==1 && it !in known &&
            (HandwritingPinyin.hasReading(it) || Character.UnicodeScript.of(it.codePointAt(0))==Character.UnicodeScript.HAN)}.distinct().take(12)
    }
}
