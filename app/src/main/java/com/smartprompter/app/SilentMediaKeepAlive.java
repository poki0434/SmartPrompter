package com.smartprompter.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.content.res.AssetFileDescriptor;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Build;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Maintains a silent AudioTrack while the teleprompter is active (and not suppressed for
 * Bluetooth voice communication mic routing). This keeps A2DP active
 * (AudioManager.isMusicActive() == true) so TWS earbuds like OPPO Enco Air5 Pro continue
 * sending AVRCP NEXT/PREVIOUS commands instead of falling back to idle/PLAY behavior.
 *
 * Uses MODE_STATIC looping at 48 kHz first (checking state != STATE_UNINITIALIZED before write,
 * since Android initializes MODE_STATIC tracks to STATE_NO_STATIC_DATA until write() succeeds),
 * and automatically falls back to a daemon MODE_STREAM writer thread if MODE_STATIC fails.
 */
public class SilentMediaKeepAlive {

    private static final int SAMPLE_RATE = 48000;
    private static final int FRAME_COUNT = 24000; // 0.5 second silence buffer
    private static final int BUFFER_BYTES = FRAME_COUNT * 2; // PCM 16-bit mono
    private static final int STREAM_CHUNK_BYTES = (SAMPLE_RATE * 2 * 200) / 1000; // 200ms = 19200 bytes

    private final ExecutorService executor;
    private final Object stateLock = new Object();
    private final AtomicInteger streamGen = new AtomicInteger(0);

    private volatile Context loggerContext = null;
    private volatile boolean desiredActive = false;
    private volatile boolean suppressedForVoiceComm = false;
    private volatile boolean released = false;
    private volatile boolean trackPlaying = false;

    private MediaPlayer activeMediaPlayer = null;
    private AudioTrack activeTrack = null;
    private Thread streamThread = null;

