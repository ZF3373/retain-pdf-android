package com.retainpdf.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkStroke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

internal data class PendingPhoto(val bytes: ByteArray, val ratio: Float) {
    fun place(seq: Int, at: Offset, size: IntSize): InkStroke {
        val pageRatio = size.width.toFloat() / size.height
        val w = minOf(0.34f, 0.45f * ratio / pageRatio)
        val h = w * pageRatio / ratio
        val x = (at.x / size.width - w / 2f).coerceIn(0f, 1f - w)
        val y = (at.y / size.height - h / 2f).coerceIn(0f, 1f - h)
        return InkStroke(seq, 0, 0f, listOf(InkPoint(x, y), InkPoint(x + w, y + h)), bytes)
    }
}

internal class InkMedia(
    val camera: () -> Unit,
    val picture: () -> Unit,
    val record: (InkPage?) -> Unit,
    val audio: InkAudio,
)

private suspend fun preparePhoto(context: Context, source: Any): PendingPhoto {
    val request = ImageRequest.Builder(context).data(source).size(1200, 1200).allowHardware(false)
        .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
    val bitmap = checkNotNull(context.imageLoader.execute(request).drawable).toBitmap()
    val data = ByteArrayOutputStream()
    for (quality in listOf(88, 72, 55)) {
        data.reset()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, data))
        if (data.size() <= 900_000) break
    }
    require(data.size() in 1..900_000)
    return PendingPhoto(data.toByteArray(), bitmap.width.toFloat() / bitmap.height)
}

@Composable
internal fun rememberInkMedia(vm: AppViewModel, ink: ReaderInk): InkMedia {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val audio = remember(ink) { InkAudio(vm, context) }
    var requested by remember { mutableStateOf<InkPage?>(null) }
    var cameraFile by remember { mutableStateOf<File?>(null) }

    fun load(source: Any) {
        scope.launch {
            try {
                val photo = withContext(Dispatchers.IO) { preparePhoto(context, source) }
                if (ink.enabled) {
                    ink.tools.panel = null
                    ink.selection = null
                    ink.photo = photo
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.toast("图片无法读取，请换一张图片")
            } finally {
                if (source is File) source.delete()
            }
        }
    }

    val picture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) load(uri)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        cameraFile?.let { if (ok) load(it) else it.delete() }
        cameraFile = null
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && ink.enabled) requested?.let(audio::start) else vm.toast("录音需要麦克风权限")
        requested = null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { audio.close() }
    DisposableEffect(audio) {
        onDispose {
            audio.close()
            cameraFile?.delete()
        }
    }

    return InkMedia(camera = {
        try {
            val dir = File(context.cacheDir, "ink-camera").apply { mkdirs() }
            val file = File.createTempFile("ink-", ".jpg", dir)
            cameraFile = file
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.ink.camera", file))
        } catch (_: Exception) {
            cameraFile?.delete()
            cameraFile = null
            vm.toast("无法打开相机，可从右侧插入图片")
        }
    }, picture = {
        try {
            picture.launch("image/*")
        } catch (_: Exception) {
            vm.toast("无法打开图片选择器")
        }
    }, record = { page ->
        ink.tools.panel = null
        when {
            page == null -> vm.toast("请等待页面加载")
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                audio.start(page)
            else -> {
                requested = page
                mic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }, audio = audio)
}
