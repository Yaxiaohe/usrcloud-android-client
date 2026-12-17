package org.usrcloud.xunjian;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 系统闹钟的接收端。【v0.40.15 新增】
 *
 * <p>只做两件事：核对代次、交给 Watch 跑一轮。真正的巡检和续拍都在 Watch 里，
 * 这里不碰网络、不做耗时操作，免得触发 ANR。
 */
public class WatchAlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        if (!WatchAlarm.ACTION_TICK.equals(intent.getAction())) return;
        int gen = intent.getIntExtra(WatchAlarm.EXTRA_GEN, -1);
        /* 【v0.40.17】带上这一拍的计划时刻，Watch 按计划推进下一拍（不累计漂移）。 */
        long planAt = intent.getLongExtra(WatchAlarm.EXTRA_AT, 0L);
        android.content.Context app = ctx.getApplicationContext();
        /* 进程若已被系统回收，闹钟会把它拉起来，但静态字段是初始值。
           先恢复落盘的开关/间隔，否则这一拍会被误判成「监控没开」丢掉。 */
        Watch.restoreIfNeeded(app);
        Watch.onAlarmTick(app, gen, planAt);
    }
}
