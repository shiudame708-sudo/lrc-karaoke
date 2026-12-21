package com.shiudame.lrckaraoke;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * App de LRC: muestra las páginas web del repo (editor.html e index.html) dentro de un WebView.
 * - Sirve los archivos desde assets/web en https://appassets.androidplatform.net/ con las cabeceras
 *   COOP/COEP, para que la IA pueda usar varios núcleos (SharedArrayBuffer).
 * - Abre el selector de archivos del teléfono para la canción, el .lrc, etc.
 * - Guarda archivos (.lrc, .wav) en la carpeta que elijas, con el selector del sistema.
 */
public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String BASE = "https://" + HOST + "/";
    private static final int REQ_ABRIR = 1;
    private static final int REQ_GUARDAR = 2;

    private WebView web;
    private ValueCallback<Uri[]> esperaArchivos;
    private ByteArrayOutputStream porGuardar;
    private String nombreGuardar;
    private String tipoGuardar;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.setStatusBarColor(Color.parseColor("#1a0b1e"));
        w.setNavigationBarColor(Color.parseColor("#1a0b1e"));

        crearWeb();
        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(BASE + "editor.html");
        }
    }

    /** Crea el WebView (también se usa para recuperarse si Android lo cierra por falta de memoria). */
    private void crearWeb() {
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#120814"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setTextZoom(100);

        web.addJavascriptInterface(new Puente(), "AndroidLRC");
        web.setWebViewClient(new Cliente());
        web.setWebChromeClient(new Cromo());
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
        }
        super.onDestroy();
    }

    /* ---------------- archivos de la app (assets/web) ---------------- */

    private static final Map<String, String> TIPOS = new HashMap<String, String>();
    static {
        TIPOS.put("html", "text/html");
        TIPOS.put("js", "text/javascript");
        TIPOS.put("mjs", "text/javascript");
        TIPOS.put("wasm", "application/wasm");
        TIPOS.put("json", "application/json");
        TIPOS.put("webmanifest", "application/manifest+json");
        TIPOS.put("png", "image/png");
        TIPOS.put("jpg", "image/jpeg");
        TIPOS.put("svg", "image/svg+xml");
        TIPOS.put("css", "text/css");
        TIPOS.put("txt", "text/plain");
        TIPOS.put("onnx", "application/octet-stream");
    }

    private class Cliente extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (u == null || !HOST.equals(u.getHost())) {
                return null;
            }
            String ruta = u.getPath();
            if (ruta == null || ruta.equals("/") || ruta.isEmpty()) {
                ruta = "/editor.html";
            }
            ruta = ruta.substring(1);
            if (ruta.contains("..")) {
                return vacio(404);
            }
            String ext = ruta.lastIndexOf('.') >= 0 ? ruta.substring(ruta.lastIndexOf('.') + 1).toLowerCase() : "";
            String tipo = TIPOS.containsKey(ext) ? TIPOS.get(ext) : "application/octet-stream";
            try {
                InputStream in = getAssets().open("web/" + ruta);
                WebResourceResponse r = new WebResourceResponse(tipo, tipo.startsWith("text/") || tipo.contains("json") ? "utf-8" : null, in);
                Map<String, String> h = new HashMap<String, String>();
                h.put("Cross-Origin-Opener-Policy", "same-origin");
                h.put("Cross-Origin-Embedder-Policy", "credentialless");
                h.put("Cross-Origin-Resource-Policy", "same-origin");
                h.put("Cache-Control", "no-cache");
                r.setStatusCodeAndReasonPhrase(200, "OK");
                r.setResponseHeaders(h);
                return r;
            } catch (IOException e) {
                return vacio(404);
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
            // Si la página se queda sin memoria (por ejemplo separando la voz), Android la cierra.
            // En vez de cerrar toda la app, se vuelve a abrir la misma página.
            String url = view.getUrl();
            if (view == web) {
                web = null;
            }
            try {
                view.destroy();
            } catch (Exception ignored) {
            }
            crearWeb();
            web.loadUrl(url != null && url.contains(HOST) ? url : BASE + "editor.html");
            aviso(detail.didCrash() ? "La página falló y se volvió a abrir." : "Al celular se le acabó la memoria; la página se volvió a abrir.");
            return true;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (u != null && HOST.equals(u.getHost())) {
                return false;
            }
            // enlaces externos (Hugging Face, GitHub…) se abren en el navegador
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, u));
            } catch (ActivityNotFoundException e) {
                aviso("No hay un navegador para abrir el enlace.");
            }
            return true;
        }
    }

    private WebResourceResponse vacio(int codigo) {
        WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
        r.setStatusCodeAndReasonPhrase(codigo, codigo == 404 ? "Not Found" : "Error");
        return r;
    }

    /* ---------------- elegir archivos (<input type="file">) ---------------- */

    private class Cromo extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (esperaArchivos != null) {
                esperaArchivos.onReceiveValue(null);
            }
            esperaArchivos = callback;
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            String[] tipos = tiposDe(params.getAcceptTypes());
            if (tipos.length == 1) {
                i.setType(tipos[0]);
            } else {
                i.setType("*/*");
                if (tipos.length > 1) {
                    i.putExtra(Intent.EXTRA_MIME_TYPES, tipos);
                }
            }
            try {
                startActivityForResult(Intent.createChooser(i, "Elegir archivo"), REQ_ABRIR);
            } catch (ActivityNotFoundException e) {
                esperaArchivos = null;
                aviso("No encontré una app para elegir archivos.");
                return false;
            }
            return true;
        }
    }

    /** Pasa lo que pide la página (audio/*, .lrc, .onnx…) a tipos que entiende Android. */
    private static String[] tiposDe(String[] accept) {
        List<String> mimes = new ArrayList<String>();
        boolean otros = false;
        if (accept != null) {
            for (String a : accept) {
                for (String p : a.split(",")) {
                    p = p.trim().toLowerCase();
                    if (p.isEmpty()) continue;
                    if (p.contains("/")) {
                        if (!mimes.contains(p)) mimes.add(p);
                    } else if (p.equals(".mp3") || p.equals(".m4a") || p.equals(".wav") || p.equals(".ogg") || p.equals(".flac")) {
                        if (!mimes.contains("audio/*")) mimes.add("audio/*");
                    } else {
                        otros = true; // .lrc, .txt, .onnx, .json: el sistema no siempre los reconoce, mejor mostrar todo
                    }
                }
            }
        }
        if (otros || mimes.isEmpty() || mimes.contains("text/plain")) {
            return new String[]{"*/*"};
        }
        return mimes.toArray(new String[0]);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_ABRIR) {
            if (esperaArchivos == null) return;
            Uri[] r = null;
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    r = new Uri[n];
                    for (int k = 0; k < n; k++) r[k] = data.getClipData().getItemAt(k).getUri();
                } else if (data.getData() != null) {
                    r = new Uri[]{data.getData()};
                }
            }
            esperaArchivos.onReceiveValue(r);
            esperaArchivos = null;
        } else if (req == REQ_GUARDAR) {
            boolean ok = false;
            if (res == RESULT_OK && data != null && data.getData() != null && porGuardar != null) {
                try {
                    OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt");
                    if (out != null) {
                        porGuardar.writeTo(out);
                        out.close();
                        ok = true;
                    }
                } catch (Exception e) {
                    aviso("No pude guardar: " + e.getMessage());
                }
            }
            String nombre = nombreGuardar == null ? "" : nombreGuardar;
            porGuardar = null;
            web.evaluateJavascript("window.__androidSaved&&window.__androidSaved(" + ok + "," + jsTexto(nombre) + ")", null);
        }
    }

    private static String jsTexto(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 32 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    private void aviso(final String t) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, t, Toast.LENGTH_LONG).show();
            }
        });
    }

    /* ---------------- guardar archivos desde la página ---------------- */

    private class Puente {
        @JavascriptInterface
        public void saveBegin(String nombre, String tipo) {
            porGuardar = new ByteArrayOutputStream();
            nombreGuardar = nombre;
            tipoGuardar = (tipo == null || tipo.isEmpty()) ? "application/octet-stream" : tipo;
        }

        @JavascriptInterface
        public void saveChunk(String b64) {
            if (porGuardar == null) return;
            byte[] d = Base64.decode(b64, Base64.DEFAULT);
            porGuardar.write(d, 0, d.length);
        }

        @JavascriptInterface
        public void saveEnd() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    String t = tipoGuardar;
                    // .lrc no tiene tipo propio: así el sistema no le cambia la extensión
                    if (nombreGuardar != null && nombreGuardar.toLowerCase().endsWith(".lrc")) t = "application/octet-stream";
                    i.setType(t);
                    i.putExtra(Intent.EXTRA_TITLE, nombreGuardar);
                    try {
                        startActivityForResult(i, REQ_GUARDAR);
                    } catch (ActivityNotFoundException e) {
                        aviso("No encontré cómo guardar archivos en este teléfono.");
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean isApp() {
            return true;
        }
    }
}
