package com.smartprompter.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

class VoiceFollower(
    private val context: Context,
    private val listener: Listener
) {
    enum class MicSource {
        PHONE_MIC,
        BLUETOOTH_MIC
    }

    enum class State {
        IDLE,
        LOADING_MODEL,
        LISTENING,
        PAUSED,
        ERROR
    }

    interface Listener {
        fun onModelReady()
        fun onStateChanged(state: State, detail: String)
        fun onAudioLevel(level01: Float, isSpeech: Boolean)
        fun onNewSpokenText(deltaText: String, recentPreview: String)
        fun onError(msg: String)
        fun onBluetoothMicRoutingChanged(active: Boolean) {}
    }

    companion object {
        private const val MODEL_DIR = "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23"
        private const val TYPE_BLE_HEADSET_COMPAT = 26

        @Volatile
        private var sharedRecognizer: OnlineRecognizer? = null
        @Volatile
        private var activeUsers: Int = 0
        private val modelLock = Any()

        fun releaseSharedModelIfIdle() {
            synchronized(modelLock) {
                if (activeUsers <= 0) {
                    try {
                        sharedRecognizer?.release()
                    } catch (_: Throwable) {}
                    sharedRecognizer = null
                }
            }
        }

        /**
         * Pure selection helper for unit testing Android 12+ communication device selection:
         * - Only considers TYPE_BLUETOOTH_SCO and TYPE_BLE_HEADSET (26).
         * - Priority 1: BT device matching non-empty preferredMediaAddress (BLE preferred over SCO if tied).
         * - Priority 2: any TYPE_BLE_HEADSET.
         * - Priority 3: any TYPE_BLUETOOTH_SCO.
         * - Otherwise -1.
         */
        internal fun selectCommunicationDeviceIndex(
            types: IntArray,
            addresses: Array<String?>,
            preferredMediaAddress: String?
        ): Int {
            val n = min(types.size, addresses.size)
            val normPref = preferredMediaAddress?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

            if (normPref != null) {
                var matchedSco = -1
                for (i in 0 until n) {
                    val t = types[i]
                    val addr = addresses[i]?.trim()?.lowercase()
                    if (addr != null && addr == normPref) {
                        if (t == TYPE_BLE_HEADSET_COMPAT) {
                            return i
                        }
                        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && matchedSco < 0) {
                            matchedSco = i
                        }
                    }
                }
                if (matchedSco >= 0) return matchedSco
            }

            var firstSco = -1
            for (i in 0 until n) {
                when (types[i]) {
                    TYPE_BLE_HEADSET_COMPAT -> return i
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> if (firstSco < 0) firstSco = i
                }
            }
            return firstSco
        }
    }

    @Volatile
    private var micSource: MicSource = MicSource.PHONE_MIC
    @Volatile
    private var isModelLoading = false
    @Volatile
    private var wantListening = false
    @Volatile
    private var isRunning = false
    @Volatile
    private var btMicActive = false
    @Volatile
    private var resetStreamRequested = false

    private val sessionGen = AtomicInteger(0)

    @Volatile
    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val directExecutor = Executor { command -> command.run() }

    fun setMicSource(source: MicSource) {
        if (this.micSource == source) return
        this.micSource = source
        if (isRunning || wantListening) {
            stopListening()
            initAndStart()
        }
    }

    fun getMicSource(): MicSource = micSource

    fun isListening(): Boolean = isRunning

    fun isBluetoothMicActive(): Boolean = btMicActive

    fun resetStream() {
        resetStreamRequested = true
    }

    fun initAndStart() {
        wantListening = true
        if (sharedRecognizer != null) {
            startListeningInternal()
            return
        }
        if (isModelLoading) return
        isModelLoading = true
        mainHandler.post {
            listener.onStateChanged(State.LOADING_MODEL, "正在加载语音模型...")
        }

        val loader = Thread({
            try {
                val assets = context.applicationContext.assets
                try {
                    assets.open("$MODEL_DIR/tokens.txt").use { }
                } catch (_: Throwable) {
                    isModelLoading = false
                    mainHandler.post {
                        listener.onStateChanged(State.ERROR, "未找到离线语音模型")
                        listener.onError("未找到离线语音模型，请使用完整安装包")
                    }
                    return@Thread
                }

                synchronized(modelLock) {
                    if (sharedRecognizer == null) {
                        val threads = minOf(2, maxOf(1, Runtime.getRuntime().availableProcessors() / 2))
                        val config = OnlineRecognizerConfig(
                            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                            modelConfig = OnlineModelConfig(
                                transducer = OnlineTransducerModelConfig(
                                    encoder = "$MODEL_DIR/encoder-epoch-99-avg-1.int8.onnx",
                                    decoder = "$MODEL_DIR/decoder-epoch-99-avg-1.onnx",
                                    joiner = "$MODEL_DIR/joiner-epoch-99-avg-1.int8.onnx"
                                ),
                                tokens = "$MODEL_DIR/tokens.txt",
                                numThreads = threads,
                                modelType = "zipformer"
                            ),
                            enableEndpoint = true
                        )
                        sharedRecognizer = OnlineRecognizer(
                            assetManager = assets,
                            config = config
                        )
                    }
                }
                isModelLoading = false
                mainHandler.post {
                    listener.onModelReady()
                    if (wantListening) {
                        startListeningInternal()
                    }
                }
            } catch (e: Throwable) {
                isModelLoading = false
                mainHandler.post {
                    listener.onStateChanged(State.ERROR, "语音模型加载失败")
                    listener.onError("离线语音模型加载失败: ${e.message}")
                }
            }
        }, "VoiceFollower-Loader")
        loader.start()
    }

    private data class BtRouteResult(
        val usedBtMic: Boolean,
        val commDeviceType: Int = -1,
        val commDeviceAddress: String? = null
    )

    private fun notifyBtRouting(active: Boolean) {
        btMicActive = active
        mainHandler.post {
            listener.onBluetoothMicRoutingChanged(active)
        }
    }

    private fun getPreferredMediaBluetoothAddress(am: AudioManager): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val devices = am.getAudioDevicesForAttributes(attrs)
            devices.firstOrNull { d ->
                val t = d.type
                t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    t == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }?.address?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupBluetoothCommunicationRoute(am: AudioManager, myGen: Int): BtRouteResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val commDevices = am.availableCommunicationDevices
                val types = IntArray(commDevices.size) { commDevices[it].type }
                val addrs = Array<String?>(commDevices.size) { idx ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) commDevices[idx].address else null
                }
                val prefMediaAddr = getPreferredMediaBluetoothAddress(am)
                val chosenIdx = selectCommunicationDeviceIndex(types, addrs, prefMediaAddr)
                val availDesc = commDevices.joinToString(",") { "${it.productName}(type=${it.type},id=${it.id})" }
                if (chosenIdx < 0) {
                    PrompterLogger.logEvent(context, "蓝牙麦路由(API31+): 未找到可用BT通信设备 avail=[$availDesc]")
                    return BtRouteResult(false)
                }
                val commDev = commDevices[chosenIdx]
                val commAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) commDev.address else null

                am.mode = AudioManager.MODE_IN_COMMUNICATION
                val latch = CountDownLatch(1)
                val listenerObj = AudioManager.OnCommunicationDeviceChangedListener { dev ->
                    if (dev != null && dev.id == commDev.id) {
                        latch.countDown()
                    }
                }
                try {
                    am.addOnCommunicationDeviceChangedListener(directExecutor, listenerObj)
                    val ok = am.setCommunicationDevice(commDev)
                    PrompterLogger.logEvent(
                        context,
                        "蓝牙麦路由(API31+): commDev=${commDev.productName}(type=${commDev.type},id=${commDev.id}) setOk=$ok prefAddr=$prefMediaAddr"
                    )
                    if (ok && sessionGen.get() == myGen && isRunning) {
                        if (am.communicationDevice?.id != commDev.id) {
                            latch.await(2500L, TimeUnit.MILLISECONDS)
                        }
                        if (sessionGen.get() == myGen && isRunning) {
                            Thread.sleep(300L)
                        }
                        val activeDev = am.communicationDevice
                        PrompterLogger.logEvent(
                            context,
                            "蓝牙麦路由(API31+)就绪: activeComm=${activeDev?.productName}(type=${activeDev?.type},id=${activeDev?.id}) mode=${am.mode}"
                        )
                        return BtRouteResult(
                            usedBtMic = true,
                            commDeviceType = commDev.type,
                            commDeviceAddress = commAddr
                        )
                    }
                    return BtRouteResult(false)
                } finally {
                    try {
                        am.removeOnCommunicationDeviceChangedListener(listenerObj)
                    } catch (_: Throwable) {}
                }
            } catch (e: InterruptedException) {
                return BtRouteResult(false)
            } catch (e: Throwable) {
                PrompterLogger.logEvent(context, "蓝牙麦路由(API31+)异常: ${e.message}")
                return BtRouteResult(false)
            }
        }

        // API < 31 legacy SCO path
        return try {
            val hasBtInput = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            } else {
                am.isBluetoothScoAvailableOffCall
            }
            if (!hasBtInput && !am.isBluetoothScoAvailableOffCall) {
                PrompterLogger.logEvent(context, "蓝牙麦路由(旧版): 无可用SCO设备")
                return BtRouteResult(false)
            }
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val latch = CountDownLatch(1)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val state = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) ?: -1
                    if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                        latch.countDown()
                    }
                }
            }
            val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            context.registerReceiver(receiver, filter)
            try {
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
                latch.await(2500L, TimeUnit.MILLISECONDS)
                if (sessionGen.get() == myGen && isRunning) {
                    Thread.sleep(250L)
                }
                PrompterLogger.logEvent(context, "蓝牙麦路由(旧版)就绪: scoOn=${am.isBluetoothScoOn} mode=${am.mode}")
                BtRouteResult(usedBtMic = true, commDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            } finally {
                try {
                    context.unregisterReceiver(receiver)
                } catch (_: Throwable) {}
            }
        } catch (e: InterruptedException) {
            BtRouteResult(false)
        } catch (e: Throwable) {
            PrompterLogger.logEvent(context, "蓝牙麦路由(旧版)异常: ${e.message}")
            BtRouteResult(false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(usedBtMic: Boolean, sampleRate: Int, bufferSize: Int): AudioRecord? {
        val sources = if (usedBtMic) {
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        } else {
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        }
        for (src in sources) {
            var ar: AudioRecord? = null
            try {
                ar = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (ar.state == AudioRecord.STATE_INITIALIZED) {
                    PrompterLogger.logEvent(context, "AudioRecord初始化成功: source=$src bt=$usedBtMic buf=$bufferSize")
                    return ar
                }
                ar.release()
            } catch (e: Throwable) {
                try { ar?.release() } catch (_: Throwable) {}
                PrompterLogger.logEvent(context, "AudioRecord初始化失败(source=$src): ${e.message}")
            }
        }
        return null
    }

    private fun applyPreferredInputDevice(am: AudioManager?, ar: AudioRecord, route: BtRouteResult) {
        if (am == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            if (route.usedBtMic) {
                val prefAddr = route.commDeviceAddress?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                val match = inputs.firstOrNull { d ->
                    d.type == route.commDeviceType &&
                        prefAddr != null &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        d.address.trim().lowercase() == prefAddr
                } ?: inputs.firstOrNull { d ->
                    d.type == route.commDeviceType
                } ?: inputs.firstOrNull { d ->
                    d.type == TYPE_BLE_HEADSET_COMPAT || d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
                if (match != null) {
                    val ok = ar.setPreferredDevice(match)
                    PrompterLogger.logEvent(
                        context,
                        "蓝牙麦首选输入: ${match.productName}(type=${match.type},id=${match.id}) ok=$ok"
                    )
                } else {
                    val inputList = inputs.joinToString(",") { "${it.productName}(type=${it.type})" }
                    PrompterLogger.logEvent(context, "蓝牙麦未匹配到BT输入设备 inputs=[$inputList]")
                }
            } else {
                val phoneMic = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (phoneMic != null) {
                    ar.setPreferredDevice(phoneMic)
                }
            }
        } catch (e: Throwable) {
            PrompterLogger.logEvent(context, "设置首选输入设备异常: ${e.message}")
        }
    }

    private fun primeBluetoothVoiceUplink() {
        var track: AudioTrack? = null
        try {
            val sampleRate = 16000
            val bytes = (sampleRate * 2 * 350) / 1000 // ~350ms silence primer
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = max(minBuf, bytes).let { if ((it and 1) != 0) it + 1 else it }
            val silence = ByteArray(bufSize)
            track = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
            } else {
                AudioTrack(
                    AudioManager.STREAM_VOICE_CALL,
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                    AudioTrack.MODE_STATIC
                )
            }
            val preState = track.state
            if (preState != AudioTrack.STATE_UNINITIALIZED) {
                val written = track.write(silence, 0, silence.size)
                val postState = track.state
                if (postState == AudioTrack.STATE_INITIALIZED) {
                    track.play()
                    val playState = track.playState
                    PrompterLogger.logEvent(
                        context,
                        "蓝牙麦上行唤醒: preState=$preState written=$written postState=$postState playState=$playState"
                    )
                    Thread.sleep(320L)
                    track.stop()
                } else {
                    PrompterLogger.logEvent(
                        context,
                        "蓝牙麦上行唤醒失败: preState=$preState written=$written postState=$postState"
                    )
                }
            } else {
                PrompterLogger.logEvent(context, "蓝牙麦上行唤醒未初始化: preState=$preState buf=$bufSize")
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            PrompterLogger.logEvent(context, "蓝牙麦上行唤醒异常: ${e.message}")
        } finally {
            try { track?.release() } catch (_: Throwable) {}
        }
    }

    private fun resetBluetoothAudio(am: AudioManager?) {
        if (am == null) return
        try {
            am.stopBluetoothSco()
        } catch (_: Throwable) {}
        try {
            am.isBluetoothScoOn = false
        } catch (_: Throwable) {}
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            }
        } catch (_: Throwable) {}
        try {
            am.mode = AudioManager.MODE_NORMAL
        } catch (_: Throwable) {}
    }

    private fun logRoutedInput(tag: String, ar: AudioRecord) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val rd = ar.routedDevice
                PrompterLogger.logEvent(
                    context,
                    "$tag routedDevice=${rd?.productName}(type=${rd?.type},id=${rd?.id})"
                )
            } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun startListeningInternal() {
        if (isRunning || !wantListening) return
        val existing = workerThread
        if (existing != null && existing.isAlive) {
            return
        }
        val rec: OnlineRecognizer
        synchronized(modelLock) {
            val r = sharedRecognizer ?: return
            rec = r
            activeUsers++
        }

        val myGen = sessionGen.incrementAndGet()
        val desiredSource = micSource
        resetStreamRequested = false
        isRunning = true

        val t = Thread({
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            var ar: AudioRecord? = null
            var stream: OnlineStream? = null
            var usedBtMic = false
            var claimedBtRouting = false
            try {
                val sampleRate = 16000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val bufferSize = maxOf(minBuf * 2, sampleRate / 5 * 2)

                var route = BtRouteResult(false)
                if (desiredSource == MicSource.BLUETOOTH_MIC && am != null) {
                    mainHandler.post {
                        if (sessionGen.get() == myGen && isRunning) {
                            listener.onStateChanged(State.LOADING_MODEL, "正在连接蓝牙耳机麦克风...")
                        }
                    }
                    claimedBtRouting = true
                    notifyBtRouting(true)
                    route = setupBluetoothCommunicationRoute(am, myGen)
                    if (sessionGen.get() != myGen || !isRunning) {
                        return@Thread
                    }
                    if (!route.usedBtMic) {
                        resetBluetoothAudio(am)
                        claimedBtRouting = false
                        notifyBtRouting(false)
                    } else {
                        usedBtMic = true
                    }
                } else {
                    resetBluetoothAudio(am)
                }

                ar = createAudioRecord(usedBtMic, sampleRate, bufferSize)
                if (ar == null) {
                    mainHandler.post {
                        if (sessionGen.get() == myGen) {
                            listener.onStateChanged(State.ERROR, "麦克风初始化失败")
                            listener.onError("麦克风初始化失败")
                        }
                    }
                    return@Thread
                }
                audioRecord = ar
                applyPreferredInputDevice(am, ar, route)
                ar.startRecording()
                logRoutedInput(if (usedBtMic) "蓝牙麦启动" else "手机麦启动", ar)

                if (usedBtMic) {
                    primeBluetoothVoiceUplink()
                    if (sessionGen.get() != myGen || !isRunning) {
                        return@Thread
                    }
                }

                val initialDetail = when {
                    desiredSource == MicSource.BLUETOOTH_MIC && !usedBtMic -> "未连蓝牙麦，已切手机麦"
                    usedBtMic -> "AI 聆听中 (蓝牙麦)"
                    else -> "AI 聆听中 (手机麦)"
                }
                mainHandler.post {
                    if (sessionGen.get() == myGen && isRunning) {
                        listener.onStateChanged(State.LISTENING, initialDetail)
                    }
                }

                stream = rec.createStream()
                val shortBuf = ShortArray(1280) // 80ms @ 16kHz
                val floatBuf = FloatArray(1280)
                val zeroTailBuf = FloatArray(4800) // 300ms trailing silence flush
                var lastEmittedText = ""
                var voiceHoldFrames = 0
                var noiseFloor = 0.0025f
                var smoothGain = 1.0f
                var lastStreamResetMs = System.currentTimeMillis()
                var lastLevelNotifyMs = 0L
                val btStartMs = System.currentTimeMillis()
                var seenNonZeroAudio = false
                var retriedPrimer = false

                while (isRunning && sessionGen.get() == myGen) {
                    if (resetStreamRequested) {
                        resetStreamRequested = false
                        stream?.release()
                        stream = rec.createStream()
                        lastEmittedText = ""
                        voiceHoldFrames = 0
                        lastStreamResetMs = System.currentTimeMillis()
                    }

                    val curAr = ar ?: break
                    val read = curAr.read(shortBuf, 0, shortBuf.size)
                    if (!isRunning || sessionGen.get() != myGen) break
                    if (read <= 0) continue

                    var peak = 0f
                    for (i in 0 until read) {
                        val v = abs(shortBuf[i] / 32768.0f)
                        if (v > peak) peak = v
                    }

                    val nowMs = System.currentTimeMillis()
                    if (usedBtMic) {
                        if (peak > 0f) {
                            if (!seenNonZeroAudio) {
                                seenNonZeroAudio = true
                                PrompterLogger.logEvent(
                                    context,
                                    "蓝牙麦首次收到信号: latency=${nowMs - btStartMs}ms peak=$peak"
                                )
                            }
                        } else {
                            val elapsed = nowMs - btStartMs
                            if (!retriedPrimer && elapsed >= 2200L) {
                                retriedPrimer = true
                                PrompterLogger.logEvent(context, "蓝牙麦连续无声(${elapsed}ms)，尝试重新唤醒上行")
                                primeBluetoothVoiceUplink()
                                continue
                            } else if (elapsed >= 5500L) {
                                PrompterLogger.logEvent(context, "蓝牙麦持续无声(${elapsed}ms)，自动切回手机麦")
                                try { curAr.stop() } catch (_: Throwable) {}
                                try { curAr.release() } catch (_: Throwable) {}
                                ar = null
                                audioRecord = null
                                resetBluetoothAudio(am)
                                usedBtMic = false
                                if (claimedBtRouting) {
                                    claimedBtRouting = false
                                    notifyBtRouting(false)
                                }
                                val fallbackAr = createAudioRecord(false, sampleRate, bufferSize)
                                if (fallbackAr == null) {
                                    mainHandler.post {
                                        if (sessionGen.get() == myGen) {
                                            listener.onStateChanged(State.ERROR, "麦克风初始化失败")
                                            listener.onError("蓝牙麦无声且手机麦初始化失败")
                                        }
                                    }
                                    break
                                }
                                ar = fallbackAr
                                audioRecord = fallbackAr
                                applyPreferredInputDevice(am, fallbackAr, BtRouteResult(false))
                                fallbackAr.startRecording()
                                logRoutedInput("回退手机麦启动", fallbackAr)
                                mainHandler.post {
                                    if (sessionGen.get() == myGen && isRunning) {
                                        listener.onStateChanged(State.LISTENING, "蓝牙麦无声，已切手机麦")
                                    }
                                }
                                continue
                            }
                        }
                    }

                    // Adaptive noise floor tracking
                    if (peak < noiseFloor) {
                        noiseFloor += (peak - noiseFloor) * 0.08f
                    } else if (peak < noiseFloor * 2.2f) {
                        noiseFloor += (peak - noiseFloor) * 0.02f
                    }
                    noiseFloor = max(0.0015f, min(0.020f, noiseFloor))

                    val speechThresh = max(0.0045f, noiseFloor * 2.4f)
                    val isSpeechNow = peak >= speechThresh

                    if (nowMs - lastLevelNotifyMs >= 90L) {
                        lastLevelNotifyMs = nowMs
                        val level01 = min(1f, sqrt(min(1f, peak * 8f)))
                        mainHandler.post {
                            if (isRunning && sessionGen.get() == myGen) {
                                listener.onAudioLevel(level01, isSpeechNow)
                            }
                        }
                    }

                    if (isSpeechNow) {
                        voiceHoldFrames = 10
                    } else if (voiceHoldFrames > 0) {
                        voiceHoldFrames--
                        // On trailing hold exhaustion, flush 300ms silence so Zipformer finishes the utterance
                        if (voiceHoldFrames == 0 && lastEmittedText.isNotEmpty() && stream != null) {
                            stream.acceptWaveform(zeroTailBuf, sampleRate)
                            var flushed = false
                            while (isRunning && sessionGen.get() == myGen && rec.isReady(stream)) {
                                rec.decode(stream)
                                flushed = true
                            }
                            if (flushed && isRunning && sessionGen.get() == myGen) {
                                val finalText = rec.getResult(stream).text
                                val lcp = longestCommonPrefix(lastEmittedText, finalText)
                                if (finalText.length > lcp) {
                                    val delta = finalText.substring(lcp)
                                    val preview = finalText.takeLast(10)
                                    mainHandler.post {
                                        if (sessionGen.get() == myGen) {
                                            listener.onNewSpokenText(delta, preview)
                                        }
                                    }
                                }
                            }
                            stream.release()
                            stream = rec.createStream()
                            lastEmittedText = ""
                            lastStreamResetMs = nowMs
                            continue
                        }
                    } else {
                        continue
                    }

                    // Smoothed noise-gated AGC (prevents 8x noise amplification in quiet gaps)
                    val maxGain = if (usedBtMic) 5.5f else 4.0f
                    val targetGain = if (peak > 0.003f) min(maxGain, 0.42f / peak) else 1.0f
                    smoothGain += (targetGain - smoothGain) * 0.25f

                    for (i in 0 until read) {
                        val boosted = (shortBuf[i] / 32768.0f) * smoothGain
                        floatBuf[i] = if (abs(boosted) > 0.85f) tanh(boosted.toDouble()).toFloat() else boosted
                    }

                    val slice = if (read == floatBuf.size) floatBuf else floatBuf.copyOf(read)
                    val curStream = stream ?: break
                    curStream.acceptWaveform(slice, sampleRate)

                    var decoded = false
                    while (isRunning && sessionGen.get() == myGen && rec.isReady(curStream)) {
                        rec.decode(curStream)
                        decoded = true
                    }
                    if (!isRunning || sessionGen.get() != myGen) break

                    if (decoded) {
                        val text = rec.getResult(curStream).text
                        val lcp = longestCommonPrefix(lastEmittedText, text)
                        if (text.length > lcp) {
                            val delta = text.substring(lcp)
                            val preview = text.takeLast(10)
                            lastEmittedText = text
                            mainHandler.post {
                                if (sessionGen.get() == myGen) {
                                    listener.onNewSpokenText(delta, preview)
                                }
                            }
                        }

                        val isEndpoint = rec.isEndpoint(curStream)
                        val ageMs = nowMs - lastStreamResetMs
                        val longStream = lastEmittedText.length > 100 || ageMs > 45_000L
                        val safePauseWindow = peak < speechThresh * 1.4f || ageMs > 60_000L
                        if (isEndpoint || (longStream && safePauseWindow)) {
                            curStream.release()
                            stream = rec.createStream()
                            lastEmittedText = ""
                            lastStreamResetMs = nowMs
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { stream?.release() } catch (_: Throwable) {}
                try { ar?.stop() } catch (_: Throwable) {}
                try { ar?.release() } catch (_: Throwable) {}
                if (audioRecord === ar) {
                    audioRecord = null
                }
                if (claimedBtRouting || usedBtMic || btMicActive) {
                    resetBluetoothAudio(am)
                    notifyBtRouting(false)
                }
                synchronized(modelLock) {
                    if (activeUsers > 0) activeUsers--
                }
                if (sessionGen.get() == myGen) {
                    isRunning = false
                }
            }
        }, "VoiceFollower-Worker")
        workerThread = t
        t.start()
    }

    private fun longestCommonPrefix(a: String, b: String): Int {
        val len = min(a.length, b.length)
        var i = 0
        while (i < len && a[i] == b[i]) {
            i++
        }
        return i
    }

    @Synchronized
    fun stopListening() {
        val wasRunning = isRunning
        sessionGen.incrementAndGet()
        wantListening = false
        isRunning = false
        try {
            audioRecord?.stop()
        } catch (_: Exception) {}
        val t = workerThread
        workerThread = null
        if (t != null && t != Thread.currentThread()) {
            try {
                t.interrupt()
                t.join(900)
            } catch (_: InterruptedException) {}
        }
        audioRecord = null
        if (btMicActive) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            resetBluetoothAudio(am)
            notifyBtRouting(false)
        }
        if (wasRunning) {
            mainHandler.post {
                listener.onAudioLevel(0f, false)
                listener.onStateChanged(State.PAUSED, "AI 跟读已暂停")
            }
        }
    }

    fun release() {
        stopListening()
        releaseSharedModelIfIdle()
        mainHandler.post {
            listener.onStateChanged(State.IDLE, "")
        }
    }
}
