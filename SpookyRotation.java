package com.clientpvp.mod;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.vector.Vector3d;

import java.security.SecureRandom;

/**
 * SPOOKY ротация — точный порт из RelevantFree KillAura.java (метод SPOOKY).
 *
 * Суть: прицел двигается человекоподобными импульсами с нерегулярными
 * интервалами (50-130 мс), плавно переходит между 6 зонами хитбокса,
 * имеет micro-drift когда уже на цели, и GCD-коррекцию для анти-детекта.
 *
 * Возвращает [newYaw, newPitch] — готовые углы для установки в player.
 */
public final class SpookyRotation {

    private final Minecraft mc = Minecraft.getInstance();
    private final SecureRandom rng = new SecureRandom();

    // ── Зоны прицела ──────────────────────────────────────────────────────────
    // 0=голова, 1=грудь, 2=правое плечо, 3=левое плечо, 4=живот, 5=ноги
    private int  aimZone            = 1;
    private boolean pendingZoneChange = false;
    private Vector3d fromPoint       = null;
    private float    zoneBlend        = 1.0f;
    private float    zoneOffX         = 0f;
    private float    zoneOffY         = 0f;

    // ── Импульсы ──────────────────────────────────────────────────────────────
    private float impYaw   = 0f;
    private float impPitch = 0f;
    private long  nextImpulse = 0L;

    // ── Micro-drift ───────────────────────────────────────────────────────────
    private float driftYaw   = 0f;
    private float driftPitch = 0f;
    private long  nextDrift   = 0L;

    private boolean initialized = false;

    // ── Публичный интерфейс ───────────────────────────────────────────────────

    /** Вызывать после каждого удара — триггерит смену зоны прицела */
    public void onAttack() {
        pendingZoneChange = true;
    }

    /** Полный сброс состояния (при смене цели или выключении) */
    public void reset() {
        initialized       = false;
        pendingZoneChange = false;
        fromPoint         = null;
        zoneBlend         = 1.0f;
        impYaw = impPitch = 0f;
        driftYaw = driftPitch = 0f;
        aimZone = 1;
    }

    /**
     * Основной метод. Вызывать каждый тик пока есть цель.
     * @return float[]{newYaw, newPitch}
     */
    public float[] rotate(LivingEntity target) {
        if (target == null || mc.player == null) return new float[]{mc.player.yRot, mc.player.xRot};

        long now  = System.currentTimeMillis();
        boolean inAir = !mc.player.isOnGround();

        // ── Инициализация ─────────────────────────────────────────────────────
        if (!initialized) {
            initialized     = true;
            aimZone         = 1;
            fromPoint       = null;
            zoneBlend       = 1.0f;
            pendingZoneChange = false;
            zoneOffX        = (float)(rng.nextGaussian() * 0.04);
            zoneOffY        = (float)(rng.nextGaussian() * 0.04);
            impYaw = impPitch = 0f;
            nextImpulse     = now;
            driftYaw = driftPitch = 0f;
            nextDrift       = now;
        }

        // ── Смена зоны прицела после удара ────────────────────────────────────
        // Переход начинается только когда предыдущий blend завершён (≥1.0)
        // чтобы не было рваных переходов при серии ударов
        if (pendingZoneChange && zoneBlend >= 1.0f) {
            pendingZoneChange = false;
            fromPoint  = zonePoint(target, aimZone, zoneOffX, zoneOffY);
            zoneBlend  = 0.0f;
            int next;
            do { next = rng.nextInt(6); } while (next == aimZone);
            aimZone   = next;
            zoneOffX  = (float)(rng.nextGaussian() * 0.045);
            zoneOffY  = (float)(rng.nextGaussian() * 0.045);
        }

        // ── Целевая точка с ease-out переходом ────────────────────────────────
        Vector3d rawTarget  = zonePoint(target, aimZone, zoneOffX, zoneOffY);
        Vector3d targetPoint;
        if (fromPoint != null && zoneBlend < 1.0f) {
            // Нелинейная скорость перехода: быстро стартует, плавно останавливается
            float step = (float)(0.04 + rng.nextDouble() * 0.03); // 0.04–0.07 за тик
            zoneBlend  = Math.min(1.0f, zoneBlend + step);
            float inv  = 1f - zoneBlend;
            float t    = 1f - inv * inv * inv; // ease-out cubic
            targetPoint = AuraHelper.lerpVec(fromPoint, rawTarget, t);
        } else {
            fromPoint   = null;
            targetPoint = rawTarget;
        }

        // ── Идеальный угол ────────────────────────────────────────────────────
        float[] ideal      = AuraHelper.calcAngles(targetPoint);
        float targetYaw    = ideal[0];
        float targetPitch  = ideal[1];

        // Дельта от РЕАЛЬНОГО текущего положения игрока (не внутреннего трекера!)
        float dYaw   = AuraHelper.wrapDeg(targetYaw  - mc.player.yRot);
        float dPitch = targetPitch - mc.player.xRot;
        float absYaw = Math.abs(dYaw);
        float absPitch = Math.abs(dPitch);

        // ── Защита от snap-разворота (>120°) ──────────────────────────────────
        // Когда цель резко оказывается за спиной — ограничиваем шаг за тик
        float maxStep;
        if      (absYaw > 120f) maxStep = 4f + (float)(rng.nextDouble() * 2f);
        else if (absYaw > 60f)  maxStep = 6f + (float)(rng.nextDouble() * 3f);
        else                    maxStep = 999f;

        // ── Человекоподобные импульсы ─────────────────────────────────────────
        // Обновляем каждые 50-130 мс нерегулярно.
        // Реальный человек двигает мышь короткими рывками, а не с постоянной скоростью.
        if (now >= nextImpulse) {
            float base;
            if      (absYaw < 2f)  base = 0.8f  + (float)(rng.nextDouble() * 0.5f);  // уже на цели
            else if (absYaw < 8f)  base = 2.0f  + (float)(rng.nextDouble() * 1.2f);
            else if (absYaw < 25f) base = 3.5f  + (float)(rng.nextDouble() * 2.0f);
            else                   base = 5.0f  + (float)(rng.nextDouble() * 3.0f);

            // Импульс = направление + гауссовский шум ±10%
            impYaw   = base * Math.signum(dYaw)   * (float)(0.90 + rng.nextGaussian() * 0.10);
            impPitch = base * 0.60f * Math.signum(dPitch) * (float)(0.90 + rng.nextGaussian() * 0.09);

            // В воздухе pitch-импульс меньше — не дёргаемся вертикально
            if (inAir) impPitch *= 0.5f;

            // Следующий импульс через 50–130 мс (+ дополнительно когда уже на цели)
            long iv = 50L + (long)(rng.nextDouble() * 80L);
            if (absYaw < 3f) iv += 40L + (long)(rng.nextDouble() * 60L);
            nextImpulse = now + iv;
        }

        // ── Затухание импульса ────────────────────────────────────────────────
        impYaw   *= inAir ? 0.82f : 0.86f;
        impPitch *= inAir ? 0.76f : 0.82f;

        // Ограничиваем: не перелетаем цель
        float stepYaw   = Math.signum(impYaw)   * Math.min(absYaw   + 0.5f, Math.abs(impYaw));
        float stepPitch = Math.signum(impPitch) * Math.min(absPitch + 0.3f, Math.abs(impPitch));

        // ── Micro-drift ───────────────────────────────────────────────────────
        // Очень маленькое случайное блуждание прицела когда уже на цели.
        // Имитирует что рука никогда не стоит идеально неподвижно.
        if (now >= nextDrift && absYaw < 4f && !inAir) {
            driftYaw   = (float)(rng.nextGaussian() * 0.08);
            driftPitch = (float)(rng.nextGaussian() * 0.06);
            nextDrift  = now + 400L + (long)(rng.nextDouble() * 500L);
        } else if (inAir || absYaw > 5f) {
            driftYaw = driftPitch = 0f;
        }

        // ── Итоговый шаг ─────────────────────────────────────────────────────
        float finalYaw   = MathHelper.clamp(stepYaw   + driftYaw,   -maxStep, maxStep);
        float finalPitch = stepPitch + driftPitch;

        // GCD-коррекция — один раз здесь
        float gcd = AuraHelper.gcdValue();
        if (gcd > 0f) {
            finalYaw   -= finalYaw   % gcd;
            finalPitch -= finalPitch % gcd;
        }

        float newYaw   = AuraHelper.wrapDeg(mc.player.yRot   + finalYaw);
        float newPitch = MathHelper.clamp(mc.player.xRot + finalPitch, -90f, 90f);

        return new float[]{ newYaw, newPitch };
    }

