package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Independent synthetic symbol trajectories passed to the bundled recognizer. */
object HandwritingSymbolsRegression {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun line(vararg xy:Float)=(xy.indices step 2).map {floatArrayOf(xy[it],xy[it+1])}
        fun circle(x:Float,y:Float,r:Float)=(0..24).map {n->val a=n*2*Math.PI/24;floatArrayOf(x+r*kotlin.math.cos(a).toFloat(),y+r*kotlin.math.sin(a).toFloat())}
        val leftParen=listOf(line(65f,10f,48f,20f,36f,40f,34f,60f,44f,80f,64f,90f))
        fun mirror(strokes:List<List<FloatArray>>)=strokes.map {s->s.map {floatArrayOf(100-it[0],it[1])}}
        val less=listOf(line(80f,15f,20f,50f,80f,85f))
        val leftSquare=listOf(line(70f,10f,30f,10f,30f,90f,70f,90f))
        val leftBrace=listOf(line(70f,10f,50f,10f,42f,20f,42f,37f,35f,46f,25f,50f,35f,54f,42f,63f,42f,80f,50f,90f,70f,90f))
        val quotes=listOf(line(35f,10f,25f,18f,22f,30f,28f,37f),line(65f,10f,55f,18f,52f,30f,58f,37f))
        val probes=listOf(
            "+" to listOf(line(10f,50f,90f,50f),line(50f,10f,50f,90f)),
            "-" to listOf(line(10f,50f,90f,50f)),
            "×" to listOf(line(15f,15f,85f,85f),line(85f,15f,15f,85f)),
            "÷" to listOf(line(10f,50f,90f,50f),circle(50f,15f,3f),circle(50f,85f,3f)),
            "=" to listOf(line(10f,30f,90f,30f),line(10f,70f,90f,70f)),
            "%" to listOf(circle(25f,25f,15f),line(80f,10f,20f,90f),circle(75f,75f,15f)),
            "@" to listOf(line(68f,35f,58f,25f,43f,27f,35f,40f,34f,55f,43f,65f,58f,61f,68f,40f,63f,62f,70f,67f,82f,60f,89f,43f,85f,25f,72f,12f,49f,8f,27f,17f,14f,37f,15f,63f,31f,82f,56f,89f,80f,81f)),
            "#" to listOf(line(35f,10f,25f,90f),line(70f,10f,60f,90f),line(10f,35f,90f,35f),line(8f,65f,88f,65f)),
            "（" to leftParen,"）" to mirror(leftParen),"[" to leftSquare,"]" to mirror(leftSquare),
            "{" to leftBrace,"}" to mirror(leftBrace),"<" to less,">" to mirror(less),
            "≤" to (less+listOf(line(20f,95f,80f,95f))),
            "≥" to (mirror(less)+listOf(line(20f,95f,80f,95f))),
            "√" to listOf(line(10f,50f,25f,45f,40f,85f,60f,15f,95f,15f)),
            "∞" to listOf(line(50f,50f,32f,28f,15f,28f,7f,43f,13f,65f,30f,70f,50f,50f,70f,28f,87f,30f,94f,45f,87f,65f,70f,70f,50f,50f)),
            "→" to listOf(line(10f,50f,90f,50f),line(65f,25f,90f,50f,65f,75f)),
            "←" to listOf(line(90f,50f,10f,50f),line(35f,25f,10f,50f,35f,75f)),
            "$" to listOf(line(80f,20f,65f,10f,35f,10f,20f,25f,25f,40f,50f,50f,75f,60f,80f,75f,65f,90f,35f,90f,20f,80f),line(50f,0f,50f,100f)),
            "￥" to listOf(line(15f,10f,50f,45f,85f,10f),line(20f,50f,80f,50f),line(20f,68f,80f,68f),line(50f,45f,50f,95f)),
            "△" to listOf(line(50f,10f,10f,85f,90f,85f,50f,10f)),
            "☆" to listOf(line(50f,5f,62f,36f,95f,36f,69f,57f,80f,90f,50f,70f,20f,90f,31f,57f,5f,36f,38f,36f,50f,5f)),
            "；" to listOf(line(50f,15f,50f,17f),line(52f,62f,57f,67f,55f,78f,45f,88f)),
            "、" to listOf(line(30f,30f,50f,50f,65f,65f)),
            "……" to listOf(line(20f,50f,21f,50f),line(50f,50f,51f,50f),line(80f,50f,81f,50f)),
            "“" to quotes,"”" to mirror(quotes))
        for(s in listOf("+","-","×","÷","=","%","@","#","￥","$","→","☆","㎡","^"))
            check(HandwritingCandidates.supportedModelLabel(s)){"Symbol filtered: $s"}
        for(s in listOf("A","7","\n","你好"))check(!HandwritingCandidates.supportedModelLabel(s))
        for(target in listOf("≥","☆","”","……")) {
            val ink=probes.first {it.first==target}.second
            for(scale in listOf(.5f,1.7f)) {
                val moved=ink.map {s->s.map {floatArrayOf(it[0]*scale+120,it[1]*scale+75)}}
                val expected=if(target=="……")"…" else target
                check(expected in HandwritingCandidates.geometricSymbols(moved)){"Shape supplement lost $target after translation/scale"}
            }
        }
        for(ink in listOf(listOf(circle(50f,50f,30f)),listOf(line(10f,20f,90f,20f),line(10f,70f,90f,70f)),
            listOf(line(20f,10f,40f,50f,10f,90f),line(55f,10f,80f,90f))))
            check(HandwritingCandidates.geometricSymbols(ink).isEmpty()){ "Han/simple closed-shape false positive" }
        val ready=CountDownLatch(1);i.runOnMainSync {OpenHandwriting.prepare(i.targetContext){ready.countDown()}}
        check(ready.await(30,TimeUnit.SECONDS) && OpenHandwriting.ready && !OpenHandwriting.usingTemplate)
        val rows=JSONArray();val failures=mutableListOf<String>()
        for((target,strokes) in probes) {
            val done=CountDownLatch(1);var raw=emptyList<String>();val start=SystemClock.elapsedRealtime()
            i.runOnMainSync {check(OpenHandwriting.recognize(strokes,{raw=it;done.countDown()}))}
            check(done.await(15,TimeUnit.SECONDS)){"Timed out: $target"}
            val shown=HandwritingCandidates.forLanguage(raw,true);val ok=target in shown
            rows.put(JSONObject().put("target",target).put("raw",JSONArray(raw)).put("shown",JSONArray(shown))
                .put("passed",ok).put("totalMs",SystemClock.elapsedRealtime()-start))
            report("$target: $shown; pass=$ok")
            if(!ok)failures.add("Missing $target")
        }
        val ctx=i.targetContext
        File(ctx.getExternalFilesDir(null),"handwriting-symbols").apply {mkdirs()}.resolve("results.json").writeText(
            JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
                .put("cases",rows).put("failures",JSONArray(failures)).toString(2))
        report("HANDWRITING SYMBOLS: ${probes.size} trajectories, ${failures.size} missing")
        check(failures.isEmpty()){failures.joinToString()}
    }
}
