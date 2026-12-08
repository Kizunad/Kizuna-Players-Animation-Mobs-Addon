package dev.kizuna.playeranimation.mobs;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;

/** 逐帧拍整段显式剪辑的用例族（傀儡、劫掠兽）：同一实体，游标一格一格拨，每格拍两个机位。 */
interface FramedClientCases {
    boolean matches(String name);

    String animation(String name);

    int frames(String name);

    default float progress(String name, int frame) {
        return (float) frame / (frames(name) - 1);
    }

    /** 机位距离倍率（相对通用机位）。 */
    double distance(String name);

    /** 第一个机位：false 为斜 3/4（傀儡），true 为正侧面（四足看腿和身子起伏要侧面）。第二个机位一律正面。 */
    boolean sideView();

    LivingEntity create(Minecraft client, String name);

    static FramedClientCases of(String name) {
        if (GolemClientCases.FRAMED.matches(name)) {
            return GolemClientCases.FRAMED;
        }
        if (RavagerClientCases.FRAMED.matches(name)) {
            return RavagerClientCases.FRAMED;
        }
        return null;
    }
}
