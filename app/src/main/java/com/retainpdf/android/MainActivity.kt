package com.retainpdf.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.retainpdf.android.ui.AppViewModel
import com.retainpdf.android.ui.MainScreen
import com.retainpdf.android.ui.RetainTheme
import com.retainpdf.android.ui.SkinState

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
        SkinState.load(applicationContext)
        setContent {
            RetainTheme {
                MainScreen(viewModel)
            }
        }
    }
}
