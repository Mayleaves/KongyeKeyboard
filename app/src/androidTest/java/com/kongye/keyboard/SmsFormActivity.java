package com.kongye.keyboard;

/** Synthetic OTP/password form. No autofill provider, saved state or real account. */
public final class SmsFormActivity extends android.app.Activity {
    @Override public void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        android.widget.LinearLayout root=new android.widget.LinearLayout(this);root.setOrientation(1);root.setPadding(30,80,30,20);
        android.widget.TextView title=new android.widget.TextView(this);title.setText("验证码优先级 · 合成测试");root.addView(title);
        android.widget.EditText field=new android.widget.EditText(this);
        field.setInputType(getIntent().getIntExtra("kind",android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD));
        field.setHint("合成登录密码");field.setSaveEnabled(false);field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);root.addView(field,new android.widget.LinearLayout.LayoutParams(-1,180));
        setContentView(root);field.requestFocus();field.postDelayed(()->((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(field,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT),getIntent().getIntExtra("keyboard_delay_ms",600));
    }
}
