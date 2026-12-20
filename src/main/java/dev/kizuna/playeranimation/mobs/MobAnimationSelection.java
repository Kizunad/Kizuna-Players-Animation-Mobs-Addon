package dev.kizuna.playeranimation.mobs;

/** 纯状态到 PA 片段的映射；不读取世界，也不发送网络请求。 */
public final class MobAnimationSelection {
    public static final float MOVING_THRESHOLD = 0.01f;
    public static final float RUNNING_THRESHOLD = 0.65f;

    public enum Posture { STANDING, SNEAKING, SWIMMING, RIDING, SLEEPING, CLIMBING }
    public enum Activity {
        NONE, ATTACK, SPEAR, AXE_READY, CROSSBOW_CHARGE, CROSSBOW_HOLD, BOW, SKELETON_BOW,
        CAST_FANGS, CAST_SUMMON, CAST_WOLOLO, CAST_MIRROR, CAST_BLIND, DRINK, TRADE, HURT
    }

    /**
     * 「进入段 + 循环段」的专属剪辑：进入段从站姿起只播一遍，之后在 loop_region 里回绕（秒，同 PA 索引）。
     * 唤魔者、幻术师施法按原版法术各一段，卫道士举斧、商人递货各一段，都不借玩家或别的生物的片段。
     */
    public record HoldClip(String id, float enterSeconds, float loopSeconds) {
        public float totalSeconds() {
            return enterSeconds + loopSeconds;
        }
    }

    public static final HoldClip EVOKER_FANGS = new HoldClip("illager_evoker_fangs", 0.40f, 2.00f);
    public static final HoldClip EVOKER_SUMMON = new HoldClip("illager_evoker_summon", 0.40f, 2.00f);
    public static final HoldClip EVOKER_WOLOLO = new HoldClip("illager_evoker_wololo", 0.40f, 2.00f);
    public static final HoldClip ILLUSIONER_MIRROR = new HoldClip("illager_illusioner_mirror", 0.55f, 2.00f);
    public static final HoldClip ILLUSIONER_BLIND = new HoldClip("illager_illusioner_blind", 0.40f, 2.00f);
    public static final HoldClip VINDICATOR_AXE_READY = new HoldClip("illager_vindicator_axe_ready", 0.60f, 2.00f);
    public static final HoldClip MERCHANT_HAND_OVER = new HoldClip("merchant_hand_over", 0.40f, 2.40f);
    private static final float TICKS_PER_SECOND = 20;

    /** 原版法术编号（SpellcasterIllager.IllagerSpell 的 id，客户端由同步数据读出）对应的施法动作。 */
    public static Activity spell(int spellId, boolean illusioner) {
        return switch (spellId) {
            case 1 -> Activity.CAST_SUMMON;
            case 2 -> Activity.CAST_FANGS;
            case 3 -> Activity.CAST_WOLOLO;
            case 4 -> Activity.CAST_MIRROR;
            case 5 -> Activity.CAST_BLIND;
            // 举着手却还没同步到法术编号的那一两 tick：按施法者认它最常放的那一种。
            default -> illusioner ? Activity.CAST_MIRROR : Activity.CAST_FANGS;
        };
    }

    /** 保持类剪辑的归一化进度：进入段播一遍，之后在循环段里按真实时间回绕。 */
    public static float holdProgress(int elapsedTicks, HoldClip clip) {
        float seconds = Math.max(0, elapsedTicks) / TICKS_PER_SECOND;
        if (seconds > clip.enterSeconds()) {
            seconds = clip.enterSeconds() + (seconds - clip.enterSeconds()) % clip.loopSeconds();
        }
        return seconds / clip.totalSeconds();
    }

    /** 骷髅拉弓放箭 skeleton_bow_shot 的时间点（秒）：拉满后在 1.0–1.6 循环，1.6 放箭，1.9 收完。 */
    private static final float BOW_FULL_SECONDS = 1.0f;
    private static final float BOW_RELEASE_SECONDS = 1.6f;
    private static final float BOW_TOTAL_SECONDS = 1.9f;
    /** 拉满弓要的 tick；没拉满就停的不算放箭。 */
    public static final int BOW_FULL_TICKS = 20;
    /** 放箭那一段占的 tick。 */
    public static final int BOW_RELEASE_TICKS = 6;

