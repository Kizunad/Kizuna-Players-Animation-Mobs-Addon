package dev.kizuna.playeranimation.mobs;

import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Activity;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.ActionHand;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Motion;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Gait;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Posture;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Automatic;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Clear;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Stop;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.SwingAnimationType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.monster.illager.AbstractIllager;
import net.minecraft.world.entity.monster.illager.Illusioner;
import net.minecraft.world.entity.monster.illager.SpellcasterIllager;
import dev.kizuna.playeranimation.mobs.mixin.SpellcasterIllagerAccess;
import net.minecraft.world.entity.npc.villager.AbstractVillager;

/** 观察客户端已有实体字段，只向本地 PA 字节入口提交自动层。 */
final class MobAutomaticAnimations {
    private static final float SWING_END = 0.6f;
    private static final float HELD_ITEM_PROGRESS = 1;
    private static final int HURT_TICKS = 10;
    private static final int DRINK_TICKS = 32;
    private static final int CHARGE_TICKS = 25;
    private static final int BOW_TICKS = 38;
    private static final String SEATED_PREFIX = "campfire_";
    private final Map<Integer, ActionClock> clocks = new HashMap<>();
    // 服务端正在给哪些生物播火边的片段（坐、烤火、抱袖、起身）：挨打时它们由快版起身接，不叠站着的受击动作。
    private final Map<Integer, String> seated = new HashMap<>();
    private final MobAutomaticSubmissions submissions = new MobAutomaticSubmissions();
    private ClientLevel world;
    private long ticks;

    private record ActionClock(Activity activity, int startedAt) { }

