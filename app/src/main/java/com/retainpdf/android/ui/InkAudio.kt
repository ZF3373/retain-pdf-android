package com.retainpdf.android.ui

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.retainpdf.android.data.InkClip
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkRecordings
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class InkAudio(private val vm: AppViewModel, private val context: Context) {
    private class Session(val page: InkPage, val file: File, val recorder: MediaRecorder, val start: Long)
    private var session by mutableStateOf<Session?>(null)
    val recording get() = session != null
    val elapsed get() = session?.let { SystemClock.elapsedRealtime() - it.start } ?: 0L
    var version by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf<Long?>(null)
        private set
    private var player: MediaPlayer? = null
    private var loading: Job? = null

    @Suppress("DEPRECATION")
    fun start(page: InkPage) {
        if (recording) return
        stopPlayback()
        var file: File? = null
        var recorder: MediaRecorder? = null
        try {
            file = File.createTempFile("ink-", ".m4a", context.cacheDir)
            recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(64000)
                setOutputFile(file)
                prepare()
                start()
            }
            session = Session(page, file, recorder, SystemClock.elapsedRealtime())
        } catch (_: Exception) {
            recorder?.release()
            file?.delete()
            vm.toast("麦克风不可用")
        }
    }

    fun finish() {
        val current = session ?: return
        val duration = elapsed
        session = null
        try {
            current.recorder.stop()
        } catch (_: RuntimeException) {
            current.file.delete()
            vm.toast("录音过短或中断，未能保存")
            return
        } finally {
            current.recorder.release()
        }
        vm.viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    current.file.inputStream().use { input ->
                        vm.db.use { InkRecordings(it).save(current.page, duration, input) }
                    }
                }
                version++
                vm.toast("录音已保存到${current.page.pane.label}第 ${current.page.index + 1} 页")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.toast("录音保存失败")
            } finally {
                current.file.delete()
            }
        }
    }

    suspend fun list(page: InkPage): List<InkClip>? = try {
        withContext(Dispatchers.IO) { vm.db.use { InkRecordings(it).list(page) } }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        vm.toast("本页录音读取失败")
        null
    }

    fun delete(clip: InkClip) {
        if (playing == clip.id) stopPlayback()
        vm.viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { vm.db.use { InkRecordings(it).delete(clip.id) } }
                version++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.toast("录音删除失败")
            }
        }
    }

    fun toggle(clip: InkClip) {
        val stop = playing == clip.id
        stopPlayback()
        if (stop || recording) return
        playing = clip.id
        loading = vm.viewModelScope.launch {
            var tmp: File? = null
            try {
                withContext(Dispatchers.IO) {
                    val file = File.createTempFile("play-", ".m4a", context.cacheDir)
                    tmp = file
                    file.outputStream().use { out -> vm.db.use { InkRecordings(it).writeTo(clip.id, out) } }
                }
                val next = MediaPlayer()
                player = next
                next.setDataSource(checkNotNull(tmp).absolutePath)
                next.setOnPreparedListener { if (player === it) it.start() }
                next.setOnCompletionListener { if (player === it) stopPlayback() }
                next.setOnErrorListener { mp, _, _ ->
                    if (player === mp) stopPlayback()
                    vm.toast("录音播放失败")
                    true
                }
                next.prepareAsync()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                stopPlayback()
                vm.toast("录音播放失败")
            } finally {
                tmp?.delete()
            }
        }
    }

    fun stopPlayback() {
        loading?.cancel()
        player?.release()
        player = null
        playing = null
    }

    fun close() {
        finish()
        stopPlayback()
    }
}

private fun timeLabel(ms: Long) = String.format(Locale.ROOT, "%02d:%02d", ms / 60000, ms / 1000 % 60)

@Composable
internal fun RecordingTime(audio: InkAudio) {
    var time by remember { mutableLongStateOf(0L) }
    LaunchedEffect(audio) {
        while (isActive) {
            time = audio.elapsed
            delay(500)
        }
    }
    Text(timeLabel(time), fontSize = 13.sp, color = InkText)
}

@Composable
internal fun AudioPanel(audio: InkAudio, page: InkPage?) {
    var clips by remember(page) { mutableStateOf<List<InkClip>?>(null) }
    var deleting by remember(page) { mutableStateOf<Long?>(null) }
    val date = remember { SimpleDateFormat("MM-dd HH:mm", Locale.ROOT) }
    LaunchedEffect(page, audio.version) {
        if (page != null) clips = audio.list(page)
    }
    DisposableEffect(page) { onDispose { audio.stopPlayback() } }
    if (page != null) Text("${page.pane.label} · 第 ${page.index + 1} 页", fontSize = 13.sp, color = InkMuted)
    if (audio.recording) {
        Text("停止录音并保存", Modifier.clickable { audio.finish() }.padding(vertical = 12.dp), color = InkBlue)
    } else if (clips?.isEmpty() == true) {
        Text("点顶部麦克风开始录音", Modifier.padding(vertical = 16.dp), fontSize = 14.sp, color = InkMuted)
    } else {
        for (clip in clips.orEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(date.format(Date(clip.created)) + "  " + timeLabel(clip.duration), Modifier.weight(1f),
                    fontSize = 12.sp, color = InkText)
                Text(if (audio.playing == clip.id) "停止" else "播放",
                    Modifier.clickable { audio.toggle(clip) }.padding(8.dp), color = InkBlue, fontSize = 13.sp)
                if (deleting == clip.id) {
                    Text("确认删除", Modifier.clickable { audio.delete(clip); deleting = null }.padding(4.dp),
                        color = InkText, fontSize = 12.sp)
                } else InkIcon(RetainIcons.Trash, "删除录音", iconSize = 18.dp) { deleting = clip.id }
            }
        }
    }
}
