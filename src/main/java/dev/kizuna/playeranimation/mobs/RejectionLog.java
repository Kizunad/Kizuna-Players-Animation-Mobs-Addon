package dev.kizuna.playeranimation.mobs;

import java.util.HashSet;
import java.util.Set;

/**
 * PA 拒收请求的错误日志只记第一次：几何没注册、实体没加载这类原因会每 tick 重复，
 * 照记会刷满日志。只在客户端主线程用。
 */
final class RejectionLog {
    /** 记过的键超过这么多就整份清掉重来：实体 ID 会一直增长，不能无限攒。 */
    static final int MAX_KEYS = 4096;
    private final Set<String> logged = new HashSet<>();

    /** 这个键是不是第一次出现；是就该记日志。 */
    boolean first(String key) {
        if (logged.size() >= MAX_KEYS) {
            logged.clear();
        }
        return logged.add(key);
    }

    void clear() {
        logged.clear();
    }
}
