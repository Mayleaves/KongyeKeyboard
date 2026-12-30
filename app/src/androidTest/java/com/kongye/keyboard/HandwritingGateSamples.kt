package com.kongye.keyboard

/** Synthetic paths on a 100 × 100 pad. Keep corner-only samples as well as spaced touch points. */
internal object HandwritingGateSamples {
    private fun line(vararg xy:Int) = xy.indices.step(2).map { floatArrayOf(xy[it].toFloat(),xy[it+1].toFloat()) }
    private val gate = listOf(
        line(12,9,11,50,10,94), line(13,10,42,9,41,33), line(13,21,41,20), line(12,33,41,32),
        line(57,9,56,33), line(58,10,89,8,90,89,88,94,79,90), line(58,21,88,20), line(57,33,87,32)
    )
    private val simplified = listOf(line(18,8,26,18),line(12,22,10,95),line(35,12,89,10,89,93,78,89))
    private val stand = listOf(
        line(48,36,52,41),line(30,45,49,44,71,43),line(36,48,41,56),line(63,47,57,57),line(24,60,51,59,76,58)
    )
    private val sun = listOf(line(34,64,35,89),line(35,65,66,64,65,89),line(36,76,64,75),line(35,88,65,87))
    private val sound = stand + sun
    private fun box(inside:List<List<FloatArray>>) =
        listOf(line(9,8,10,94),line(10,9,89,8,90,93)) + inside + listOf(line(10,92,89,92))
    val an = gate + sound
    val slantedAn = an.map { stroke ->
        stroke.zipWithNext().flatMap { (a,b) ->
            (0..6).map { n ->
                val y = a[1] + (b[1] - a[1])*n/6
                floatArrayOf(a[0] + (b[0] - a[0])*n/6 + (50-y)*.12f, y*.93f + 3)
            }
        }
    }
    // Vary each vertex independently, including the two short sides of 門.
    private fun variedAn(seed:Int):List<List<FloatArray>> {
        val random=java.util.Random(seed.toLong())
        fun offset()=random.nextFloat()*4-2
        return an.map {s -> s.map {p -> floatArrayOf(p[0]+offset(),p[1]+offset())}}
    }
    val positive = listOf(
        "闇" to an, "闇" to slantedAn, "闇" to (gate.filterIndexed { i,_ -> i!=2 && i!=6 } + sound),
        "間" to (gate + sun.map { s -> s.map { floatArrayOf(it[0], 43+(it[1]-64)*1.6f) } }),
        "問" to (gate + listOf(line(31,47,32,80),line(31,48,70,46,69,79),line(32,80,69,78))),
        "閑" to (gate + listOf(line(24,55,77,54),line(50,38,50,89),line(48,55,39,68,23,81),line(54,56,66,70,78,78))),
        "𬮴" to (simplified + sound),
        "囯" to box(listOf(line(32,29,67,28),line(34,51,66,50),line(49,29,49,73),line(27,74,73,73))),
        "囦" to box(listOf(line(26,40,39,40,35,56,21,69),line(49,21,49,78,41,73),line(73,29,57,45),line(51,40,63,58,79,70)))
    ) + (1..6).map {"闇" to variedAn(it)}
    val negatives = listOf(
        "門" to gate, "音" to sound, "间" to (simplified + sun),
        "暗" to (sun.map { s -> s.map { floatArrayOf((it[0]-34)*.8f+5, 24+(it[1]-64)*2.1f) } } +
            sound.map { s -> s.map { floatArrayOf(it[0]+16, 10+(it[1]-36)*1.5f) } })
    )
}
