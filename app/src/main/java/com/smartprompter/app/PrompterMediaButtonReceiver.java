package com.smartprompter.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.view.KeyEvent;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.media.session.MediaButtonReceiver;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * 蓝牙媒体按键广播接收器与 AVRCP 队列/状态辅助类：
 * 1. 为 MediaSession 暴露 3 项队列与正时长元数据，确保 ColorOS / Android 16 蓝牙栈下发“下一首/上一首”
 * 2. 将系统回落的 ACTION_MEDIA_BUTTON 广播直接安全转发给当前活跃的 MediaSessionCompat
 */
public class PrompterMediaButtonReceiver extends BroadcastReceiver {

    private static final long ACTIVE_QUEUE_ITEM_ID = 1L;
    private static final long VIRTUAL_DURATION_MS = 3600_000L;
    private static final long PLAYING_POSITION_MS = 10_000L;
    private static final String MEDIA_CHANNEL_ID = "prompter_media_control";
    static final int MEDIA_NOTIFICATION_ID = 1003;

    private static WeakReference<MediaSessionCompat> activeSessionRef = new WeakReference<>(null);

    public static synchronized void registerActiveSession(MediaSessionCompat session) {
        activeSessionRef = new WeakReference<>(session);
    }

    public static synchronized MediaSessionCompat getActiveSession() {
        return activeSessionRef.get();
    }

    public static synchronized void unregisterActiveSession(MediaSessionCompat session) {
        MediaSessionCompat cur = activeSessionRef.get();
        if (cur == null || cur == session) {
            activeSessionRef = new WeakReference<>(null);
        }
    }

