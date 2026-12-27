package com.retainpdf.android

import android.os.Bundle
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.retainpdf.android.ui.AppViewModel
import com.retainpdf.android.ui.MainScreen
import com.retainpdf.android.ui.RetainTheme
import com.retainpdf.android.ui.SkinState

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
            SkinState.load(applicationContext)
            val vm = viewModel
            setContent {
                RetainTheme {
                    MainScreen(vm)
                }
            }
            handlePdfIntent(intent)
        } catch (e: Exception) {
            val trace = java.io.StringWriter().also { e.printStackTrace(java.io.PrintWriter(it)) }.toString()
            android.util.Log.e("RetainPDF", "startup failed", e)
            setContent {
                RetainTheme {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    ) {
                        Text("启动失败", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "数据库升级或初始化出错。请把下方错误信息发给开发者;数据仍在应用私有目录,修复后升级安装即可恢复。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(trace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePdfIntent(intent)
    }

    private fun handlePdfIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        if (intent.type != null && intent.type != "application/pdf" && intent.type != "application/octet-stream") return
        var filename = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "document.pdf"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { filename = it }
            }
        }
        if (!filename.lowercase().endsWith(".pdf")) filename += ".pdf"
        viewModel.importPdf(uri, filename)
    }
}