    public SilentMediaKeepAlive(String threadName) {
        String safeName = (threadName == null || threadName.isEmpty()) ? "SilentMediaKeepAlive" : threadName;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, safeName);
            t.setDaemon(true);
            return t;
        });
    }

    static boolean isStaticTrackReadyForWrite(int state) {
        return state != AudioTrack.STATE_UNINITIALIZED;
    }

    /**
     * Fills 16-bit little-endian PCM buffer with an inaudible +/-1 LSB (-90 dBFS) alternating
     * zero-DC pulse every 1000 frames (~20.8 ms at 48 kHz) so OEM audio HAL / Bluetooth A2DP
     * zero-buffer silence detectors treat the stream as genuinely active media playback.
     */
    static void fillInaudibleKeepAlivePcm(byte[] pcm) {
        if (pcm == null || pcm.length < 4) return;
        int frames = pcm.length / 2;
        boolean positive = true;
        for (int f = 0; f < frames; f += 1000) {
            int idx = f * 2;
            short sample = positive ? (short) 1 : (short) -1;
            pcm[idx] = (byte) (sample & 0xFF);
            pcm[idx + 1] = (byte) ((sample >> 8) & 0xFF);
            positive = !positive;
        }
    }

    public void setLoggerContext(Context ctx) {
        this.loggerContext = (ctx != null) ? ctx.getApplicationContext() : null;
    }

    private void logEvent(String msg) {
        Context ctx = loggerContext;
        if (ctx != null) {
            try {
                PrompterLogger.logEvent(ctx, msg);
            } catch (Throwable ignored) {}
        }
    }

    public boolean isDesiredActive() {
        return desiredActive;
    }

    public boolean isSuppressedForVoiceComm() {
        return suppressedForVoiceComm;
    }

    public boolean isTrackPlaying() {
        return trackPlaying;
    }

    public void start() {
        synchronized (stateLock) {
            if (released) return;
            desiredActive = true;
            if (suppressedForVoiceComm) {
                return;
            }
        }
        submitEnsureState();
    }

    public void stop() {
        synchronized (stateLock) {
            desiredActive = false;
        }
        submitEnsureState();
    }

    public void setSuppressedForVoiceComm(boolean suppressed) {
        synchronized (stateLock) {
            if (released) return;
            suppressedForVoiceComm = suppressed;
        }
        if (suppressed) {
            submitEnsureState();
        } else if (desiredActive) {
            submitEnsureState();
        }
    }

    public void release() {
        synchronized (stateLock) {
            if (released) return;
            released = true;
            desiredActive = false;
        }
        streamGen.incrementAndGet();
        try {
            executor.execute(this::releaseTrackLocked);
        } catch (Throwable ignored) {
            releaseTrackLocked();
        }
        try {
            executor.shutdownNow();
        } catch (Throwable ignored) {}
    }

    private void submitEnsureState() {
        if (executor.isShutdown()) return;
        try {
            executor.execute(this::reconcileTrack);
        } catch (Throwable ignored) {}
    }

    private AudioTrack buildAudioTrack(int bufSize, int transferMode) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(transferMode)
                    .build();
        }
        return new AudioTrack(
                AudioManager.STREAM_MUSIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
                transferMode);
    }

    private boolean shouldStayPlaying() {
        synchronized (stateLock) {
            return desiredActive && !suppressedForVoiceComm && !released;
        }
    }

    private void reconcileTrack() {
        if (!shouldStayPlaying()) {
            releaseTrackLocked();
            return;
        }
        synchronized (stateLock) {
            if ((activeMediaPlayer != null || activeTrack != null) && trackPlaying) {
                return;
            }
        }
        releaseTrackLocked();
        if (!startMediaPlayerLoop() && shouldStayPlaying()) {
            if (!startStaticLoopTrack() && shouldStayPlaying()) {
                startStreamFallbackTrack();
            }
        }
    }

    private boolean startMediaPlayerLoop() {
        Context ctx = loggerContext;
        if (ctx == null) return false;
        MediaPlayer mp = null;
        AssetFileDescriptor afd = null;
        try {
            afd = ctx.getResources().openRawResourceFd(R.raw.silent_keepalive);
            if (afd == null) return false;
            mp = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build());
            } else {
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            }
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            try { afd.close(); } catch (Throwable ignored) {}
            afd = null;
            mp.setLooping(true);
            mp.setVolume(1.0f, 1.0f);
            mp.prepare();
            synchronized (stateLock) {
                if (!desiredActive || suppressedForVoiceComm || released) {
                    mp.release();
                    return true;
                }
                activeMediaPlayer = mp;
            }
            mp.start();
            boolean playing = mp.isPlaying();
            logEvent("静音保活[MediaPlayer]: playing=" + playing + " sessionId=" + mp.getAudioSessionId());
            if (playing) {
                trackPlaying = true;
                return true;
            }
            releaseTrackLocked();
            return false;
        } catch (Throwable t) {
            logEvent("静音保活[MediaPlayer]异常(将回退AudioTrack): " + t.getMessage());
            if (afd != null) {
                try { afd.close(); } catch (Throwable ignored) {}
            }
            if (mp != null) {
                try { mp.release(); } catch (Throwable ignored) {}
            }
            synchronized (stateLock) {
                if (activeMediaPlayer == mp) {
                    activeMediaPlayer = null;
                }
                trackPlaying = false;
            }
            return false;
        }
    }

    private boolean startStaticLoopTrack() {
        AudioTrack track = null;
        try {
            int minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, BUFFER_BYTES);
            if ((bufSize & 1) != 0) bufSize++;
            byte[] silence = new byte[bufSize];
            fillInaudibleKeepAlivePcm(silence);

            track = buildAudioTrack(bufSize, AudioTrack.MODE_STATIC);
            int preState = track.getState();
            if (!isStaticTrackReadyForWrite(preState)) {
                logEvent("静音保活[STATIC]初始化失败: preState=" + preState + " buf=" + bufSize);
                track.release();
                return false;
            }

            int written = track.write(silence, 0, silence.length);
            int postState = track.getState();
            int loopFrames = Math.max(1, written / 2);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                int capFrames = track.getBufferSizeInFrames();
                if (capFrames > 0) {
                    loopFrames = Math.min(loopFrames, capFrames);
                }
            }
            int loopRes = track.setLoopPoints(0, loopFrames, -1);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                track.setVolume(1.0f);
            }

            synchronized (stateLock) {
                if (!desiredActive || suppressedForVoiceComm || released) {
                    track.release();
                    return true;
                }
                activeTrack = track;
            }

            track.play();
            int playState = track.getPlayState();
            boolean ok = postState == AudioTrack.STATE_INITIALIZED
                    && loopRes == AudioTrack.SUCCESS
                    && playState == AudioTrack.PLAYSTATE_PLAYING;
            logEvent("静音保活[STATIC]: preState=" + preState
                    + " written=" + written
                    + " postState=" + postState
                    + " loopFrames=" + loopFrames
                    + " loopRes=" + loopRes
                    + " playState=" + playState);
            if (ok) {
                trackPlaying = true;
                return true;
            }
            releaseTrackLocked();
            return false;
        } catch (Throwable t) {
            logEvent("静音保活[STATIC]异常: " + t.getMessage());
            if (track != null) {
                try { track.release(); } catch (Throwable ignored) {}
            }
            synchronized (stateLock) {
                if (activeTrack == track) {
                    activeTrack = null;
                }
                trackPlaying = false;
            }
            return false;
        }
    }

    private void startStreamFallbackTrack() {
        final int myGen = streamGen.incrementAndGet();
        Thread t = new Thread(() -> {
            AudioTrack track = null;
            try {
                if (!shouldStayPlaying() || streamGen.get() != myGen) return;
                int minBuf = AudioTrack.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf * 2, STREAM_CHUNK_BYTES * 2);
                if ((bufSize & 1) != 0) bufSize++;
                byte[] chunk = new byte[STREAM_CHUNK_BYTES];
                fillInaudibleKeepAlivePcm(chunk);

                track = buildAudioTrack(bufSize, AudioTrack.MODE_STREAM);
                int state = track.getState();
                if (state != AudioTrack.STATE_INITIALIZED) {
                    logEvent("静音保活[STREAM]初始化失败: state=" + state + " buf=" + bufSize);
                    track.release();
                    return;
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    track.setVolume(1.0f);
                }
                synchronized (stateLock) {
                    if (!desiredActive || suppressedForVoiceComm || released || streamGen.get() != myGen) {
                        track.release();
                        return;
                    }
                    activeTrack = track;
                }
                track.play();
                int playState = track.getPlayState();
                logEvent("静音保活[STREAM]回退启动: state=" + state + " playState=" + playState + " buf=" + bufSize);
                if (playState != AudioTrack.PLAYSTATE_PLAYING) {
                    return;
                }
                trackPlaying = true;
                while (shouldStayPlaying() && streamGen.get() == myGen) {
                    int written = track.write(chunk, 0, chunk.length);
                    if (written < 0) {
                        logEvent("静音保活[STREAM]写入异常: ret=" + written);
                        break;
                    }
                }
            } catch (Throwable ex) {
                logEvent("静音保活[STREAM]异常: " + ex.getMessage());
            } finally {
                synchronized (stateLock) {
                    if (activeTrack == track) {
                        activeTrack = null;
                        trackPlaying = false;
                    }
                    if (streamThread == Thread.currentThread()) {
                        streamThread = null;
                    }
                }
                if (track != null) {
                    try { track.pause(); } catch (Throwable ignored) {}
                    try { track.flush(); } catch (Throwable ignored) {}
                    try { track.stop(); } catch (Throwable ignored) {}
                    try { track.release(); } catch (Throwable ignored) {}
                }
            }
        }, "SilentKeepAlive-Stream");
        t.setDaemon(true);
        synchronized (stateLock) {
            streamThread = t;
        }
        t.start();
    }

    private void releaseTrackLocked() {
        streamGen.incrementAndGet();
        MediaPlayer oldMp;
        AudioTrack old;
        Thread oldStream;
        synchronized (stateLock) {
            oldMp = activeMediaPlayer;
            old = activeTrack;
            oldStream = streamThread;
            activeMediaPlayer = null;
            activeTrack = null;
            streamThread = null;
            trackPlaying = false;
        }
        if (oldMp != null) {
            try { if (oldMp.isPlaying()) oldMp.stop(); } catch (Throwable ignored) {}
            try { oldMp.reset(); } catch (Throwable ignored) {}
            try { oldMp.release(); } catch (Throwable ignored) {}
        }
        if (old != null) {
            try { old.pause(); } catch (Throwable ignored) {}
            try { old.flush(); } catch (Throwable ignored) {}
            try { old.stop(); } catch (Throwable ignored) {}
            try { old.release(); } catch (Throwable ignored) {}
        }
        if (oldStream != null && oldStream != Thread.currentThread()) {
            try { oldStream.interrupt(); } catch (Throwable ignored) {}
        }
    }
}
