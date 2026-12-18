package com.snma.cadviewer;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private static final int WEB_FILE_CHOOSER_REQUEST = 1001;
    private static final int NATIVE_FILE_PICKER_REQUEST = 1002;

    private Uri pendingIntentUri = null;
    private boolean pageLoaded = false;

    private final Object fileLock = new Object();
    private byte[] nativeFileBytes = null;
    private String nativeFileName = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                launchPicker(WEB_FILE_CHOOSER_REQUEST, true);
                return true;
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageLoaded = true;
                if (pendingIntentUri != null) {
                    Uri u = pendingIntentUri;
                    pendingIntentUri = null;
                    loadUriOnBackground(u);
                }
            }
        });

        Intent intent = getIntent();
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            pendingIntentUri = intent.getData();
        }

        webView.loadUrl("file:///android_asset/www/index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            if (pageLoaded) {
                loadUriOnBackground(intent.getData());
            } else {
                pendingIntentUri = intent.getData();
            }
        }
    }

    private static final String[] CAD_MIME_TYPES = new String[] {
        "application/octet-stream",
        "application/acad",
        "application/x-acad",
        "application/autocad_dwg",
        "image/vnd.dwg",
        "image/x-dwg",
        "application/dxf",
        "image/vnd.dxf",
        "application/step",
        "application/stp",
        "model/step",
        "model/iges",
        "application/iges",
        "model/stl",
        "application/sla",
        "application/vnd.ms-pki.stl",
        "model/vnd.collada+xml",
        "model/gltf-binary",
        "model/gltf+json",
        "application/xml",
        "text/xml",
        "application/json",
        "text/plain"
    };

    private void launchPicker(int requestCode, boolean filterCadOnly) {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            if (filterCadOnly) {
                intent.putExtra(Intent.EXTRA_MIME_TYPES, CAD_MIME_TYPES);
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                fallback.setType("*/*");
                if (filterCadOnly) {
                    fallback.putExtra(Intent.EXTRA_MIME_TYPES, CAD_MIME_TYPES);
                }
                fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(Intent.createChooser(fallback, "Chọn bản vẽ CAD (DWG/DXF/STEP/STL/DAE/GLB)"), requestCode);
            } catch (Exception ex) {
                notifyJsError("Không mở được bộ chọn file: " + ex.getMessage());
            }
        }
    }

    private void loadUriOnBackground(final Uri uri) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript("if(typeof window.__onNativeFileLoading==='function') window.__onNativeFileLoading();", null);
            }
        });
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String name = getFileName(uri);
                    InputStream is = getContentResolver().openInputStream(uri);
                    if (is == null) {
                        notifyJsError("Không đọc được luồng dữ liệu của tệp.");
                        return;
                    }
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[16384];
                    int nRead;
                    while ((nRead = is.read(chunk, 0, chunk.length)) != -1) {
                        buffer.write(chunk, 0, nRead);
                    }
                    is.close();
                    byte[] bytes = buffer.toByteArray();
                    synchronized (fileLock) {
                        nativeFileBytes = bytes;
                        nativeFileName = name;
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            webView.evaluateJavascript("if(typeof window.__onNativeFileReady==='function') window.__onNativeFileReady();", null);
                        }
                    });
                } catch (Exception e) {
                    notifyJsError("Lỗi đọc file: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                }
            }
        }).start();
    }

    private void notifyJsError(final String msg) {
        final String safe = msg.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ");
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript("if(typeof window.__onNativeFileError==='function') window.__onNativeFileError('" + safe + "');", null);
            }
        });
    }

    private String getFileName(Uri uri) {
        String result = "drawing.step";
        try {
            if ("content".equals(uri.getScheme())) {
                try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0) {
                            String dn = cursor.getString(idx);
                            if (dn != null && !dn.trim().isEmpty()) result = dn.trim();
                        }
                    }
                }
            } else if (uri.getPath() != null) {
                int cut = uri.getPath().lastIndexOf('/');
                if (cut != -1) result = uri.getPath().substring(cut + 1);
            }
        } catch (Exception ignored) {}
        return result;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == NATIVE_FILE_PICKER_REQUEST) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                loadUriOnBackground(data.getData());
            }
            return;
        }
        if (requestCode == WEB_FILE_CHOOSER_REQUEST && filePathCallback != null) {
            Uri uri = (resultCode == Activity.RESULT_OK && data != null) ? data.getData() : null;
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
            if (uri != null) {
                loadUriOnBackground(uri);
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void openFilePicker() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    launchPicker(NATIVE_FILE_PICKER_REQUEST, true);
                }
            });
        }

        @JavascriptInterface
        public void openFilePickerAll() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    launchPicker(NATIVE_FILE_PICKER_REQUEST, false);
                }
            });
        }

        @JavascriptInterface
        public String getFileName() {
            synchronized (fileLock) {
                return nativeFileName != null ? nativeFileName : "";
            }
        }

        @JavascriptInterface
        public int getFileSize() {
            synchronized (fileLock) {
                return nativeFileBytes != null ? nativeFileBytes.length : 0;
            }
        }

        @JavascriptInterface
        public String readChunkBase64(int offset, int length) {
            synchronized (fileLock) {
                if (nativeFileBytes == null || offset < 0 || offset >= nativeFileBytes.length) return "";
                int len = Math.min(length, nativeFileBytes.length - offset);
                return Base64.encodeToString(nativeFileBytes, offset, len, Base64.NO_WRAP);
            }
        }

        @JavascriptInterface
        public void clearFile() {
            synchronized (fileLock) {
                nativeFileBytes = null;
                nativeFileName = null;
            }
        }
    }
}