    public static void configureSessionMetadataAndQueue(Context context, MediaSessionCompat session, int requestCode, String title) {
        if (session == null) return;
        String safeTitle = (title == null || title.isEmpty()) ? "智能提词器" : title;

        MediaMetadataCompat metadata = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, safeTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "蓝牙提词遥控")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, VIRTUAL_DURATION_MS)
                .putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, 2L)
                .putLong(MediaMetadataCompat.METADATA_KEY_NUM_TRACKS, 3L)
                .build();
        session.setMetadata(metadata);

        List<MediaSessionCompat.QueueItem> queue = new ArrayList<>(3);
        queue.add(new MediaSessionCompat.QueueItem(
                new MediaDescriptionCompat.Builder()
                        .setMediaId("prev_segment")
                        .setTitle("上一段")
                        .build(), 0L));
        queue.add(new MediaSessionCompat.QueueItem(
                new MediaDescriptionCompat.Builder()
                        .setMediaId("current_segment")
                        .setTitle(safeTitle)
                        .build(), ACTIVE_QUEUE_ITEM_ID));
        queue.add(new MediaSessionCompat.QueueItem(
                new MediaDescriptionCompat.Builder()
                        .setMediaId("next_segment")
                        .setTitle("下一段")
                        .build(), 2L));
        session.setQueue(queue);
        session.setQueueTitle(safeTitle);

        Intent mbIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        mbIntent.setClass(context, PrompterMediaButtonReceiver.class);
        int mbFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? (PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent mbPi = PendingIntent.getBroadcast(context, requestCode, mbIntent, mbFlags);
        session.setMediaButtonReceiver(mbPi);
    }

    public static PlaybackStateCompat buildPlaybackState(int state) {
        boolean active = (state == PlaybackStateCompat.STATE_PLAYING || state == PlaybackStateCompat.STATE_PAUSED);
        long position = active ? PLAYING_POSITION_MS : 0L;
        float speed = (state == PlaybackStateCompat.STATE_PLAYING) ? 1.0f : 0.0f;
        return new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY
                        | PlaybackStateCompat.ACTION_PAUSE
                        | PlaybackStateCompat.ACTION_PLAY_PAUSE
                        | PlaybackStateCompat.ACTION_STOP
                        | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                        | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM
                        | PlaybackStateCompat.ACTION_FAST_FORWARD
                        | PlaybackStateCompat.ACTION_REWIND
                        | PlaybackStateCompat.ACTION_SEEK_TO)
                .setActiveQueueItemId(ACTIVE_QUEUE_ITEM_ID)
                .setState(state, position, speed)
                .build();
    }

    public static boolean isNotificationPermissionGranted(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true;
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static PendingIntent buildMediaKeyPendingIntent(Context context, int requestCode, int keyCode) {
        Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        intent.setClass(context, PrompterMediaButtonReceiver.class);
        intent.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }

    public static Notification buildMediaControlNotification(Context context, MediaSessionCompat session, boolean playing, String title) {
        if (context == null || session == null) return null;
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        MEDIA_CHANNEL_ID, "提词器蓝牙遥控", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            String safeTitle = (title == null || title.isEmpty()) ? "智能提词器" : title;
            PendingIntent prevPi = buildMediaKeyPendingIntent(context, 101, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            PendingIntent playPausePi = buildMediaKeyPendingIntent(context, 102, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            PendingIntent nextPi = buildMediaKeyPendingIntent(context, 103, KeyEvent.KEYCODE_MEDIA_NEXT);

            return new NotificationCompat.Builder(context, MEDIA_CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(safeTitle)
                    .setContentText(playing ? "正在提词 · 单击耳机暂停 / 双击回退" : "已暂停 · 单击耳机继续 / 双击回退")
                    .setOngoing(true)
                    .setSilent(true)
                    .setOnlyAlertOnce(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .addAction(android.R.drawable.ic_media_previous, "回退", prevPi)
                    .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                            playing ? "暂停" : "播放", playPausePi)
                    .addAction(android.R.drawable.ic_media_next, "回退", nextPi)
                    .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                            .setMediaSession(session.getSessionToken())
                            .setShowActionsInCompactView(0, 1, 2))
                    .build();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void showMediaControlNotification(Context context, MediaSessionCompat session, boolean playing, String title) {
        if (context == null || session == null) return;
        try {
            Intent svc = new Intent(context, PrompterMediaService.class);
            svc.setAction(PrompterMediaService.ACTION_UPDATE);
            svc.putExtra(PrompterMediaService.EXTRA_PLAYING, playing);
            svc.putExtra(PrompterMediaService.EXTRA_TITLE, title);
            ContextCompat.startForegroundService(context, svc);
            return;
        } catch (Throwable ignored) {}
        if (!isNotificationPermissionGranted(context)) return;
        try {
            Notification n = buildMediaControlNotification(context, session, playing, title);
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (n != null && nm != null) {
                nm.notify(MEDIA_NOTIFICATION_ID, n);
            }
        } catch (Throwable ignored) {}
    }

    public static void cancelMediaControlNotification(Context context) {
        if (context == null) return;
        try {
            context.stopService(new Intent(context, PrompterMediaService.class));
        } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(MEDIA_NOTIFICATION_ID);
            }
        } catch (Throwable ignored) {}
    }

    public static boolean isPlayPauseKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_HEADSETHOOK
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY
                || keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE
                || keyCode == KeyEvent.KEYCODE_MEDIA_STOP;
    }

    public static boolean isSkipRewindKey(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT
                || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return keyCode == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD
                    || keyCode == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD
                    || keyCode == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD
                    || keyCode == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD;
        }
        return false;
    }

    public static String describeSkipSource(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
            return "耳机上一首";
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && (keyCode == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD
                || keyCode == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD)) {
            return "耳机上一首";
        }
        return "耳机下一首";
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) {
            return;
        }
        KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (event != null) {
            PrompterLogger.logEvent(context, "MediaButtonReceiver key=" + KeyEvent.keyCodeToString(event.getKeyCode())
                    + " action=" + event.getAction() + " repeat=" + event.getRepeatCount());
        }
        MediaSessionCompat session;
        synchronized (PrompterMediaButtonReceiver.class) {
            session = activeSessionRef.get();
        }
        if (session != null && session.isActive()) {
            try {
                MediaButtonReceiver.handleIntent(session, intent);
            } catch (Throwable t) {
                PrompterLogger.logEvent(context, "MediaButtonReceiver forward err: " + t.getMessage());
            }
        }
    }
}
