package com.kongye.keyboard

/** Reject weak long native guesses; never change spelling or invent replacements. */
internal object CandidateQuality {
    @Volatile var enabled=true

    internal fun rejection(raw:String,c:Cand):String? {
        if(raw.length !in 8..32||raw.any{it !in 'a'..'z'}||c.n!=raw.length||
            c.w.codePointCount(0,c.w.length)<4||!c.correction||c.fuzzy||c.e!=null||
            Lexicon.knownWord(c.w)||c.nativeChoice?.schema!="fcitx/pinyin"||c.nativeChoice.source!=raw)return null
        val reading=c.py.orEmpty().replace(" ","").replace("'","")
        val distance=SpellingAssist.repairDistance(raw,reading)
        // A decoded, standard full spelling with a bounded supported repair
        // is stronger evidence than an inferred native sentence path.
        if(c.nativeChoice.raw==reading&&distance in 1..2&&SpellingAssist.allows(raw,c.py.orEmpty()))return null
        if(distance<=2||SpellingAssist.wordCost(raw,c.py.orEmpty())<16)return null
        return "unsupported-multi-edit-sentence"
    }

    internal fun filter(raw:String,words:List<Cand>):List<Cand> = words.filter{rejection(raw,it)==null}
}
