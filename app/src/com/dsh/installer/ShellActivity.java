package com.dsh.installer;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 控制台：直接在 adbd 的 shell 会话里跑命令，用来观察/手工修正安装策略。 */
public class ShellActivity extends Activity {

    private TextView out;
    private EditText input;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("ADB 控制台");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        ScrollView sv = new ScrollView(this);
        out = new TextView(this);
        out.setTextSize(12);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextIsSelectable(true);
        out.setMovementMethod(new ScrollingMovementMethod());
        sv.addView(out);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("pm list packages | grep xxx");
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        bar.addView(input, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button run = new Button(this);
        run.setText("运行");
        run.setAllCaps(false);
        run.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exec(input.getText().toString()); }
        });
        bar.addView(run);
        root.addView(bar);

        setContentView(root);
        echo("$ adb shell (127.0.0.1:" + Shim.lastPort + ")\n");
    }

    private void exec(final String cmd) {
        if (cmd == null || cmd.trim().length() == 0) return;
        echo("\n$ " + cmd);
        new Thread(new Runnable() {
            public void run() {
                String r;
                try {
                    if (!Shim.ensureConnected()) r = "adbd 未连接";
                    else r = Shim.adb.shell(cmd);
                } catch (Throwable t) {
                    r = t.getClass().getSimpleName() + ": " + t.getMessage();
                }
                final String res = r;
                runOnUiThread(new Runnable() {
                    public void run() { echo(res.trim()); }
                });
            }
        }).start();
    }

    private void echo(final String s) {
        runOnUiThread(new Runnable() {
            public void run() {
                out.append(s + "\n");
            }
        });
    }
}
