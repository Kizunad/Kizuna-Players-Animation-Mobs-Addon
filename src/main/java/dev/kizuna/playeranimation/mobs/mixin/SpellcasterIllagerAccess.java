package dev.kizuna.playeranimation.mobs.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.monster.illager.SpellcasterIllager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 施法者正在放哪种法术：原版同步给客户端的法术编号（IllagerSpell 是受保护的嵌套类型，只读编号）。 */
@Mixin(SpellcasterIllager.class)
public interface SpellcasterIllagerAccess {
    @Accessor("DATA_SPELL_CASTING_ID")
    static EntityDataAccessor<Byte> kpa$spellData() {
        throw new AssertionError("由 Mixin 生成");
    }
}
