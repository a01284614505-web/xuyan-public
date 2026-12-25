package me.rerere.rikkahub.ui.pages.chat.live

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal enum class LivePhase { Idle, Connecting, Connected, Closing, Ended, Error }
internal data class LiveCallState(
    val phase: LivePhase = LivePhase.Idle,
    val muted: Boolean = false,
    val callerCaption: String = "",
    val assistantCaption: String = "",
    val elapsedSeconds: Long = 0,
    val finalUsageSeconds: Double? = null,
    val notice: String? = null,
) {
    val busy: Boolean get() = phase == LivePhase.Connecting || phase == LivePhase.Connected || phase == LivePhase.Closing
}

internal class LiveCallController(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val context = context.applicationContext
    private val stateMutable = MutableStateFlow(LiveCallState())
    val state = stateMutable.asStateFlow()
    private val muted = AtomicBoolean(false)
    private val ending = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val commandLock = Any()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var incoming: Channel<LiveEvent>? = null
    @Volatile private var audioOutput: Channel<ByteArray>? = null
    private var job: Job? = null
    private var closeWatchdog: Job? = null

    fun start(endpoint: String, token: String) {
        if (job?.isCompleted == false) return
        val target = LiveProtocol.relayEndpoint(endpoint)
        val authorization = LiveProtocol.relayToken(token)
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            "请先允许麦克风权限"
        }
        muted.set(false)
        ending.set(false)
        active.set(false)
        started.set(false)
        stateMutable.value = LiveCallState(phase = LivePhase.Connecting)
        job = scope.launch {
            try {
                runCall(target, authorization)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Never print vendor exceptions, URLs, Authorization headers, transcripts or audio.
                val notice = if (started.get()) "通话中断，最终使用量未确认。请检查中继或网络，再手动拨号。"
                    else "无法建立 GPT-Live 通话。请检查中继地址、访问令牌及 API 权限。"
                stateMutable.update { it.copy(phase = LivePhase.Error, notice = notice) }
            } finally {
                active.set(false)
                ending.set(true)
                closeWatchdog?.cancel()
                closeWatchdog = null
                socket?.cancel()
                socket = null
                incoming?.cancel()
                incoming = null
                audioOutput?.cancel()
                audioOutput = null
            }
        }
    }

    fun setMuted(value: Boolean) {
        synchronized(commandLock) {
            if (!active.get() || ending.get()) return
            // Immediately stop forwarding. Capture is stopped by the audio worker.
            if (value) muted.set(true)
            val sent = socket?.send(LiveProtocol.mute(value)) == true
            if (!sent) {
                failTransport()
                return
            }
            if (!value) muted.set(false)
            stateMutable.update { it.copy(muted = value) }
        }
    }

    fun hangup() {
        synchronized(commandLock) {
            if (!state.value.busy || !ending.compareAndSet(false, true)) return
            active.set(false) // Mic and playback workers exit before network finalization.
            audioOutput?.cancel()
            stateMutable.update { it.copy(phase = LivePhase.Closing, muted = true) }
            if (!started.get() || socket?.send(LiveProtocol.close()) != true) {
                socket?.cancel()
                incoming?.close()
                job?.cancel()
                stateMutable.update { it.copy(phase = LivePhase.Ended, notice = "连接已取消，最终使用量未确认") }
                return
            }
            // No reconnect and no new audio; allow only the server's terminal event.
            closeWatchdog = scope.launch {
                delay(10_000)
                incoming?.close(IllegalStateException("No session.closed"))
                socket?.cancel()
            }
        }
    }

    /** Lifecycle disposal is an immediate safety cutoff, not a background call. */
    fun abort() {
        synchronized(commandLock) {
            ending.set(true)
            active.set(false)
            audioOutput?.cancel()
            if (started.get()) socket?.send(LiveProtocol.close())
            // The relay propagates disconnects to the charged upstream session.
            socket?.cancel()
        }
        closeWatchdog?.cancel()
        job?.cancel()
        if (state.value.busy) stateMutable.update {
            it.copy(phase = LivePhase.Ended, muted = true, notice = "通话已结束，最终使用量未确认")
        }
    }

    private fun failTransport() {
        active.set(false)
        audioOutput?.cancel()
        ending.set(true)
        incoming?.close(IllegalStateException("Live transport unavailable"))
        socket?.cancel()
    }

    private suspend fun runCall(endpoint: String, token: String) = coroutineScope {
        val events = Channel<LiveEvent>(32)
        incoming = events
        val client = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).pingInterval(10, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS).build()
        try {
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (ending.get() || !webSocket.send(LiveProtocol.start())) webSocket.cancel()
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val event = LiveProtocol.parse(text)
                        if (event == LiveEvent.Other) return
                        if (ending.get() && event !is LiveEvent.Closed && event != LiveEvent.Error) return
                        if (!events.trySend(event).isSuccess) failTransport()
                    } catch (_: Exception) { failTransport() }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    failTransport()
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    active.set(false)
                    events.close() // If session.closed hasn't arrived, the receiver reports incomplete finalization.
                }
            }
            socket = client.newWebSocket(Request.Builder().url(endpoint)
                .header("Authorization", "Bearer " + token).build(), listener)
            withTimeout(20_000) {
                while (true) {
                    val event = events.receive()
                    if (event == LiveEvent.Started) break
                    check(event == LiveEvent.Other) { "Invalid startup event" }
                }
            }
            synchronized(commandLock) {
                check(!ending.get())
                started.set(true)
                active.set(true)
            }
            stateMutable.update { it.copy(phase = LivePhase.Connected) }
            val audio = Channel<ByteArray>(8)
            audioOutput = audio
            val buffered = AtomicInteger()
            var playback: Job? = null
            var capture: Job? = null
            val elapsed = launch {
                val beginning = android.os.SystemClock.elapsedRealtime()
                while (active.get()) {
                    val seconds = (android.os.SystemClock.elapsedRealtime() - beginning) / 1000
                    stateMutable.update { it.copy(elapsedSeconds = seconds) }
                    if (seconds >= 600) { hangup(); break }
                    delay(1000)
                }
            }
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { value -> if (value < 0) hangup() }.build()
            val previousMode = audioManager.mode
            var focusGranted = false
            try {
                if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    error("No audio focus")
                }
                focusGranted = true
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                playback = launch(Dispatchers.IO) { playAudio(audio, buffered) }
                capture = launch(Dispatchers.IO) { recordAudio() }
                while (true) {
                    when (val event = events.receive()) {
                        is LiveEvent.Audio -> if (active.get() && !ending.get()) {
                            // Never accumulate many seconds of unplayed audio when the device is slow.
                            if (buffered.addAndGet(event.pcm.size) > LiveProtocol.RATE * 2 ||
                                !audio.trySend(event.pcm).isSuccess) failTransport()
                        }
                        is LiveEvent.Transcript -> if (!ending.get()) stateMutable.update {
                            if (event.user) it.copy(callerCaption = (it.callerCaption + event.delta).takeLast(4000))
                            else it.copy(assistantCaption = (it.assistantCaption + event.delta).takeLast(4000))
                        }
                        is LiveEvent.Delegation -> synchronized(commandLock) {
                            if (!ending.get()) {
                                stateMutable.update { it.copy(notice = "本次通话没有连接后台工具") }
                                if (socket?.send(LiveProtocol.unsupportedDelegation(event.id)) != true) failTransport()
                            }
                        }
                        is LiveEvent.Closed -> {
                            val seconds = event.usageSeconds
                            stateMutable.update { it.copy(phase = LivePhase.Ended, muted = true, finalUsageSeconds = seconds,
                                notice = if (seconds == null) "已挂断，最终使用量不可用" else "已挂断") }
                            socket?.close(1000, null)
                            break
                        }
                        LiveEvent.Error -> error("Live command rejected")
                        else -> Unit
                    }
                }
            } finally {
                active.set(false)
                audio.cancel()
                playback?.cancel()
                capture?.cancel()
                elapsed.cancel()
                // Stop the audio workers before restoring Android call routing.
                withContext(kotlinx.coroutines.NonCancellable) {
                    playback?.join()
                    capture?.join()
                    if (focusGranted) audioManager.abandonAudioFocusRequest(focusRequest)
                    audioManager.mode = previousMode
                }
            }
        } finally {
            active.set(false)
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun recordAudio() {
        val rate = LiveProtocol.RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0)
        val record = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(maxOf(min, LiveProtocol.CHUNK_BYTES * 2)).build()
        var aec: AcousticEchoCanceler? = null
        var recording = false
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED)
            // Vendor DSP availability varies; headsets remain preferable when echo is audible.
            if (AcousticEchoCanceler.isAvailable()) {
                aec = runCatching { AcousticEchoCanceler.create(record.audioSessionId) }.getOrNull()
                runCatching { aec?.enabled = true }
            }
            val pcm = ByteArray(LiveProtocol.CHUNK_BYTES)
            var used = 0
            while (active.get() && currentCoroutineContext().isActive) {
                if (muted.get()) {
                    if (recording) { record.stop(); recording = false; used = 0 }
                    delay(20)
                    continue
                }
                if (!recording) {
                    record.startRecording()
                    check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    recording = true
                }
                val count = record.read(pcm, used, pcm.size - used, AudioRecord.READ_NON_BLOCKING)
                check(count >= 0 && count % 2 == 0) { "Invalid microphone data" }
                if (count == 0) { delay(8); continue }
                used += count
                if (used < pcm.size) continue
                synchronized(commandLock) {
                    if (active.get() && !muted.get() && !ending.get()) {
                        val ws = socket ?: error("Socket available only while connected")
                        check(ws.queueSize() < 96_000 && ws.send(LiveProtocol.appendAudio(pcm))) { "Audio input congested" }
                    }
                }
                used = 0
            }
        } finally {
            if (recording) runCatching { record.stop() }
            aec?.release()
            record.release()
        }
    }

    private suspend fun playAudio(audio: Channel<ByteArray>, buffered: AtomicInteger) {
        val rate = LiveProtocol.RATE
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0)
        val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, LiveProtocol.CHUNK_BYTES * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            track.play()
            for (pcm in audio) {
                var offset = 0
                try {
                    while (active.get() && currentCoroutineContext().isActive && offset < pcm.size) {
                        val count = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                        check(count >= 0)
                        if (count == 0) { delay(8); continue }
                        offset += count
                    }
                } finally { buffered.addAndGet(-pcm.size) }
            }
        } finally {
            runCatching { track.pause() }
            runCatching { track.flush() }
            track.release()
        }
    }
}
