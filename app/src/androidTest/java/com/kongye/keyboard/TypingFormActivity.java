package com.kongye.keyboard;

/** Ordinary multiline field for synthetic keyboard-only QA; no saved state. */
public final class TypingFormActivity extends android.app.Activity {
    private final org.json.JSONArray connectionTrace=new org.json.JSONArray();
    private int connectionNumber=0;
    private void traceConnection(String event,android.widget.EditText field,int connection) {
        if(!getIntent().getBooleanExtra("trace_connections",false))return;
        try {connectionTrace.put(new org.json.JSONObject().put("at",android.os.SystemClock.uptimeMillis())
            .put("nano",android.os.SystemClock.elapsedRealtimeNanos()).put("event",event).put("field",field.getId()).put("connection",connection)
            .put("selectionStart",field.getSelectionStart()).put("selectionEnd",field.getSelectionEnd())
            .put("composingStart",android.view.inputmethod.BaseInputConnection.getComposingSpanStart(field.getText()))
            .put("composingEnd",android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(field.getText()))
            .put("text",field.getText().toString()));}catch(org.json.JSONException e){throw new IllegalStateException(e);}
    }
    private void dumpConnectionTrace() {
        if(!getIntent().getBooleanExtra("trace_connections",false))return;
        try {String name=getIntent().getStringExtra("trace_name");
            if(!java.util.Arrays.asList("request-focus","touch-focus","restart").contains(name))name="latest";
            java.io.File file=new java.io.File(getExternalFilesDir(null),"composition-lifecycle-host-"+name+".json");
            org.json.JSONObject report=new org.json.JSONObject().put("runToken",getIntent().getStringExtra("trace_token")).put("complete",true).put("events",connectionTrace);
            java.nio.file.Files.write(file.toPath(),report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }catch(java.io.IOException|org.json.JSONException e){throw new IllegalStateException(e);}
    }
    private android.widget.EditText tracedField() {
        return new android.widget.EditText(this) {
            @Override public android.view.inputmethod.InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo info) {
                android.view.inputmethod.InputConnection target=super.onCreateInputConnection(info);
                if(target==null||!getIntent().getBooleanExtra("trace_connections",false))return target;
                final android.widget.EditText owner=this;final int number=++connectionNumber;
                traceConnection("create",owner,number);
                return new android.view.inputmethod.InputConnectionWrapper(target,false) {
                    @Override public boolean finishComposingText(){traceConnection("finish-before",owner,number);boolean ok=super.finishComposingText();traceConnection("finish-after",owner,number);return ok;}
                    @Override public void closeConnection(){traceConnection("close-before",owner,number);super.closeConnection();traceConnection("close-after",owner,number);}
                    @Override public android.view.inputmethod.ExtractedText getExtractedText(android.view.inputmethod.ExtractedTextRequest r,int flags){traceConnection("extract",owner,number);return super.getExtractedText(r,flags);}
                };
            }
        };
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if(focused && getIntent().getBooleanExtra("rotation_reopen",false)) {
            android.view.View field=findViewById(300);
            if(field!=null) {
                field.requestFocus();
                field.post(() -> ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                        .showSoftInput(field,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));
            }
        }
    }
    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        android.content.Intent merged = new android.content.Intent(getIntent());
        if(intent.getExtras()!=null)merged.putExtras(intent.getExtras());
        setIntent(merged);
        String command=intent.getStringExtra("fixture_command");
        if("dump-trace".equals(command)){dumpConnectionTrace();return;}
        if(command!=null) {
            android.view.View editor=findViewById("second".equals(command) ? 301 : 300);
            if(editor!=null) {
                if("second".equals(command)&&intent.getBooleanExtra("seed_second",false)) {
                    android.widget.EditText second=(android.widget.EditText)editor;
                    second.setText("乙框保留");second.setSelection(second.length());
                }
                android.widget.EditText field=(android.widget.EditText)editor;
                if("rewrite-restart".equals(command)){field.setText("新甲乙丙");field.setSelection(4);}
                if("move-restart".equals(command))field.setSelection(1,1);
                if("options-restart".equals(command))field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
                if("password-restart".equals(command))field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                if("normal-restart".equals(command))field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
                if("recreate".equals(command)) {
                    android.view.ViewGroup parent=(android.view.ViewGroup)field.getParent();int at=parent.indexOfChild(field);
                    android.widget.EditText replacement=tracedField();replacement.setId(300);replacement.setContentDescription("独立输入测试框");replacement.setInputType(field.getInputType());replacement.setImeOptions(field.getImeOptions());replacement.setText("甲乙丙丁");replacement.setSelection(4);replacement.setSaveEnabled(false);
                    replacement.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
                    android.view.ViewGroup.LayoutParams params=field.getLayoutParams();parent.removeView(field);parent.addView(replacement,at,params);editor=replacement;
                }
                editor.requestFocus();
                android.view.inputmethod.InputMethodManager imm=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
                if(command.endsWith("restart"))imm.restartInput(editor);
                imm.showSoftInput(editor,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        }
        if(intent.hasExtra("landscape"))setRequestedOrientation(intent.getBooleanExtra("landscape",false)
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }
    @Override public void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        if(getIntent().hasExtra("landscape"))setRequestedOrientation(getIntent().getBooleanExtra("landscape",false)
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(1); root.setPadding(30, 70, 30, 20);
        android.widget.TextView title = new android.widget.TextView(this);
        title.setText("空叶键盘 · 独立输入测试"); title.setTextSize(22); root.addView(title);
        android.widget.EditText field = new android.widget.EditText(this) {
            @Override public android.view.inputmethod.InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo info) {
                android.view.inputmethod.InputConnection connection=super.onCreateInputConnection(info);
                if(connection==null||(!getIntent().getBooleanExtra("reject_composition",false)&&!getIntent().getBooleanExtra("reject_clear",false)&&!getIntent().getBooleanExtra("reject_surrounding",false)))return connection;
                return new android.view.inputmethod.InputConnectionWrapper(connection,false) {
                    @Override public android.view.inputmethod.SurroundingText getSurroundingText(int before,int after,int flags) {
                        return getIntent().getBooleanExtra("reject_surrounding",false)?null:super.getSurroundingText(before,after,flags);
                    }
                    @Override public boolean setComposingText(CharSequence text,int cursor) {
                        // Synthetic host rejects preview insertion but accepts cleanup.
                        if(getIntent().getBooleanExtra("reject_clear",false))return text.length()!=0&&super.setComposingText(text,cursor);
                        if(getIntent().getBooleanExtra("reject_composition",false))return text.length()==0&&super.setComposingText(text,cursor);
                        return super.setComposingText(text,cursor);
                    }
                };
            }
        };
        if(getIntent().getBooleanExtra("trace_connections",false))field=tracedField();
        field.setId(300); field.setHint("只使用虚构测试内容"); field.setContentDescription("独立输入测试框");
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(getIntent().getBooleanExtra("learning",false) ? 0 : android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setGravity(android.view.Gravity.TOP); field.setTextSize(22); field.setSaveEnabled(false);
        field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        if (getIntent().getBooleanExtra("bottom", false)) {
            // Modern edge-to-edge activities receive IME insets instead of an automatic resize.
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                boolean probe = getIntent().getBooleanExtra("viewport_probe", false);
                int[] visibility = {0, 0};
                root.setOnApplyWindowInsetsListener((view, insets) -> {
                    int bottom = Math.max(insets.getInsets(android.view.WindowInsets.Type.ime()).bottom,
                            insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom);
                    view.setPadding(30, 70, 30, 20 + bottom);
                    if (probe) {
                        int ime = android.view.WindowInsets.Type.ime();
                        boolean shown = insets.isVisible(ime);
                        if (!shown && visibility[0] == 1) visibility[1]++;
                        visibility[0] = shown ? 1 : 0;
                        title.setContentDescription("viewport/" + visibility[0] + "/" + visibility[1]
                                + "/" + insets.getInsets(ime).bottom + "/"
                                + insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom);
                    }
                    return insets;
                });
            }
            root.addView(new android.view.View(this), new android.widget.LinearLayout.LayoutParams(-1, 0, 1));
            root.addView(field, new android.widget.LinearLayout.LayoutParams(-1, 180));
        } else root.addView(field, new android.widget.LinearLayout.LayoutParams(-1, 600));
        if(getIntent().getBooleanExtra("two_fields",false)) {
            android.widget.EditText second=tracedField();
            second.setId(301);second.setContentDescription("第二独立输入测试框");
            second.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            second.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            second.setText("乙框保留");second.setSelection(second.length());second.setSaveEnabled(false);
            second.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
            root.addView(second,new android.widget.LinearLayout.LayoutParams(-1,150));
        }
        setContentView(root);
        if (getIntent().getBooleanExtra("show_keyboard", false)) {
            final android.widget.EditText initialField=field;
            initialField.requestFocus();
            initialField.postDelayed(() -> ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(initialField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT), getIntent().getIntExtra("keyboard_delay_ms",600));
        }
    }
}
