package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.compose.runtime.MutableState
import java.io.File

/** Exercises the production dialog; simulated server/download states never launch an installer. */
object UpdateDialogRegression {
    fun run(i:Instrumentation) {
        val ctx=i.targetContext
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        auto.serviceInfo=auto.serviceInfo.apply {flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS}
        val activity=java.util.concurrent.atomic.AtomicReference<SettingsActivity>()
        val app=ctx.applicationContext as android.app.Application
        val callback=object:android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a:android.app.Activity){if(a is SettingsActivity)activity.set(a)}
            override fun onActivityCreated(a:android.app.Activity,b:Bundle?){}
            override fun onActivityStarted(a:android.app.Activity){}
            override fun onActivityPaused(a:android.app.Activity){}
            override fun onActivityStopped(a:android.app.Activity){}
            override fun onActivitySaveInstanceState(a:android.app.Activity,b:Bundle){}
            override fun onActivityDestroyed(a:android.app.Activity){}
        }
        app.registerActivityLifecycleCallbacks(callback)
        fun tree(n:Node?):List<Node> = if(n==null)emptyList() else listOf(n)+(0 until n.childCount).flatMap {tree(n.getChild(it))}
        fun nodes():List<Node>{
            auto.clearCache()
            return tree(auto.rootInActiveWindow) + auto.windows.filter {it.root?.packageName?.toString()==ctx.packageName}.flatMap {tree(it.root)}
        }
        fun has(t:String)=nodes().any {it.text?.lines()?.contains(t)==true||it.contentDescription?.toString()==t}
        fun hasProgress(expected:Float?)=nodes().any { node ->
            val range=node.rangeInfo
            node.isVisibleToUser && node.className=="android.widget.ProgressBar" &&
                if(expected==null) range==null
                else range!=null && range.min==0f && range.max==1f && kotlin.math.abs(range.current-expected)<.005f
        }
        fun waitFor(name:String,f:()->Boolean){
            val end=SystemClock.uptimeMillis()+35000
            while(SystemClock.uptimeMillis()<end){if(f())return;SystemClock.sleep(80)}
            val visible=nodes().mapNotNull {it.text?.toString()?.takeIf(String::isNotBlank)}.distinct().take(15)
            error("Timed out: $name, foreground=${auto.rootInActiveWindow?.packageName}, labels=$visible")
        }
        fun click(t:String) {
            var found:Node?=null
            for(attempt in 0..14) {
                found=nodes().firstOrNull {(it.text?.toString()==t||it.contentDescription?.toString()==t)&&it.isVisibleToUser&&!it.isEditable}
                if(found!=null)break
                nodes().firstOrNull {it.isScrollable}?.performAction(Node.ACTION_SCROLL_FORWARD);SystemClock.sleep(160)
            }
            var n=checkNotNull(found){"Missing "+t};n.performAction(Node.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id);SystemClock.sleep(100)
            repeat(5){if(n.performAction(Node.ACTION_CLICK)){SystemClock.sleep(220);return};n=n.parent?:error("Not clickable "+t)}
        }
        fun ui(f:()->Unit)=i.runOnMainSync(f)
        fun shell(cmd:String)=android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(cmd)).use {it.readBytes()}
        fun home(){
            activity.set(i.startActivitySync(Intent(ctx,SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as SettingsActivity)
            waitFor("home"){has("显示键盘")&&nodes().any {it.isEditable}}
        }
        val pictures=File(ctx.getExternalFilesDir(null),"update-dialog-pictures").apply {mkdirs()}
        fun capture(name:String){SystemClock.sleep(500);val b=checkNotNull(auto.takeScreenshot());File(pictures,name+".png").outputStream().use {b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name:String)=SettingsActivity::class.java.getDeclaredField(name).apply {isAccessible=true}.get(activity.get()) as MutableState<T>
        fun checking()=state<Boolean>("checkingUpdate\$delegate").value
        val prefs=Prefs.of(ctx);val previousCheck=prefs.getLong(Prefs.UPDATE_CHECKED,0L);val hadCheck=prefs.contains(Prefs.UPDATE_CHECKED)
        val previousTag=prefs.getString(Prefs.UPDATE_TAG,null)
        val previousNotes=prefs.getString(Prefs.UPDATE_NOTES,null)
        try {
            prefs.edit().putLong(Prefs.UPDATE_CHECKED,System.currentTimeMillis()).commit()
            ui {AppUpdate.clearInstallationResult(ctx)}
            home();click("输入设置");capture("01-菜单同宽对齐-小箭头")
            click("关于");capture("05-about");click("检查更新")
            waitFor("real network check finished"){!checking()&&has("更新历史")}
            val rel=state<UpdateChecker.Release?>("release");val file=state<File?>("downloadedApk");val download=state<Boolean>("downloading");val message=state<String>("updateState");val progress=state<String>("downloadState")
            val fraction=state<Float?>("downloadProgress");val validating=state<Boolean>("validatingUpdate")
            val original=listOf(rel.value,file.value,download.value,message.value,progress.value,fraction.value,validating.value)
            try {
                val checkState=state<Boolean>("checkingUpdate\$delegate")
                fun rotating()=nodes().any {it.contentDescription?.toString()=="检查更新图标"&&it.stateDescription?.toString()=="旋转中"}
                fun iconPixels():Int {
                    val icon=nodes().first {it.contentDescription?.toString()=="检查更新图标"}
                    val rect=android.graphics.Rect();icon.getBoundsInScreen(rect)
                    val b=checkNotNull(auto.takeScreenshot());var hash=1
                    for(y in rect.top.coerceAtLeast(0) until rect.bottom.coerceAtMost(b.height))
                        for(x in rect.left.coerceAtLeast(0) until rect.right.coerceAtMost(b.width))hash=31*hash+b.getPixel(x,y)
                    b.recycle();return hash
                }
                ui {checkState.value=true}
                waitFor("checking icon rotates"){rotating()}
                val firstIcon=iconPixels();SystemClock.sleep(190)
                check(iconPixels()!=firstIcon) {"Checking refresh icon stayed static"}
                capture("00-检查更新-旋转图标")
                ui {checkState.value=false}
                waitFor("checking icon stops"){!rotating()}
                i.sendStatus(0,Bundle().apply {putString("stream","Refresh icon changes rendered pixels while checking and stops when checking finishes\n")})
                val version=UpdateChecker.currentVersion(ctx)
                val sample = "统一更新弹窗标题样式，移除图标底色。\n\n## 下载\n\n大多数安卓手机请选择 **arm64**。"
                ui {
                    rel.value=UpdateChecker.Release("v99.0.0",sample,"https://github.com/Mayleaves/KongyeKeyboard/releases/download/v99.0.0/test.apk","")
                    file.value=null;progress.value=""
                }
                waitFor("update note headings"){has("更新内容")&&has("下载")&&has("下载更新")}
                val headings = nodes()
                fun headingBounds(label:String):android.graphics.Rect {
                    val node = headings.first {it.isVisibleToUser && it.text?.toString()==label}
                    return android.graphics.Rect().also { node.getBoundsInScreen(it) }
                }
                val first = headingBounds("更新内容")
                val second = headingBounds("下载")
                check(first.left == second.left && first.height() == second.height() && first.height() > 0) {
                    "Misaligned update headings: $first, $second"
                }
                capture("06-headings")
                i.sendStatus(0,Bundle().apply {putString("stream","UPDATE HEADINGS PASSED: $first, $second\n")})
                val richNotes="# 空叶键盘 99.0.0\n\n- 修复双指快打时触点 ID 复用覆盖待提交字母的问题，按按下顺序独立排队；补齐按键行间的触控空隙。\n- 邻键纠错增加有预算的备用拼写分支，保留原候选优先级；补齐重复尾字母的完整消费纠错。\n- 最近表情中的长颜文字按内容宽度排列，避免越界或相互重叠；点击区域随条目宽度调整。\n- 悬浮键盘工具按钮显示持续选中底色，拼音气泡与圆角卡片自然衔接。\n- 搜索键盘打开时，点击菜单立即横向切页，键盘同时收起，取消等待步骤；保留搜索内容和首页滚动位置。\n- 优化打字报告与更新弹窗视觉层级，支持 `arm64` 与通用安装包校验。"
                val future=UpdateChecker.Release("v99.0.0",richNotes,"https://github.com/Mayleaves/KongyeKeyboard/releases/download/v99.0.0/test.apk","")
                fun anchors():List<Int> {
                    val tree=nodes()
                    return listOf("关闭更新弹窗","更新内容","更新历史").map { label ->
                        val node=tree.first {it.isVisibleToUser && (it.text?.toString()==label || it.contentDescription?.toString()==label)}
                        android.graphics.Rect().also {node.getBoundsInScreen(it)}.top
                    }
                }
                ui {
                    UpdateChecker.rememberCheck(ctx,future,version)
                    rel.value=null;file.value=null;progress.value="";checkState.value=true
                }
                waitFor("cached preview before reply"){has("正在核对")&&has("更新内容")&&has(future.tag)}
                check(!has("下载更新")&&!has("安装更新")&&!hasProgress(null))
                val before=anchors()
                SystemClock.sleep(800)
                check(anchors()==before && has("正在核对") && !has("下载更新"))
                ui {rel.value=future;message.value="有新版本 v99.0.0";checkState.value=false}
                waitFor("download required"){has("发现新版本")&&has("下载更新")&&has("更新内容")&&!has("空叶键盘 99.0.0")};check(!has("安装更新"))
                check(anchors()==before) {"Dialog jumped after server response: $before -> ${anchors()}"}
                ui {checkState.value=true}
                waitFor("warm preview"){has("正在核对")&&has("更新内容")&&!has("下载更新")}
                check(anchors()==before)
                ui {checkState.value=false;progress.value="下载已取消"}
                i.sendStatus(0,Bundle().apply {putString("stream","UPDATE PREVIEW PASSED: cached, delayed 800ms, confirmed and warm positions $before\n")})
                capture("02-检查更新-原页面弹窗")
                ui {progress.value=""}
                ui {download.value=true;fraction.value=.37f}
                waitFor("download progress"){has("正在下载安装包")&&has("37%")&&hasProgress(.37f)&&has("取消下载")}
                check(!has("安装更新"))
                capture("03-下载安装包-进度条")
                ui {fraction.value=null;progress.value="已下载 24 MB"}
                waitFor("unknown download size"){has("已下载 24 MB")&&!has("37%")&&hasProgress(null)}
                ui {fraction.value=1f}
                ui {validating.value=true}
                waitFor("validation status"){has("正在校验安装包")&&!has("100%")&&!has("取消下载")&&hasProgress(null)}
                ui {validating.value=false}
                ui {download.value=false;rel.value=UpdateChecker.Release("v99.0.0","",null,"")}
                waitFor("no compatible asset"){has("暂无适配本机的安装包。")};check(!has("下载更新")&&!has("安装更新"))
                ui {rel.value=future;file.value=File(ctx.applicationInfo.sourceDir)}
                val granted=ctx.packageManager.canRequestPackageInstalls()
                waitFor("validated package action"){has(if(granted)"安装更新" else "允许安装")}
                ui {
                    file.value=null;rel.value=UpdateChecker.Release("v"+version,"",null,"")
                    UpdateChecker.rememberCheck(ctx,rel.value!!,version)
                }
                check(!prefs.contains(Prefs.UPDATE_NOTES))
                waitFor("up to date"){has("当前版本 v"+version+"，已是最新版本。")};check(!has("下载更新")&&!has("安装更新"))
                capture("07-current")
                ui {rel.value=null;message.value="检查失败：测试连接失败"}
                waitFor("retry after failure"){has("检查失败：测试连接失败")&&has("重新检查")};check(!has("下载更新")&&!has("安装更新"))
            } finally {
                ui {rel.value=original[0] as UpdateChecker.Release?;file.value=original[1] as File?;download.value=original[2] as Boolean;message.value=original[3] as String;progress.value=original[4] as String;fraction.value=original[5] as Float?;validating.value=original[6] as Boolean}
            }
            shell("input keyevent 4")
            waitFor("original page"){!has("软件更新")&&!has("发现新版本")&&has("检查更新")&&has("关于")}
            home();val search=nodes().first {it.isEditable};check(search.performAction(Node.ACTION_SET_TEXT,Bundle().apply {putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"检查更新")}));SystemClock.sleep(300)
            click("检查更新");waitFor("search entry dialog"){has("软件更新")&&has("更新历史")}
            shell("input keyevent 4");waitFor("search retained"){!has("软件更新")&&nodes().any {it.isEditable&&it.text?.toString()=="检查更新"}}
            home();click("关于");click("更新历史")
            @Suppress("UNCHECKED_CAST")
            val historyLoading=SettingsActivity::class.java.getDeclaredField("historyLoading").apply {isAccessible=true}.get(activity.get()) as MutableState<Boolean>
            waitFor("history initial request completed"){!historyLoading.value&&has("版本记录")}
            val historyButton=nodes().first {it.contentDescription?.toString()?.startsWith("刷新更新历史")==true}
            val historyBounds=android.graphics.Rect();historyButton.getBoundsInScreen(historyBounds)
            check(historyBounds.width()>0 && historyBounds.height()>0)
            fun historyPixels():Int {
                val rect=historyBounds
                val b=checkNotNull(auto.takeScreenshot());var hash=1
                for(y in rect.top.coerceAtLeast(0) until rect.bottom.coerceAtMost(b.height))
                    for(x in rect.left.coerceAtLeast(0) until rect.right.coerceAtMost(b.width))hash=31*hash+b.getPixel(x,y)
                b.recycle();return hash
            }
            try {
                ui {historyLoading.value=true};waitFor("history updating label"){has("正在刷新…")}
                val turning=historyPixels();SystemClock.sleep(190)
                check(historyPixels()!=turning) {"History refresh stayed static while loading"}
                ui {historyLoading.value=false};waitFor("history request completed label"){!has("正在刷新…")}
                val settling=historyPixels();SystemClock.sleep(70)
                check(historyPixels()!=settling) {"History refresh snapped still instead of easing to rest"}
                SystemClock.sleep(650)
                val stopped=historyPixels();SystemClock.sleep(150)
                check(historyPixels()==stopped) {"History refresh kept moving after settling"}
                capture("04-更新历史-归位完成")
                i.sendStatus(0,Bundle().apply {putString("stream","HISTORY REFRESH SETTLING PASSED: visible motion after completion, then stable normal icon\n")})
            } finally {ui {historyLoading.value=false}}
            i.sendStatus(0,Bundle().apply {putString("stream","UPDATE DIALOG PASSED: real check, original page/search preserved; verified known-size and unknown-size progress bars, validation, missing APK, cached APK with actual permission, current version and failure states. Installer was not launched.\n")})
        } finally {
            app.unregisterActivityLifecycleCallbacks(callback)
            ui {prefs.edit().putString(Prefs.UPDATE_TAG,previousTag).putString(Prefs.UPDATE_NOTES,previousNotes)
                .apply {if(hadCheck)putLong(Prefs.UPDATE_CHECKED,previousCheck)else remove(Prefs.UPDATE_CHECKED)}.commit()}
        }
    }
}