    /** 骷髅拉弓第几 tick 的归一化进度，分母是整段剪辑。 */
    public static float skeletonDrawProgress(int usedTicks) {
        float seconds = Math.max(0, usedTicks) / TICKS_PER_SECOND;
        if (seconds > BOW_FULL_SECONDS) {
            seconds = BOW_FULL_SECONDS
                    + (seconds - BOW_FULL_SECONDS) % (BOW_RELEASE_SECONDS - BOW_FULL_SECONDS);
        }
        return seconds / BOW_TOTAL_SECONDS;
    }

    /** 箭离手后第几 tick 的归一化进度。 */
    public static float skeletonReleaseProgress(int sinceRelease) {
        float seconds = BOW_RELEASE_SECONDS + Math.max(0, sinceRelease) / TICKS_PER_SECOND;
        return Math.min(1, seconds / BOW_TOTAL_SECONDS);
    }

    /** 保持类动作对应的剪辑；其余动作返回 null。 */
    public static HoldClip holdClip(Activity activity) {
        return switch (activity) {
            case CAST_FANGS -> EVOKER_FANGS;
            case CAST_SUMMON -> EVOKER_SUMMON;
            case CAST_WOLOLO -> EVOKER_WOLOLO;
            case CAST_MIRROR -> ILLUSIONER_MIRROR;
            case CAST_BLIND -> ILLUSIONER_BLIND;
            case AXE_READY -> VINDICATOR_AXE_READY;
            case TRADE -> MERCHANT_HAND_OVER;
            default -> null;
        };
    }
    public enum ActionHand { MAIN, OFF }
    public enum Gait { NATURAL, SPRINTING }
    public record Motion(Posture posture, float limbSpeed, Gait gait) { }
    public record Clips(String base, String action) { }

    public static Clips select(Motion motion, Activity activity, ActionHand hand) {
        // 动作与移动分别选择，施法、喝药或挥砍时仍能保留下身移动。
        String action = switch (activity) {
            // 矛由 PA 按本帧使用与挥手状态采样，自动层只继续提供下身姿态。
            case NONE, SPEAR -> "";
            case ATTACK -> "attack_main";
            case AXE_READY, CAST_FANGS, CAST_SUMMON, CAST_WOLOLO, CAST_MIRROR, CAST_BLIND, TRADE ->
                    holdClip(activity).id();
            case CROSSBOW_CHARGE -> "crossbow_charge";
            case CROSSBOW_HOLD -> "crossbow_hold";
            case BOW -> "bow_draw";
            case SKELETON_BOW -> "skeleton_bow_shot";
            case DRINK -> "drink";
            case HURT -> "block_one_hand_hit";
        };
        String handedAction = action;
        if (hand == ActionHand.OFF && activity == Activity.ATTACK) {
            handedAction = "attack_off";
        } else if (hand == ActionHand.OFF && (activity == Activity.DRINK
                || activity == Activity.CROSSBOW_CHARGE || activity == Activity.CROSSBOW_HOLD
                || activity == Activity.BOW || activity == Activity.SKELETON_BOW)) {
            handedAction = action + "_off";
        }
        return new Clips(base(motion), handedAction);
    }

    private static String base(Motion motion) {
        // 骑乘、游泳等原版状态先于速度判断；普通待机借用已交付的架势呼吸循环。
        float speed = motion.limbSpeed();
        return switch (motion.posture()) {
            case RIDING -> "ride";
            case SWIMMING -> "swim";
            case SLEEPING -> "sleep";
            case CLIMBING -> "climb";
            case SNEAKING -> {
                if (speed > MOVING_THRESHOLD) {
                    yield "sneak_walk";
                }
                yield "sneak";
            }
            case STANDING -> {
                if (speed <= MOVING_THRESHOLD) {
                    yield "stance_idle";
                }
                if (motion.gait() == Gait.SPRINTING || speed >= RUNNING_THRESHOLD) {
                    yield "run";
                }
                yield "walk";
            }
        };
    }

    private MobAnimationSelection() {
        // 静态映射不保存实体状态。
    }
}
