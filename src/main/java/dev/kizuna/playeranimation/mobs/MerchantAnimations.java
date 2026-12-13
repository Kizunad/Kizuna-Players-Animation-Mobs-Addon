package dev.kizuna.playeranimation.mobs;

import net.minecraft.world.entity.LivingEntity;

/**
 * 商人递货的公开调用口（REUSE-FIX A6）：一手托货往前递、另一手接钱揣进钱袋，进入 0.40 s 后在 loop_region 里一直循环，
 * 由宿主停。村民、流浪商人的交易窗口开关由本附属自己接（MerchantInteractionMixin）；商人附属的自定义商人在打开、
 * 关上自己的交易界面时调 {@link #offer} / {@link #withdraw}。只能在服务端线程调用。
 */
public final class MerchantAnimations {
    /** PA 剪辑 ID。 */
    public static final String HAND_OVER = MobAnimationSelection.MERCHANT_HAND_OVER.id();

    private MerchantAnimations() {
    }

    /** 开始递货：资源自带的循环段一直播到 {@link #withdraw}。返回请求 ID。 */
    public static String offer(LivingEntity merchant) {
        return MobAnimationServer.play(merchant, HAND_OVER);
    }

    /** 收手：停掉递货，回到自动层。 */
    public static String withdraw(LivingEntity merchant) {
        return MobAnimationServer.stop(merchant, HAND_OVER);
    }
}
