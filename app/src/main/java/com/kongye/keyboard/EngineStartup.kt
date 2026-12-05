package com.kongye.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One startup shared by settings and the IME; only candidate workers await it. */
object EngineStartup {
    private class Task {
        val native=CountDownLatch(1)
        val all=CountDownLatch(1)
        val callbacks=ArrayList<()->Unit>()
        var finished=false
    }
    private val lock=Any()
    @Volatile private var task:Task?=null
    private val main=Handler(Looper.getMainLooper())

    fun start(ctx:Context,onReady:()->Unit = {}) {
        synchronized(lock) {
            task?.let { existing ->
                if(existing.finished) main.post {onReady()} else existing.callbacks.add(onReady)
                return
            }
            val next=Task();next.callbacks.add(onReady);task=next
            val app=ctx.applicationContext
            Thread({
                try {
                    // Normal decoding uses native spelling correction. Keep the
                    // costly portable correction index lazy for engine failures.
                    Lexicon.load(app,deferCorrections=true)
                    FcitxEngine.initialize(app)
                    next.native.countDown()
                    PinyinEngine.initialize(app)
                } catch(t:Exception) {
                    android.util.Log.e("KongyeStartup","Engine preparation failed",t)
                } finally {
                    next.native.countDown();next.all.countDown()
                    val callbacks=synchronized(lock) {next.finished=true;next.callbacks.toList().also {next.callbacks.clear()}}
                    callbacks.forEach {callback->main.post {callback()}}
                }
            },"Kongye engine preparation").start()
        }
    }

    /** No UI wait: candidatesLive runs on the cancellable candidate worker. */
    fun awaitCandidates(keys:List<String>,abbr:Boolean,current:()->Boolean) {
        val active=task ?: return
        fun await(latch:CountDownLatch) {
            while(true) {
                if(!current() || Thread.currentThread().isInterrupted)throw CancellationException()
                if(latch.await(10,TimeUnit.MILLISECONDS))return
            }
        }
        if(abbr && keys.all {it.length==1}) {
            await(active.native)
            if(FcitxEngine.ready)return
        }
        await(active.all)
    }
}
