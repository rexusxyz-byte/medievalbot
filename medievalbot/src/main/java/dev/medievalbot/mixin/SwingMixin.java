package dev.medievalbot.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Mannequin tidak memajukan animasi ayunan tangannya sendiri, jadi dijalankan di sini. */
@Mixin(LivingEntity.class)
public abstract class SwingMixin {
    @Shadow
    protected abstract void updateSwingTime();

    @Inject(method = "tick", at = @At("TAIL"))
    private void medievalbot$swing(CallbackInfo ci) {
        if ((Object) this instanceof Mannequin) updateSwingTime();
    }
}
