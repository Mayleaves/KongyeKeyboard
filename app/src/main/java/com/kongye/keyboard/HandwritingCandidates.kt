package com.kongye.keyboard

/** OCR 没有备选接口，补充的形近字和联想词排在原始识别结果后面。 */
object HandwritingCandidates {
    private val symbolTypes=setOf(Character.CONNECTOR_PUNCTUATION.toInt(),
        Character.DASH_PUNCTUATION.toInt(),Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(),Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),Character.OTHER_PUNCTUATION.toInt(),
        Character.MATH_SYMBOL.toInt(),Character.CURRENCY_SYMBOL.toInt(),
        Character.MODIFIER_SYMBOL.toInt(),Character.OTHER_SYMBOL.toInt())
    /** Keep the model's punctuation and symbol classes as well as Han; do not promote
     * unrelated Latin/digit classes when recognizing a Chinese character. */
    fun supportedModelLabel(text:String):Boolean {
        if(text.codePointCount(0,text.length)!=1)return false
        val point=text.codePointAt(0)
        return Character.UnicodeScript.of(point)==Character.UnicodeScript.HAN ||
            Character.getType(point) in symbolTypes
    }
    private val chineseMarks=mapOf("," to "，","." to "。","?" to "？","!" to "！",
        ":" to "：",";" to "；","(" to "（",")" to "）","…" to "……")
    fun forLanguage(recognized:List<String>,chinese:Boolean):List<String> =
        singleCharacters(recognized).map {if(chinese)chineseMarks[it] ?: it else it}.distinct()
    fun geometricSymbols(strokes:List<List<FloatArray>>) = HandwritingSymbolGeometry.candidates(strokes)

    /** The model normalizes each axis, so nearly stationary dots can lose
     * their shape. Only two small, vertically aligned dots qualify here. */
    fun punctuationStrokes(strokes:List<List<FloatArray>>):List<String> {
        if(strokes.size!=2 || strokes.any {it.isEmpty()})return emptyList()
        val dots=strokes.map {stroke->
            if(stroke.any {it.size<2 || !it[0].isFinite() || !it[1].isFinite()})return emptyList()
            val left=stroke.minOf {it[0]};val right=stroke.maxOf {it[0]}
            val top=stroke.minOf {it[1]};val bottom=stroke.maxOf {it[1]}
            val length=stroke.zipWithNext().sumOf {(a,b)->kotlin.math.hypot((a[0]-b[0]).toDouble(),(a[1]-b[1]).toDouble())}.toFloat()
            floatArrayOf((left+right)/2,(top+bottom)/2,maxOf(right-left,bottom-top),length)
        }
        val gap=kotlin.math.abs(dots[0][1]-dots[1][1])
        return if(gap>1f && kotlin.math.abs(dots[0][0]-dots[1][0])<=gap*.18f &&
            dots.all {it[2]<=gap*.2f && it[3]<=gap*.8f})listOf(":") else emptyList()
    }

    /** A handwriting choice represents one character, never a guessed phrase. */
    fun singleCharacters(recognized:List<String>)=recognized.filter {
        it.codePointCount(0,it.length)==1 && !it.isBlank()
    }.distinct()
    private val similar = listOf(
        "大太犬天夫夭", "人入八", "十土士干千于", "日目白田由甲申电", "口囗回吕",
        "未末木本术禾", "王玉主生", "己已巳巴", "山出凶", "水永冰泉", "火灭灰炎",
        "小少沙", "刀力九丸", "牛午年", "乌鸟马", "月用甩", "贝见页", "手毛乎",
        "子了予", "今令金", "石右古舌", "文丈又义", "干开井并", "上止正下", "几儿凡",
        "好如妈她", "晴睛情清", "问间闻闷", "青清请情", "休体住往", "白百自首",
    )

    fun expand(recognized: List<String>, associate: (String) -> List<String>, similar: Boolean = true): List<String> {
        val originals = recognized.filter { it.isNotBlank() }.distinct()
        if (originals.isEmpty()) return emptyList()
        val out = LinkedHashSet(originals)
        val first = originals.first()
        if (similar && first.length == 1) {
            this.similar.filter { first[0] in it }.forEach { group ->
                group.forEach { if (out.size < 10) out.add(it.toString()) }
            }
        }
        associate(first).take(4).forEach { out.add(first + it) }
        return out.take(16)
    }
}
