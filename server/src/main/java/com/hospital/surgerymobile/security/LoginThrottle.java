package com.hospital.surgerymobile.security;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 登录/绑定失败节流（进程内）：同一主体（工号/住院号）10 分钟内失败
 * 10 次后锁定 10 分钟，防止口令/身份证后四位在线枚举。
 *
 * <p>手麻口令为无盐 MD5 且弱口令占比高，无节流时可在线爆破任意账号；
 * 患者绑定仅住院号+姓名+身份证后四位，同样需要节流。
 * 多实例部署时应改走网关/共享存储限流，本类为单实例兜底。
 */
public class LoginThrottle {

    static final int MAX_FAILURES = 10;
    static final long WINDOW_MILLIS = 10 * 60 * 1000L;
    static final long LOCK_MILLIS = 10 * 60 * 1000L;
    private static final int MAX_KEYS = 10_000;

    private static final class State {
        int failures;
        long windowStart;
        long lockedUntil;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    public LoginThrottle() {
        this(System::currentTimeMillis);
    }

    LoginThrottle(LongSupplier clock) {
        this.clock = clock;
    }

    /** 已锁定抛 SecurityException（401 口径，不区分账号是否存在）。 */
    public void check(String key) {
        if (key == null || key.isBlank()) return;
        State s = states.get(key);
        if (s != null && clock.getAsLong() < s.lockedUntil) {
            throw new SecurityException("尝试次数过多，请稍后再试");
        }
    }

    public void recordFailure(String key) {
        if (key == null || key.isBlank()) return;
        long now = clock.getAsLong();
        if (states.size() > MAX_KEYS) {
            states.entrySet().removeIf(e -> now >= e.getValue().lockedUntil
                    && now - e.getValue().windowStart > WINDOW_MILLIS);
        }
        State s = states.computeIfAbsent(key, k -> new State());
        synchronized (s) {
            if (now - s.windowStart > WINDOW_MILLIS) {
                s.windowStart = now;
                s.failures = 0;
            }
            s.failures++;
            if (s.failures >= MAX_FAILURES) {
                s.lockedUntil = now + LOCK_MILLIS;
                s.failures = 0;
                s.windowStart = now;
            }
        }
    }

    public void recordSuccess(String key) {
        if (key != null) states.remove(key);
    }
}
