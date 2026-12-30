package com.kongye.keyboard

private typealias InkPart = List<List<FloatArray>>

/** Hand-drawn test paths on a 100 × 100 pad. Each inner list is one pen-down gesture. */
internal object RareInkSamples {
    private fun pen(vararg xy: Int) = xy.indices.step(2).map {
        floatArrayOf(xy[it].toFloat(), xy[it + 1].toFloat())
    }

    private fun InkPart.at(x: Int, y: Int, w: Int, h: Int): InkPart = map { stroke ->
        stroke.map { p -> floatArrayOf(x + p[0] * w / 100f, y + p[1] * h / 100f) }
    }

    private fun three(part: InkPart, left: InkPart = part) =
        part.at(23, 1, 55, 46) + left.at(1, 49, 46, 49) + part.at(51, 47, 48, 51)

    private fun four(part: InkPart) =
        part.at(2, 2, 45, 44) + part.at(52, 1, 46, 46) +
            part.at(1, 51, 47, 47) + part.at(51, 50, 48, 49)

    private val mouth = listOf(
        pen(8, 7, 11, 50, 13, 97), pen(9, 8, 90, 4, 84, 94), pen(14, 91, 85, 88)
    )
    private val sun = mouth.take(2) + listOf(pen(13, 50, 76, 47)) + mouth.takeLast(1)
    private val field = mouth.take(2) + listOf(
        pen(12, 50, 82, 48), pen(50, 8, 49, 90)
    ) + mouth.takeLast(1)

    private val moon = listOf(
        pen(21, 8, 21, 48, 17, 73, 4, 96), pen(22, 8, 87, 5, 88, 89, 85, 95, 66, 89),
        pen(21, 36, 79, 33), pen(20, 61, 78, 59)
    )
    private val stand = listOf(
        pen(46, 4, 54, 21), pen(15, 30, 87, 27), pen(26, 40, 36, 75),
        pen(75, 37, 68, 58, 56, 84), pen(4, 90, 50, 88, 96, 85)
    )
    private val dragon = stand.at(1, 3, 49, 36) + listOf(
        pen(10, 43, 10, 75, 9, 96), pen(11, 43, 42, 42, 42, 94, 40, 97, 33, 93),
        pen(11, 60, 39, 59), pen(11, 76, 38, 75),
        pen(58, 15, 92, 13), pen(57, 3, 56, 29, 90, 27, 89, 43),
        pen(58, 44, 90, 42), pen(56, 44, 56, 86, 58, 93, 69, 95, 90, 94, 95, 91, 97, 81),
        pen(57, 56, 87, 54), pen(57, 68, 87, 66), pen(58, 80, 88, 78)
    )
    private val rain = listOf(
        pen(16, 7, 85, 4), pen(11, 23, 6, 51), pen(12, 25, 95, 22, 88, 45),
        pen(50, 8, 49, 95), pen(21, 40, 35, 50), pen(20, 65, 34, 76),
        pen(62, 39, 77, 48), pen(61, 63, 76, 74)
    )
    private val thunder = rain.at(0, 2, 100, 46) + field.at(11, 50, 79, 48)
    private val fish = listOf(
        pen(36, 3, 26, 18, 8, 32), pen(30, 13, 70, 11, 55, 31)
    ) + field.at(12, 29, 78, 48) + listOf(
        pen(19, 79, 14, 89, 6, 96), pen(36, 80, 40, 94),
        pen(59, 79, 66, 92), pen(80, 78, 89, 86, 95, 96)
    )
    private fun deer(narrow: Boolean) = listOf(
        pen(48, 3, 55, 13), pen(17, 17, 92, 15), pen(17, 17, 16, 54, 12, 77, 3, 96),
        pen(18, 33, 84, 31, 82, 53), pen(40, 17, 39, 52), pen(62, 17, 61, 51),
        pen(18, 54, 86, 52), pen(29, 72, 51, 69), pen(28, 59, 28, 94, 52, 84),
        if (narrow) pen(61, 72, 87, 66) else pen(88, 62, 76, 69, 60, 73),
        pen(59, 58, 59, 87, 62, 93, 73, 95, 90, 94, 95, 90, 96, 81)
    )
    private val ox = listOf(
        pen(26, 12, 21, 27, 7, 47), pen(22, 29, 83, 26),
        pen(4, 59, 49, 57, 96, 55), pen(53, 3, 52, 45, 51, 96)
    )
    private val oxLeft = ox.take(2) + listOf(pen(54, 4, 52, 96), pen(5, 72, 91, 54))
    private val gold = listOf(
        pen(50, 3, 34, 23, 16, 37, 3, 42), pen(51, 7, 72, 26, 89, 36, 97, 38),
        pen(28, 38, 73, 36), pen(14, 56, 84, 54), pen(50, 38, 50, 91),
        pen(23, 65, 34, 82), pen(78, 63, 65, 82), pen(8, 94, 49, 92, 93, 91)
    )
    private val water = listOf(
        pen(49, 3, 50, 50, 50, 89, 46, 96, 34, 89),
        pen(8, 33, 37, 31, 29, 53, 18, 69, 4, 79),
        pen(87, 20, 73, 34, 60, 44), pen(51, 28, 63, 51, 79, 69, 97, 78)
    )
    private val tree = listOf(
        pen(9, 34, 89, 30), pen(49, 5, 50, 53, 49, 96),
        pen(46, 34, 31, 57, 15, 73, 4, 79), pen(54, 34, 70, 56, 85, 70, 97, 75)
    )
    private val earth = listOf(pen(19, 40, 82, 37), pen(51, 4, 49, 89), pen(4, 93, 96, 89))
    private val fire = listOf(
        pen(17, 27, 23, 37, 25, 50), pen(87, 23, 77, 35, 65, 44),
        pen(50, 4, 49, 32, 44, 55, 33, 74, 18, 86, 4, 94),
        pen(51, 36, 60, 57, 74, 76, 88, 88, 96, 91)
    )
    private val joy = listOf(
        pen(5, 14, 94, 12), pen(49, 2, 50, 24), pen(16, 26, 85, 24)
    ) + mouth.at(15, 31, 70, 18) + listOf(
        pen(27, 52, 34, 62), pen(72, 50, 63, 64), pen(3, 66, 96, 64)
    ) + mouth.at(10, 71, 80, 27)

