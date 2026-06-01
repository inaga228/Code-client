package com.clientpvp.mod;

import net.minecraft.client.Minecraft;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;

/**
 * FreeLook — свободная камера при включённой KillAura.
 *
 * ── КАК РАБОТАЕТ ──────────────────────────────────────────────────────────────
 *
 *  Когда FreeLook.enabled = true:
 *
 *   1. MouseHelperMixin перехватывает движение мыши ПЕРЕД тем как оно
 *      применяется к player.yRot/xRot.
 *      Вместо этого движение мыши меняет FreeLook.cameraYaw/cameraPitch.
 *
 *   2. KillAura пишет серверный угол (на врага) в KillAura.serverYaw/serverPitch.
 *      При этом player.yRot остаётся = FreeLook.cameraYaw (то что видишь).
 *
 *   3. RotationPacketMixin перехватывает отправку пакета движения.
 *      В момент пакета он временно подменяет player.yRot → serverYaw,
 *      пакет уходит с углом на врага, затем player.yRot возвращается обратно.
 *
 *  Итог:
 *   — На экране: камера там где ты смотришь мышью (1-е или 3-е лицо).
 *   — На сервере: игрок повёрнут к врагу и бьёт его.
 *
 * ── УПРАВЛЕНИЕ ────────────────────────────────────────────────────────────────
 *
 *   FreeLook.enabled = true/false  — включить/выключить
 *   FreeLook.holdKey = GLFW_KEY_*  — если >= 0: работает только пока зажата клавиша
 *                                    если -1: постоянно включён
 *
 *   FreeLook.cameraYaw   — читается KillAura и MouseHelperMixin
 *   FreeLook.cameraPitch — читается KillAura и MouseHelperMixin
 */
public class FreeLook {

    // ── Настройки ─────────────────────────────────────────────────────────────
    public static boolean enabled = false;

    /**
     * Клавиша-удержание для FreeLook.
     * -1 = постоянно активен (когда enabled=true).
     * GLFW.GLFW_KEY_LEFT_ALT = активен только пока зажат Alt.
     */
    public static int holdKey = GLFW.GLFW_KEY_LEFT_ALT;

    // ── Углы камеры (обновляются MouseHelperMixin) ────────────────────────────
    public static float cameraYaw   = 0f;
    public static float cameraPitch = 0f;

    // ── Внутреннее состояние ──────────────────────────────────────────────────
    private static boolean wasActive = false;
    private static final Minecraft MC = Minecraft.getInstance();

    // ══════════════════════════════════════════════════════════════════════════
    //  Публичный API
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Активен ли FreeLook прямо сейчас.
     * Учитывает и enabled, и состояние holdKey.
     */
    public static boolean isActive() {
        if (!enabled) return false;
        if (holdKey < 0) return true;
        if (MC.getWindow() == null) return false;
        return GLFW.glfwGetKey(MC.getWindow().getWindow(), holdKey) == GLFW.GLFW_PRESS;
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  Forge тик
    // ══════════════════════════════════════════════════════════════════════════

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (MC.player == null) return;

        boolean active = isActive();

        if (active && !wasActive) {
            // Только что активировался — инициализируем камеру из текущего взгляда игрока
            cameraYaw   = MC.player.yRot;
            cameraPitch = MC.player.xRot;
        }

        if (!active && wasActive) {
            // Только что деактивировался — возвращаем камеру к серверному углу
            // (чтобы не было рывка когда отпускаем клавишу)
            if (KillAura.isRotating) {
                cameraYaw   = KillAura.serverYaw;
                cameraPitch = KillAura.serverPitch;
            }
            // Восстанавливаем player углы = камера
            MC.player.yRot  = cameraYaw;
            MC.player.xRot  = cameraPitch;
            MC.player.yRotO = cameraYaw;
        }

        wasActive = active;
    }
}
