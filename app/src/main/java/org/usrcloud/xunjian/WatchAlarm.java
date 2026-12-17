package org.usrcloud.xunjian;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;

/**
 * 后台巡检的系统闹钟。【v0.40.15 新增】
 *
 * <p>原来的周期巡检挂在进程内的 ScheduledExecutorService 上。真机日志证明：
 * 进程和前台服务都活着，但息屏后 20 分钟没有一拍 —— 线程被系统冻住，
 * 定时器自然不会走。系统闹钟是 OS 级定时器，Doze 下用
 * setExactAndAllowWhileIdle 也能把设备叫醒；闹钟响时再持一段唤醒锁，
 * 保证这一轮 40 秒的巡检能跑完，不会被再次冻住。
 *
 * <p>代次（gen）随闹钟一起传：停监控/改间隔会 +1 并注销旧闹钟，
 * 旧闹钟即使已经派发到 Receiver，比对代次后也会被丢弃，不会多跑一轮。
 */
public final class WatchAlarm {

    public static final String ACTION_TICK = "org.usrcloud.xunjian.WATCH_TICK";
    public static final String EXTRA_GEN = "gen";
    /** 【v0.40.17】这一拍的计划时刻（墙上毫秒），用于下一拍按计划推进、不累计漂移。 */
    public static final String EXTRA_AT = "plan_at";
    private static final int REQ_TICK = 9020;
    /** 一轮巡检最长给 10 分钟唤醒锁；正常 40 秒，超时是异常兜底。 */
    private static final long WAKE_TIMEOUT_MS = 10 * 60 * 1000L;

    private WatchAlarm() {
    }

    /** 挂下一拍。返回是否挂成功（失败时日志里留痕，界面照常显示已开启）。 */
    public static boolean arm(Context ctx, long atMs, long planAtMs, int gen) {
        if (ctx == null) {
            Core.log("[监控] 闹钟未挂：应用上下文为空");
            return false;
        }
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                Core.log("[监控] 闹钟未挂：系统没有 AlarmManager");
                return false;
            }
            boolean exact = true;
            if (Build.VERSION.SDK_INT >= 31) {
                exact = am.canScheduleExactAlarms();
            }
            int mode = WatchAlarmClock.mode(Build.VERSION.SDK_INT, exact);
            if (mode == WatchAlarmClock.MODE_EXACT) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, tick(ctx, gen, planAtMs));
            } else if (mode == WatchAlarmClock.MODE_IDLE) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, tick(ctx, gen, planAtMs));
            } else {
                /* Android 5.x 没有 allowWhileIdle 系列（API 23 才有），直接调会
                   NoSuchMethodError 被 catch 吞掉，闹钟挂不上 —— 必须退回 set()。 */
                am.set(AlarmManager.RTC_WAKEUP, atMs, tick(ctx, gen, planAtMs));
            }
            /* 日志写「计划时刻」：atMs 提前了 3 秒是为了躲厂商对齐，用户看到的
               下一拍时刻应是计划点，不是提前量。 */
            Core.log("[监控] 下一拍已挂到 " + new java.text.SimpleDateFormat(
                    "HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date(planAtMs))
                    + WatchAlarmClock.modeText(mode));
            return true;
        } catch (Throwable t) {
            Core.log("[监控] 挂闹钟失败: " + t);
            return false;
        }
    }

    /** 注销闹钟。PendingIntent 的 requestCode/action 必须与 arm 完全一致。 */
    public static void cancel(Context ctx) {
        if (ctx == null) return;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(tick(ctx, 0, 0L));
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent tick(Context ctx, int gen, long planAtMs) {
        Intent it = new Intent(ctx, WatchAlarmReceiver.class);
        it.setAction(ACTION_TICK);
        it.putExtra(EXTRA_GEN, gen);
        it.putExtra(EXTRA_AT, planAtMs);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, REQ_TICK, it, flags);
    }

    /** 闹钟响时持锁，跑完一轮后必须释放。带超时，异常时系统也会自动放开。 */
    public static PowerManager.WakeLock acquire(Context ctx) {
        if (ctx == null) return null;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return null;
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "xunjian:watch-scan");
            wl.acquire(WAKE_TIMEOUT_MS);
            return wl;
        } catch (Throwable t) {
            Core.log("[监控] 获取唤醒锁失败: " + t);
            return null;
        }
    }

    public static void release(PowerManager.WakeLock wl) {
        if (wl == null) return;
        try {
            if (wl.isHeld()) wl.release();
        } catch (Throwable ignored) {
        }
    }
}
