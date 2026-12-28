package com.retainpdf.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebMessage
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val MATH_ROOT = "$ORIGIN/math/"
private val fontFile = Regex("fonts/KaTeX_[A-Za-z-]+\\.woff2")

private fun payload(spans: List<MdSpan>, color: Color, style: TextStyle, align: Int, scale: Float): String {
    val css = JSONObject()
        .put("color", "#%06x".format(color.toArgb() and 0xffffff))
        .put("fontSize", (style.fontSize.value * scale).toString() + "px")
        .put("lineHeight", (style.lineHeight.value * scale).toString() + "px")
        .put("fontWeight", style.fontWeight?.weight ?: FontWeight.Normal.weight)
        .put("fontStyle", if (style.fontStyle == FontStyle.Italic) "italic" else "normal")
        .put("textAlign", when (align) { 1 -> "right"; 2 -> "center"; else -> "left" })
    val parts = JSONArray()
    for (span in spans) {
        parts.put(JSONObject().put("text", span.text).put("math", span.math?.takeIf { it.length <= 8192 })
            .put("display", span.display).put("bold", span.bold).put("italic", span.italic)
            .put("code", span.code).put("strike", span.strike)
            .put("link", span.link?.takeIf { it.startsWith("https://") || it.startsWith("http://") }))
    }
    return JSONObject().put("style", css).put("spans", parts).toString()
}

@SuppressLint("SetJavaScriptEnabled")
private class FormulaView(context: Context, val failed: () -> Unit, openLink: (String) -> Unit) : WebView(context) {
    private var loaded = false
    private var released = false
    private var pending: String? = null

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.apply {
            allowContentAccess = false
            allowFileAccess = false
            blockNetworkLoads = true
            javaScriptEnabled = true
        }
        val assets = context.assets
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val path = request.url.toString().removePrefix(MATH_ROOT)
                val mime = when (path) {
                    "index.html" -> "text/html"
                    "katex.min.js", "render.js" -> "application/javascript"
                    "katex.min.css" -> "text/css"
                    else -> if (fontFile.matches(path)) "font/woff2" else return denied()
                }
                return try {
                    WebResourceResponse(mime, null, assets.open("math/$path"))
                } catch (_: IOException) {
                    view.post { if (!released) failed() }
                    denied()
                }
            }

            private fun denied() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.hasGesture() && request.isForMainFrame && request.url.scheme in listOf("http", "https")) {
                    openLink(request.url.toString())
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (released) return
                evaluateJavascript("!!(window.katex && window.renderAnswer)") { ready ->
                    if (!released) {
                        loaded = ready == "true"
                        if (loaded) render() else failed()
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (!released) failed()
                return true
            }
        }
        loadUrl(MATH_ROOT + "index.html")
    }

    fun update(data: String) {
        if (pending == data) return
        pending = data
        render()
    }

    private fun render() {
        val data = pending ?: return
        if (!loaded || released) return
        // 只向本地页面发送数据。回答内容不会进入脚本源码。
        postWebMessage(WebMessage(data), Uri.parse(ORIGIN))
    }

    fun release() {
        released = true
        destroy()
    }
}

@Composable
internal fun MathText(
    spans: List<MdSpan>, color: Color, style: TextStyle, modifier: Modifier, align: Int, onFailure: () -> Unit,
) {
    val uri = LocalUriHandler.current
    val scale = LocalDensity.current.fontScale
    val data = remember(spans, color, style, align, scale) { payload(spans, color, style, align, scale) }
    AndroidView<View>(
        modifier = modifier.fillMaxWidth().heightIn(min = 24.dp),
        factory = { context ->
            try {
                FormulaView(context, onFailure) { runCatching { uri.openUri(it) } }
            } catch (_: Exception) {
                // 系统 WebView 不可用时继续使用原有的 Compose 文本布局。
                View(context).also { it.post { onFailure() } }
            }
        },
        onRelease = { (it as? FormulaView)?.release() },
        update = { (it as? FormulaView)?.update(data) },
    )
}
