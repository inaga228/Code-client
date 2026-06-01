package com.clientpvp.mod.mixin;

import com.clientpvp.mod.FreeLook;
import net.minecraft.client.MouseHelper;
import net.minecraft.util.math.MathHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Перехватывает движение мыши ДО того как оно применяется к player.yRot.
 *
 * Когда FreeLook активен:
 *   — движение мыши идёт в FreeLook.cameraYaw / cameraPitch
 *   — player.yRot НЕ меняется (остаётся = серверному углу от KillAura)
 *
 * Когда FreeLook неактивен:
 *   — работает стандартно, player.yRot меняется как обычно
 *
 * В Forge 1.16.5 MouseHelper.turnPlayer() вызывается каждый игровой тик
 * и применяет накопленное движение мыши к player.yRot/xRot.
 */
@Mixin(MouseHelper.class)
public class MouseHelperMixin {

    /**
     * Inject в начало MouseHelper.turnPlayer().
     * Если FreeLook активен — перехватываем движение мыши:
     * применяем его к cameraYaw/cameraPitch и отменяем стандартное поведение.
     */
    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void onTurnPlayer(CallbackInfo ci) {
        if (!FreeLook.isActive()) return;

        // Достаём накопленное движение мыши из полей MouseHelper
        // В Forge 1.16.5 / Minecraft 1.16.5 они называются xVelocity и yVelocity
        // Нам нужно их прочитать — используем accessor через Shadow
        // Но так как мы не можем делать @Shadow в отдельном файле без интерфейса,
        // используем обходной путь через reflection или просто вычитываем из mc.options.

        // Получаем текущую чувствительность для правильного масштаба
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null) return;

        // Читаем накопленное движение мыши из полей MouseHelper через reflection
        try {
            java.lang.reflect.Field xField = MouseHelper.class.getDeclaredField("xVelocity");
            java.lang.reflect.Field yField = MouseHelper.class.getDeclaredField("yVelocity");
            xField.setAccessible(true);
            yField.setAccessible(true);

            double rawX = (double) xField.get(this);
            double rawY = (double) yField.get(this);

            if (rawX == 0 && rawY == 0) return;

            // Масштабируем по чувствительности (та же формула что в MouseHelper)
            double sens    = mc.options.sensitivity * 0.6 + 0.2;
            double factor  = sens * sens * sens * 8.0;
            double scaledX = rawX * factor * 0.15;
            double scaledY = rawY * factor * 0.15;

            // Применяем к камере FreeLook
            FreeLook.cameraYaw   += (float) scaledX;
            FreeLook.cameraPitch  = MathHelper.clamp(
                FreeLook.cameraPitch + (float) scaledY, -90f, 90f);

            // Обнуляем накопленное движение чтобы стандартный код его не применил
            xField.set(this, 0.0);
            yField.set(this, 0.0);

            // Отменяем стандартный turnPlayer полностью
            ci.cancel();

        } catch (Exception e) {
            // Если reflection не сработал — не ломаем игру, просто не перехватываем
            // FreeLook не будет работать но игра продолжит нормально работать
        }
    }
}
