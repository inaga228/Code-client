package com.clientpvp.mod.mixin;

import com.clientpvp.mod.FreeLook;
import com.clientpvp.mod.KillAura;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Подменяет player.yRot/xRot на серверный угол (KillAura.serverYaw/serverPitch)
 * в момент отправки пакета движения, а после — возвращает клиентский угол обратно.
 *
 * Это ключевой механизм FreeLook:
 *   - Камера на экране видит клиентский угол (FreeLook.cameraYaw)
 *   - Сервер получает угол на врага (KillAura.serverYaw)
 *   - Игрок бьёт врага хотя визуально смотрит в другую сторону
 *
 * В Forge 1.16.5 пакет движения отправляется в
 * ClientPlayerEntity.sendMovementPackets() / sendPosition().
 * Мы инжектируемся в HEAD (перед пакетом) и RETURN (после пакета).
 */
@Mixin(ClientPlayerEntity.class)
public class RotationPacketMixin {

    // Временно сохраняем клиентские углы для восстановления после пакета
    private float savedClientYaw   = 0f;
    private float savedClientPitch = 0f;

    /**
     * ПЕРЕД отправкой пакета движения:
     * Если FreeLook активен и KillAura ротирует — подставляем серверный угол.
     */
    @Inject(method = "sendMovementPackets", at = @At("HEAD"))
    private void beforeSendMovement(CallbackInfo ci) {
        if (!FreeLook.isActive() || !KillAura.isRotating) return;

        ClientPlayerEntity player = (ClientPlayerEntity)(Object)this;

        // Сохраняем клиентские углы
        savedClientYaw   = player.yRot;
        savedClientPitch = player.xRot;

        // Подставляем серверные углы (на врага)
        player.yRot  = KillAura.serverYaw;
        player.xRot  = MathHelper.clamp(KillAura.serverPitch, -90f, 90f);
        player.yRotO = KillAura.serverYaw;
    }

    /**
     * ПОСЛЕ отправки пакета движения:
     * Возвращаем клиентские углы — камера остаётся на месте.
     */
    @Inject(method = "sendMovementPackets", at = @At("RETURN"))
    private void afterSendMovement(CallbackInfo ci) {
        if (!FreeLook.isActive() || !KillAura.isRotating) return;

        ClientPlayerEntity player = (ClientPlayerEntity)(Object)this;

        // Восстанавливаем клиентский угол (то что видит камера)
        player.yRot  = savedClientYaw;
        player.xRot  = savedClientPitch;
        player.yRotO = savedClientYaw;
    }
}
