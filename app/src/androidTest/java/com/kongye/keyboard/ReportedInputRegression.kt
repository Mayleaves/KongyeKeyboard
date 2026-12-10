package com.kongye.keyboard

import android.app.Instrumentation

/** Reuse the established phone-safe IME binding and restoration fixture. */
object ReportedInputRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean)=FastSpellingUiRegression.runReported(i,token,authorized)
}
