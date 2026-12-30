package com.smartprompter.app;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.support.v4.media.session.MediaSessionCompat;

/**
 * 轻量前台媒体播放服务（FOREGROUND_SERVICE_MEDIA_PLAYBACK）：
 * 与标准音乐 App 一致，通过 startForeground 挂出带 MediaSession Token 的 MediaStyle 媒体控制卡片，
 * 确保 ColorOS 16 / Android 16 流体云与蓝牙 AVRCP 同时正常路由单击（PAUSE/PLAY）与双击（NEXT/PREVIOUS）。
 * 退出提词或切入后台时立即停止服务，不常驻后台。
 */
public class PrompterMediaService extends Service {

    public static final String ACTION_UPDATE = "com.smartprompter.app.action.UPDATE_MEDIA_NOTIFICATION";
    public static final String ACTION_STOP = "com.smartprompter.app.action.STOP_MEDIA_NOTIFICATION";
    public static final String EXTRA_PLAYING = "extra_playing";
    public static final String EXTRA_TITLE = "extra_title";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        MediaSessionCompat session = PrompterMediaButtonReceiver.getActiveSession();
        if (session == null || !session.isActive()) {
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean playing = intent == null || intent.getBooleanExtra(EXTRA_PLAYING, true);
        String title = intent != null ? intent.getStringExtra(EXTRA_TITLE) : "智能提词器";
        Notification notification = PrompterMediaButtonReceiver.buildMediaControlNotification(
                this, session, playing, title);
        if (notification != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                            PrompterMediaButtonReceiver.MEDIA_NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(PrompterMediaButtonReceiver.MEDIA_NOTIFICATION_ID, notification);
                }
            } catch (Throwable t) {
                PrompterLogger.logEvent(this, "PrompterMediaService startForeground异常: " + t.getMessage());
            }
        }
        return START_NOT_STICKY;
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onDestroy() {
        stopForegroundCompat();
        super.onDestroy();
    }
}