    void tick(Minecraft client) {
        // 世界切换后实体 ID 可复用，自动状态不能跨世界保存。
        if (world != client.level) {
            clocks.clear();
            submissions.clear();
            seated.clear();
            world = client.level;
        }
        if (world == null || client.isPaused()) {
            return;
        }
        ticks++;
        clocks.keySet().removeIf(id -> world.getEntity(id) == null);
        seated.keySet().removeIf(id -> world.getEntity(id) == null);
        submissions.retain(id -> world.getEntity(id) != null);
        for (var entity : world.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && MobGeometryAssets.supports(living.getType())) {
                update(living);
            }
        }
    }

    void reset() {
        // 资源重载会清理 PA 播放器，下个 tick 从现存实体重新建立自动层。
        clocks.clear();
        submissions.clear();
        seated.clear();
    }

    void observe(EntityAnimationRequest request) {
        // 只记服务端发来的显式片段：火边的片段起播时记下，停的正是它或全停时撤掉。
        if (request.hasPlay()) {
            var play = request.getPlay();
            if (play.getAnimationId().startsWith(SEATED_PREFIX)) {
                seated.put(play.getEntityId(), play.getAnimationId());
            }
        } else if (request.hasStop()) {
            Stop stop = request.getStop();
            if (stop.getAll() || stop.getAnimationId().equals(seated.get(stop.getEntityId()))) {
                seated.remove(stop.getEntityId());
            }
        }
    }

    private void update(LivingEntity entity) {
        // 死亡交由原版整体倒地变换，移除自动与显式动作，避免死亡后残留挥砍。
        int entityId = entity.getId();
        if (!entity.isAlive()) {
            submissions.forget(entityId);
            if (clocks.remove(entityId) != null) {
                Clear clear = Clear.newBuilder().setEntityId(entityId).build();
                MobAnimationClient.exchange(EntityAnimationRequest.newBuilder().setClear(clear).build());
            }
            return;
        }
        Activity activity = shown(entity);
        ActionClock clock = clocks.get(entityId);
        if (clock == null || clock.activity() != activity) {
            clock = new ActionClock(activity, entity.tickCount);
            clocks.put(entityId, clock);
        }
        Gait gait = entity.isSprinting() ? Gait.SPRINTING : Gait.NATURAL;
        Motion motion = new Motion(posture(entity), entity.walkAnimation.speed(), gait);
        ActionHand hand = ActionHand.MAIN;
        if (entity.getUsedItemHand() == InteractionHand.OFF_HAND
                || activity == Activity.ATTACK && entity.swingingArm == InteractionHand.OFF_HAND) {
            hand = ActionHand.OFF;
        }
        var clips = MobAnimationSelection.select(motion, activity, hand);
        float progress = progress(entity, clock);
        // 站着不动、匀速走路时每 tick 都是同一个状态，PA 已经在播，不必再提交。
        var state = new MobAutomaticSubmissions.State(clips.base(), clips.action(), progress,
                entity.getMainArm() == HumanoidArm.LEFT);
        submissions.submit(entityId, entity, state, ticks, MobAutomaticAnimations::send);
    }

    private Activity shown(LivingEntity entity) {
        // 火边的生物挨打由服务端的快版起身接，不叠站着的受击动作。
        Activity observed = activity(entity);
        if (observed == Activity.HURT && seated.containsKey(entity.getId())) {
            return Activity.NONE;
        }
        return observed;
    }

    private static boolean send(int entityId, MobAutomaticSubmissions.State state) {
        Automatic automatic = Automatic.newBuilder()
                .setEntityId(entityId)
                .setBaseAnimationId(state.base())
                .setActionAnimationId(state.action())
                .setActionProgress(state.progress())
                .build();
        return MobAnimationClient.exchange(EntityAnimationRequest.newBuilder().setAutomatic(automatic).build());
    }

    static Activity activity(LivingEntity entity) {
        // 真实挥手优先于持斧待机；服务端显式功法在 PA 内部独立叠在自动层之上。
        if (entity.hurtTime > 0) {
            return Activity.HURT;
        }
        if (entity.swinging) {
            // 原版未指定挥手侧时使用主手，与渲染状态的物理手臂选择保持一致。
            InteractionHand swingHand = InteractionHand.MAIN_HAND;
            if (entity.swingingArm == InteractionHand.OFF_HAND) {
                swingHand = InteractionHand.OFF_HAND;
            }
            if (entity.getItemInHand(swingHand).getSwingAnimation().type() == SwingAnimationType.STAB) {
                return Activity.SPEAR;
            }
            return Activity.ATTACK;
        }
        if (entity.isUsingItem() && entity.getUseItem().getUseAnimation() == ItemUseAnimation.SPEAR) {
            return Activity.SPEAR;
        }
        if (entity instanceof Witch witch && witch.isDrinkingPotion()) {
            return Activity.DRINK;
        }
        if (entity instanceof SpellcasterIllager caster && caster.isCastingSpell()) {
            return castingSpell(caster);
        }
        if (entity instanceof AbstractIllager illager) {
            return switch (illager.getArmPose()) {
                case ATTACKING -> Activity.AXE_READY;
                case CROSSBOW_CHARGE -> Activity.CROSSBOW_CHARGE;
                case CROSSBOW_HOLD -> Activity.CROSSBOW_HOLD;
                case BOW_AND_ARROW -> Activity.BOW;
                case SPELLCASTING -> castingSpell(illager);
                default -> Activity.NONE;
            };
        }
        if (entity instanceof AbstractVillager merchant && merchant.getTradingPlayer() != null) {
            return Activity.TRADE;
        }
        return Activity.NONE;
    }

    private static Activity castingSpell(LivingEntity caster) {
        // 法术编号是原版同步给客户端的数据（getCurrentSpell 在客户端也读它）；按法术选唤魔者、幻术师各自的施法动作。
        int spellId = 0;
        if (caster instanceof SpellcasterIllager) {
            spellId = caster.getEntityData().get(SpellcasterIllagerAccess.kpa$spellData());
        }
        return MobAnimationSelection.spell(spellId, caster instanceof Illusioner);
    }

    private static Posture posture(LivingEntity entity) {
        // 原版同步状态决定支撑方式，移动速度只用于站立或潜行下的步态。
        if (entity.isPassenger()) {
            return Posture.RIDING;
        }
        if (entity.isSleeping()) {
            return Posture.SLEEPING;
        }
        if (entity.isVisuallySwimming() && entity.isInWater()) {
            return Posture.SWIMMING;
        }
        if (entity.onClimbable() && !entity.onGround()) {
            return Posture.CLIMBING;
        }
        if (entity.isCrouching()) {
            return Posture.SNEAKING;
        }
        return Posture.STANDING;
    }

    private static float progress(LivingEntity entity, ActionClock clock) {
        // 保持动作取预备段，持续交互重复现有片段；挥砍直接跟随原版挥手游标。
        int elapsed = entity.tickCount - clock.startedAt();
        return switch (clock.activity()) {
            case ATTACK -> entity.getAttackAnim(1) * SWING_END;
            case AXE_READY, CAST_FANGS, CAST_SUMMON, CAST_WOLOLO, CAST_MIRROR, CAST_BLIND, TRADE ->
                    MobAnimationSelection.holdProgress(elapsed, MobAnimationSelection.holdClip(clock.activity()));
            case CROSSBOW_HOLD -> HELD_ITEM_PROGRESS;
            case CROSSBOW_CHARGE -> Math.min(1, (float) elapsed / CHARGE_TICKS);
            case BOW -> Math.min(SWING_END, (float) elapsed / BOW_TICKS);
            case DRINK -> Math.min(1, (float) elapsed / DRINK_TICKS);
            case HURT -> 1 - (float) entity.hurtTime / HURT_TICKS;
            case NONE, SPEAR -> 0;
        };
    }
}
