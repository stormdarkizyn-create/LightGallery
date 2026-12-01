package com.galeria.app;

import android.content.Intent;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(GalleryMediaPlugin.class);
        super.onCreate(savedInstanceState);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                final OnBackPressedCallback self = this;
                getBridge().getWebView().evaluateJavascript(
                    "(function(){ return (typeof window.galeriaBack === 'function') ? window.galeriaBack() : false; })()",
                    value -> {
                        if ("true".equals(value)) return;
                        self.setEnabled(false);
                        getOnBackPressedDispatcher().onBackPressed();
                        self.setEnabled(true);
                    });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == GalleryMediaPlugin.REQ_DELETE) {
            final boolean ok = resultCode == RESULT_OK;
            getBridge().getWebView().evaluateJavascript(
                "window.galeriaDeleteResult && window.galeriaDeleteResult(" + ok + ")", null);
        }
    }
}
