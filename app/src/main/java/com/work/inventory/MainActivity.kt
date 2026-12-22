package com.work.inventory

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import android.graphics.BitmapFactory
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var pendingJson: String? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null

    // Joins text pieces that sit on the same notebook row, left to right
    private fun rows(t: Text): String {
        val lines = t.textBlocks.flatMap { it.lines }
            .filter { it.boundingBox != null }
            .sortedBy { it.boundingBox!!.centerY() }
        val out = mutableListOf<MutableList<Text.Line>>()
        for (l in lines) {
            val b = l.boundingBox!!
            val last = out.lastOrNull()
            if (last != null && b.centerY() - last[0].boundingBox!!.centerY() < b.height() * 0.6) last.add(l)
            else out.add(mutableListOf(l))
        }
        return out.joinToString("\n") { r ->
            r.sortedBy { it.boundingBox!!.left }.joinToString(" ") { it.text }
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun ocr(b64: String) {
            fun send(s: String) = runOnUiThread {
                web.evaluateJavascript("window.onOcr(" + JSONObject.quote(s) + ")", null)
            }
            try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    .process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { send(rows(it)) }
                    .addOnFailureListener { send("") }
            } catch (e: Exception) {
                send("")
            }
        }

        @JavascriptInterface
        fun bars(top: String, bottom: String, darkIcons: Boolean) {
            runOnUiThread {
                try {
                    window.statusBarColor = Color.parseColor(top)
                    window.navigationBarColor = Color.parseColor(bottom)
                    var f = window.decorView.systemUiVisibility
                    f = if (darkIcons) {
                        f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    } else {
                        f and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                    }
                    window.decorView.systemUiVisibility = f
                    web.setBackgroundColor(Color.parseColor(bottom))
                } catch (e: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun saveBackup(name: String, json: String) {
            pendingJson = json
            runOnUiThread {
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "application/json"
                i.putExtra(Intent.EXTRA_TITLE, name)
                startActivityForResult(i, 101)
            }
        }

        @JavascriptInterface
        fun pickBackup() {
            runOnUiThread {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "*/*"
                startActivityForResult(i, 102)
            }
        }

        @JavascriptInterface
        fun autoBackup(name: String, json: String): String {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "unsupported"
            try {
                val resolver = contentResolver
                val rel = Environment.DIRECTORY_DOWNLOADS + "/InventoryBackup"
                val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                var uri: Uri? = null
                resolver.query(
                    coll,
                    arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                    arrayOf(name, "$rel%"),
                    null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        uri = ContentUris.withAppendedId(coll, c.getLong(0))
                    }
                }
                if (uri == null) {
                    val v = ContentValues()
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    uri = resolver.insert(coll, v)
                }
                val u = uri ?: return "error"
                resolver.openOutputStream(u, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                return "ok"
            } catch (e: Exception) {
                return "error"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(message)
                    .setPositiveButton("Yes") { _, _ -> result.confirm() }
                    .setNegativeButton("No") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = callback
                val i = Intent(Intent.ACTION_GET_CONTENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "image/*"
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                return try {
                    startActivityForResult(Intent.createChooser(i, "Choose photos"), 103)
                    true
                } catch (e: Exception) {
                    fileCb = null
                    false
                }
            }
        }
        web.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri? = data?.data
        if (requestCode == 101) {
            var ok = false
            val json = pendingJson
            if (resultCode == RESULT_OK && uri != null && json != null) {
                try {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    ok = true
                } catch (e: Exception) {
                }
            }
            pendingJson = null
            web.evaluateJavascript("window.onBackupSaved($ok)", null)
        } else if (requestCode == 102) {
            if (resultCode == RESULT_OK && uri != null) {
                var text: String? = null
                try {
                    text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                } catch (e: Exception) {
                }
                val js = if (text != null) "window.onRestoreData(" + JSONObject.quote(text) + ")" else "window.onRestoreData(null)"
                web.evaluateJavascript(js, null)
            }
        } else if (requestCode == 103) {
            val picked = mutableListOf<Uri>()
            val clip = data?.clipData
            if (clip != null) for (n in 0 until clip.itemCount) picked.add(clip.getItemAt(n).uri)
            else uri?.let { picked.add(it) }
            fileCb?.onReceiveValue(if (resultCode == RESULT_OK && picked.isNotEmpty()) picked.toTypedArray() else null)
            fileCb = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
