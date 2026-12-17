package org.usrcloud.xunjian;

/**
 * 后台巡检闹钟的两个**纯函数**。【v0.40.15 新增】
 *
 * <p>为什么要单独抽出来：用户报「后台偶发性停止周期巡检」。抓真机日志确认
 * 进程和前台服务都活着（12:12 起没被杀），但 19:46→20:06 整整 20 分钟
 * 没有巡检，回前台才补跑 —— 根因是原来的 ScheduledExecutorService 跑在
 * 进程内，息屏深度休眠时被冻结，系统不会为它唤醒 CPU。改成系统闹钟后，
 * 「下一拍挂到哪个时刻」「能不能用精确闹钟」这两件事直接决定会不会再停，
 * 所以放进零依赖类，让 jwatchalarmtest 能把边界逐条钉死。
 */
public final class WatchAlarmClock {

    /** 挂闹钟的最小延迟：和 ScanClock.MIN_GAP_SEC 一致，避免连着打平台。 */
    public static final long MIN_DELAY_SEC = 30;

    /**
     * 【v0.40.17】提前挂闹钟的提前量（毫秒）。
     *
     * <p>真机日志（小米 HyperOS 3 / Android 17）：系统把闹钟对齐到 5 分钟网格
     * （elapsedRealtime 的 300000ms 整数倍）。请求 18:01:53.571 → 实际 18:02:52.2
     * （下一网格）；请求 18:17:52.910（比网格晚 0.7 秒）→ 实际 18:22:52.2
     * （再下一个网格，晚 5 分钟）。所以把提交给系统的时刻提前 3 秒：
     * 落在目标网格之前，系统对齐时正好落到目标时刻，而不是下一格。
     * 没有对齐机制的机型上只是早触发 3 秒，且下一拍按计划时刻推进、不会累积漂移。
     */
    public static final long LEAD_MS = 3000L;

    /** 三种挂法。文案和分支都按这个走，别让日志说的和实际做的不一样。 */
    public static final int MODE_EXACT = 0;   // setExactAndAllowWhileIdle（API 23+ 且已授权）
    public static final int MODE_IDLE = 1;    // setAndAllowWhileIdle（API 23+，没授权精确闹钟）
    public static final int MODE_PLAIN = 2;   // set（API 21/22：没有 allowWhileIdle 系列方法）

    private WatchAlarmClock() {
    }

    /**
     * 这一拍用哪种闹钟。
     *
     * <p>API 21/22 必须走 {@code set()}：{@code setAndAllowWhileIdle} 是 API 23 才有的方法，
     * 在这两个版本上直接调会 NoSuchMethodError，异常被 catch 后闹钟根本挂不上，
     * 巡检就彻底没有下一拍了。
     */
    public static int mode(int sdkInt, boolean permitted) {
        if (canUseExact(sdkInt, permitted)) return MODE_EXACT;
        return sdkInt >= 23 ? MODE_IDLE : MODE_PLAIN;
    }

    /** 日志里写的挂法，必须与 {@link #mode} 同源。 */
    public static String modeText(int mode) {
        if (mode == MODE_EXACT) return "（精确闹钟）";
        if (mode == MODE_IDLE) return "（省电闹钟，可能被系统延后几分钟）";
        return "（普通闹钟，Android 5.x 不具备待机唤醒）";
    }

    /**
     * 进程被闹钟拉起后，接受闹钟携带的代次。
     *
     * <p>静态字段在冷启动时是初值 0，而闹钟携带的代次一定 ≥1。不收养的话，
     * {@code onAlarmTick} 会把这一拍当成「旧闹钟」丢弃，而且它是链条的最后一环 ——
     * 丢了就再也没有下一拍，比原来的定时器停摆更彻底。
     *
     * <p>只在 {@code schedGen == 0} 时收养：运行中的进程代次至少是 1，
     * 真正的旧闹钟（代次比当前小）仍然会被拒掉。
     */
    public static int adoptGen(int alarmGen, int schedGen) {
        if (schedGen == 0 && alarmGen > 0) return alarmGen;
        return schedGen;
    }

    /** 这一拍要不要跑：开关开着，且代次与当前链一致。 */
    public static boolean acceptTick(boolean enabled, int alarmGen, int schedGen) {
        return enabled && alarmGen > 0 && alarmGen == schedGen;
    }

    /**
     * 下一拍的绝对时刻（墙上时间毫秒）。
     *
     * @param nowMs    当前墙上时间
     * @param delaySec 距现在多少秒；小于 {@link #MIN_DELAY_SEC} 按 30 秒算
     * @return nowMs + max(30, delaySec) 秒；溢出时退回 30 秒后
     */
    public static long nextAtMs(long nowMs, long delaySec) {
        long d = delaySec < MIN_DELAY_SEC ? MIN_DELAY_SEC : delaySec;
        long delta = d * 1000L;
        if (delta < 0 || nowMs > Long.MAX_VALUE - delta) {
            return nowMs + MIN_DELAY_SEC * 1000L;
        }
        return nowMs + delta;
    }

    /**
     * 【v0.40.17】实际提交给 AlarmManager 的时刻：比计划时刻提前 {@link #LEAD_MS}。
     *
     * <p>计划时刻离现在不足一个提前量时（刚启动的首拍 30 秒、跑超后的 30 秒保底），
     * 不再往前挪，直接按计划时刻挂，避免把闹钟挂到过去。
     */
    public static long armAtMs(long planAtMs, long nowMs) {
        if (planAtMs - nowMs <= LEAD_MS) return planAtMs;
        return planAtMs - LEAD_MS;
    }

    /**
     * 能不能用精确闹钟。
     *
     * <p>Android 5.x 没有 setExactAndAllowWhileIdle；Android 12+ 起精确闹钟
     * 需要用户授权（canScheduleExactAlarms），没授权时用省电闹钟兜底 ——
     * 省电闹钟同样能在 Doze 下唤醒，只是时刻不那么准，对 15 分钟周期够用。
     */
    public static boolean canUseExact(int sdkInt, boolean permitted) {
        return sdkInt >= 23 && permitted;
    }
}
