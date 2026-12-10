package com.kongye.keyboard;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Parcel;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/** SDK-only checkpoint: compatible with the previously installed target APK.
 * Full preferences remain in app-private storage; receipts expose safe settings and file hashes only. */
public final class DeviceStateCheckpoint {
    private static final String[] FILES={"user_lexicon.txt","typing-stats.json"};
    private static final String[] KEYS={"learn","v3_stats_enabled","assoc","zh","abbr","float_mode","vault_fill","layout","v3_pinyin_position","fuzzy","v3_fuzzy_enabled","v3_correction_enabled","v3_correct_near","v3_correct_swap","v3_correct_extra","v3_correct_missing"};
    private static String hash(File file)throws Exception {
        if(!file.exists())return "missing";
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(FileInputStream in=new FileInputStream(file)){byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1)md.update(buffer,0,n);}
        StringBuilder out=new StringBuilder();for(byte b:md.digest())out.append(String.format("%02x",b&255));return out.toString();
    }
    private static Map<String,String> hashes(Context ctx)throws Exception {Map<String,String> out=new HashMap<>();for(String name:FILES)out.put(name,hash(new File(ctx.getFilesDir(),name)));return out;}
    private static JSONObject settings(Map<String,?> values)throws Exception {JSONObject out=new JSONObject();for(String key:KEYS)out.put(key,values.containsKey(key)?values.get(key):JSONObject.NULL);return out;}
    public static void run(Instrumentation i,String token,String action,boolean authorized)throws Exception {
        if(!android.os.Build.MODEL.startsWith("sdk_")&&!authorized)throw new IllegalStateException("Physical checkpoint requires explicit authorization");
        if(!token.matches("[a-f0-9]{32}")||!java.util.Arrays.asList("capture","restore").contains(action))throw new IllegalArgumentException("Invalid checkpoint request");
        Context ctx=i.getTargetContext();SharedPreferences prefs=ctx.getSharedPreferences("kongye",Context.MODE_PRIVATE);
        File backup=new File(ctx.getFilesDir(),"qa-phone-checkpoint-"+token+".bin");
        JSONObject receipt=new JSONObject().put("runToken",token).put("action",action).put("appVersion",ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0).versionName);
        boolean passed=false;
        try {
            if("capture".equals(action)) {
                // Enter the synthetic fixture before any test settings are changed.
                String component=ctx.getPackageName()+".test/"+ctx.getPackageName()+".TypingFormActivity";
                try(android.os.ParcelFileDescriptor.AutoCloseInputStream stream=new android.os.ParcelFileDescriptor.AutoCloseInputStream(i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).executeShellCommand("am start -W -f 0x10008000 -n "+component+" --ez show_keyboard false --ez bottom true"))){stream.readAllBytes();}
                i.waitForIdleSync();SystemClock.sleep(250);
                if(backup.exists())throw new IllegalStateException("Refusing to overwrite a checkpoint");
                Map<String,Object> original=new HashMap<>(prefs.getAll());Map<String,String> originalHashes=hashes(ctx);
                Parcel parcel=Parcel.obtain();
                try {parcel.writeString(token);parcel.writeMap(original);parcel.writeMap(originalHashes);
                    try(FileOutputStream out=new FileOutputStream(backup)){out.write(parcel.marshall());out.getFD().sync();}
                } finally {parcel.recycle();}
                receipt.put("settings",settings(original)).put("dataHashes",new JSONObject(originalHashes)).put("snapshotStored",true);
                passed=true;
            } else {
                if(!backup.exists())throw new IllegalStateException("No checkpoint file; no settings restored");
                Parcel parcel=Parcel.obtain();Map<String,Object> original;Map<String,String> originalHashes;
                try {byte[] bytes=Files.readAllBytes(backup.toPath());parcel.unmarshall(bytes,0,bytes.length);parcel.setDataPosition(0);
                    if(!token.equals(parcel.readString()))throw new IllegalStateException("Checkpoint token mismatch");
                    original=(Map<String,Object>)parcel.readHashMap(null);originalHashes=(Map<String,String>)parcel.readHashMap(null);
                } finally {parcel.recycle();}
                receipt.put("settingsBeforeRestore",settings(prefs.getAll()));
                final Map<String,Object> saved=original;
                java.util.concurrent.atomic.AtomicReference<Throwable> restoreFailure=new java.util.concurrent.atomic.AtomicReference<>();
                i.runOnMainSync(()->{try {SharedPreferences.Editor edit=prefs.edit().clear();
                    for(Map.Entry<String,Object> item:saved.entrySet()){String key=item.getKey();Object v=item.getValue();
                        if(v instanceof String)edit.putString(key,(String)v);else if(v instanceof Boolean)edit.putBoolean(key,(Boolean)v);
                        else if(v instanceof Integer)edit.putInt(key,(Integer)v);else if(v instanceof Long)edit.putLong(key,(Long)v);
                        else if(v instanceof Float)edit.putFloat(key,(Float)v);else if(v instanceof Set)edit.putStringSet(key,(Set<String>)v);
                        else throw new IllegalStateException("Unsupported preference type");
                    }
                    if(!edit.commit())throw new IllegalStateException("Preference restore failed");
                }catch(Throwable e){restoreFailure.set(e);}});
                if(restoreFailure.get()!=null)throw new IllegalStateException("Preference restore callback failed",restoreFailure.get());
                boolean settingsPreserved=original.equals(prefs.getAll());Map<String,String> after=hashes(ctx);boolean dataPreserved=originalHashes.equals(after);
                receipt.put("settingsPreserved",settingsPreserved).put("personalDataPreserved",originalHashes.get("user_lexicon.txt").equals(after.get("user_lexicon.txt")))
                    .put("statsDataPreserved",originalHashes.get("typing-stats.json").equals(after.get("typing-stats.json"))).put("dataHashesBefore",new JSONObject(originalHashes)).put("dataHashesAfter",new JSONObject(after)).put("settingsAfter",settings(prefs.getAll()));
                passed=settingsPreserved&&dataPreserved;
                if(passed&&!backup.delete())throw new IllegalStateException("Cannot retire verified checkpoint");
            }
        }catch(Throwable e){passed=false;receipt.put("error",e.getClass().getSimpleName()+": "+e.getMessage());}
        finally {receipt.put("complete",true).put("passed",passed);
            File file=new File(ctx.getExternalFilesDir(null),"phone-checkpoint/"+action+".json");file.getParentFile().mkdirs();Files.write(file.toPath(),receipt.toString(2).getBytes(StandardCharsets.UTF_8));}
        if(!passed)throw new IllegalStateException("Checkpoint "+action+" failed; see safe receipt");
    }
}
