package com.kongye.keyboard

import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/** Optional bridge for exactly the bundled native ABI. A mismatch keeps key replay. */
object NativeBatchSupport {
    fun find(ctx:Context):File? {
        if(ctx.packageName!="com.kongye.keyboard")return null
        return runCatching {
            val manifest=JSONObject(ctx.assets.open("native-batch-support.json").bufferedReader().use{it.readText()})
            check(manifest.getInt("abiVersion")==1)
            val artifacts=manifest.getJSONArray("artifacts")
            val abi=android.os.Build.SUPPORTED_ABIS.first{candidate->(0 until artifacts.length()).any{artifacts.getJSONObject(it).getString("abi")==candidate}}
            fun digest(file:File):String {
                val hash=MessageDigest.getInstance("SHA-256")
                file.inputStream().use{input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n)}}
                return hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
            }
            val directory=File(ctx.applicationInfo.nativeLibraryDir)
            val pins=manifest.getJSONObject("runtimePins")
            val names=pins.keys().asSequence().filter{it.startsWith("jni/$abi/")}.toList()
            check(names.size>=6)
            for(name in names)check(digest(File(directory,name.substringAfterLast('/')))==pins.getString(name)) {"Runtime fingerprint differs"}
            val artifact=(0 until artifacts.length()).map{artifacts.getJSONObject(it)}.first{it.getString("abi")==abi}
            File(directory,"libkongyebatch.so").also{check(digest(it)==artifact.getString("sha256")){"Bridge fingerprint differs"}}
        }.onFailure {android.util.Log.w("KongyeFcitx","Optional batch bridge unavailable; using key replay ("+it.javaClass.simpleName+")")}.getOrNull()
    }
}