    // ── Зоны прицела ─────────────────────────────────────────────────────────

    /**
     * Возвращает точку в мире по зоне прицела.
     * zone: 0=голова, 1=грудь, 2=правое плечо, 3=левое плечо, 4=живот, 5=ноги
     * offX/offY — смещение внутри зоны (из гауссовского распределения)
     */
    private Vector3d zonePoint(LivingEntity e, int zone, float offX, float offY) {
        AxisAlignedBB b = e.getBoundingBox();
        double cx = (b.minX + b.maxX) * 0.5;
        double cz = (b.minZ + b.maxZ) * 0.5;
        double h  = b.getYsize();
        double w  = (b.maxX - b.minX) * 0.5;

        // Вектор "вправо" от игрока к цели (горизонтальный перпендикуляр)
        double dx  = cx - mc.player.getX(), dz = cz - mc.player.getZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        double rx  = len > 1e-6 ? -dz / len : 1.0;
        double rz  = len > 1e-6 ?  dx / len : 0.0;

        double y, vx = 0, vz = 0;
        switch (zone) {
            case 0: // голова
                y = b.minY + h * (0.86 + offY * 0.04);
                break;
            case 2: // правое плечо
                y  = b.minY + h * (0.74 + offY * 0.04);
                vx = rx * w * (0.50 + offX * 0.10);
                vz = rz * w * (0.50 + offX * 0.10);
                break;
            case 3: // левое плечо
                y  = b.minY + h * (0.74 + offY * 0.04);
                vx = -rx * w * (0.50 + offX * 0.10);
                vz = -rz * w * (0.50 + offX * 0.10);
                break;
            case 4: // живот
                y = b.minY + h * (0.42 + offY * 0.05);
                break;
            case 5: // ноги
                y = b.minY + h * (0.20 + offY * 0.04);
                break;
            default: // грудь (1)
                y  = b.minY + h * (0.62 + offY * 0.05);
                vx = rx * w * offX * 0.15;
                vz = rz * w * offX * 0.15;
                break;
        }
        return new Vector3d(cx + vx, y, cz + vz);
    }
}
