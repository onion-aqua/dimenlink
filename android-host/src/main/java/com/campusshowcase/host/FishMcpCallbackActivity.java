package com.campusshowcase.host;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

public final class FishMcpCallbackActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        var callback = getIntent().getData();
        var context = getApplicationContext();
        new Thread(() -> {
            int message;
            try {
                FishMcpOAuth.complete(context, callback);
                message = R.string.shell_fish_mcp_connected;
            } catch (Exception failure) {
                message = failure instanceof B6Client.Failure error && "fish_mcp_access_denied".equals(error.code)
                        ? R.string.shell_fish_mcp_cancelled : R.string.shell_fish_mcp_auth_failed;
            }
            int feedback = message;
            runOnUiThread(() -> {
                Toast.makeText(context, feedback, Toast.LENGTH_LONG).show();
                startActivity(new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            });
        }, "fish-mcp-callback").start();
    }
}