    private val sky = listOf(
        pen(47, 3, 53, 13), pen(13, 18, 7, 38), pen(14, 19, 95, 16, 87, 34),
        pen(39, 26, 26, 39, 9, 46), pen(61, 26, 75, 33, 90, 45),
        pen(23, 58, 78, 55), pen(51, 58, 49, 90), pen(6, 94, 92, 91)
    )
    private val hope = listOf(
        pen(79, 4, 59, 15, 21, 26), pen(26, 6, 51, 14, 81, 27),
        pen(7, 38, 95, 35), pen(44, 24, 34, 42, 21, 57, 3, 68),
        pen(28, 56, 27, 85), pen(28, 56, 85, 53, 85, 81, 82, 84, 74, 80),
        pen(56, 43, 55, 97)
    )

    val samples: List<Pair<String, List<List<FloatArray>>>> = listOf(
        "龘" to three(dragon),
        "靐" to three(thunder),
        "鱻" to three(fish),
        "麤" to three(deer(false), deer(true)),
        "犇" to three(ox, oxLeft),
        "鑫" to three(gold),
        "淼" to three(water),
        "森" to three(tree),
        "垚" to three(earth),
        "焱" to three(fire),
        "囍" to (joy.at(1, 3, 48, 96) + joy.at(50, 2, 49, 96)),
        // 𠮷 has 土 above 口. In 吉 the upper horizontal is longer.
        "𠮷" to (earth.at(1, 2, 98, 48) + mouth.at(13, 55, 75, 42)),
        "𪚥" to four(dragon),
        "㵘" to four(water),
        "䨻" to four(thunder),
        "雩" to (rain.at(1, 2, 98, 45) + listOf(
            pen(17, 51, 82, 49), pen(4, 65, 95, 63),
            pen(32, 65, 26, 77, 77, 75, 73, 91, 68, 96, 51, 92)
        )),
        "曌" to (sun.at(8, 3, 39, 35) + moon.at(47, 1, 48, 42) + sky.at(1, 42, 98, 57)),
        "玥" to (listOf(
            pen(7, 19, 40, 16), pen(8, 48, 37, 45), pen(24, 19, 23, 77), pen(4, 84, 40, 71)
        ) + moon.at(40, 4, 60, 96)),
        "晞" to (sun.at(1, 19, 32, 62) + hope.at(32, 3, 67, 95)),
        "旻" to (sun.at(18, 2, 64, 37) + listOf(
            pen(46, 40, 53, 49), pen(8, 55, 92, 53),
            pen(68, 54, 57, 69, 39, 83, 19, 91, 4, 96),
            pen(29, 55, 41, 69, 58, 81, 78, 90, 96, 94)
        ))
    )
}
