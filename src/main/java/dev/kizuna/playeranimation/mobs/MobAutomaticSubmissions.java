package dev.kizuna.playeranimation.mobs;

import java.util.HashMap;
import java.util.Map;
import java.util.function.IntPredicate;

/** 记住每个实体上一次交给 PA 的自动层状态；状态没变就不再提交，省掉每 tick 一轮请求和回执的编解码。 */
final class MobAutomaticSubmissions {
    /**
     * 状态一直不变时隔这么多 tick 仍提交一次。PA 会在资源重载等时刻清空播放表，
     * 附属只能通过字节入口提交、查不到 PA 是否还留着这一层，靠这次重发补回来。
     */
    static final int REFRESH_TICKS = 20;

    record State(String base, String action, float progress, boolean leftHanded) { }

    /** delay：同一状态隔多少 tick 再交。收下了是 REFRESH_TICKS；被拒是退避间隔。 */
    private record Submitted(Object entity, State state, long tick, int delay, boolean rejected) { }

    private final Map<Integer, Submitted> submitted = new HashMap<>();

    /** 把一个状态交给 PA；PA 收下返回 true。 */
    interface Sender {
        boolean send(int entityId, State state);
    }

    /**
     * 状态变了或到了间隔就交给 sender。PA 收下才记成已发，隔 REFRESH_TICKS 再补一次；
     * 拒收（几何还没注册、正在重载、实体还没加载）先下一 tick 再交，还被拒就按 1、2、4… tick 退避，
     * 最长到 REFRESH_TICKS，不每 tick 刷一轮请求和错误日志。状态一变立刻交。
     */
    void submit(int entityId, Object entity, State state, long tick, Sender sender) {
        Submitted last = submitted.get(entityId);
        // 实体 ID 会复用：同一个 ID 换了实体对象，PA 那边的旧层已随卸载清掉，必须重新提交。
        boolean same = last != null && last.entity() == entity && last.state().equals(state);
        if (same && tick - last.tick() < last.delay()) {
            return;
        }
        if (sender.send(entityId, state)) {
            submitted.put(entityId, new Submitted(entity, state, tick, REFRESH_TICKS, false));
            return;
        }
        int delay = 1;
        if (same && last.rejected()) {
            delay = Math.min(last.delay() * 2, REFRESH_TICKS);
        }
        submitted.put(entityId, new Submitted(entity, state, tick, delay, true));
    }

    void forget(int entityId) {
        submitted.remove(entityId);
    }

    void retain(IntPredicate loaded) {
        submitted.keySet().removeIf(id -> !loaded.test(id));
    }

    void clear() {
        submitted.clear();
    }
}
