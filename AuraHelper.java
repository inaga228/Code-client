package com.clientpvp.mod;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceContext;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.vector.Vector3d;

import java.util.Random;

/**
 * Порт утилит AuraUtil + SensUtil + OverlapUtil из RelevantFree под Forge 1.16.5.
 */
public final class AuraHelper {

    private static final Minecraft MC = Minecraft.getInstance();
    private static final Random RNG = new Random();

    private AuraHelper() {}

    // ── Дистанции ─────────────────────────────────────────────────────────────

    /** Расстояние глаз-глаз до цели */
    public static double strictDistance(LivingEntity target) {
        if (MC.player == null || target == null) return Double.MAX_VALUE;
        return MC.player.getEyePosition(1f).distanceTo(target.getEyePosition(1f));
    }

    /** Расстояние глаз до ближайшей точки хитбокса */
    public static double nearestDistance(LivingEntity target) {
        if (MC.player == null || target == null) return Double.MAX_VALUE;
        return MC.player.getEyePosition(1f).distanceTo(nearestPoint(target));
    }

    /** Ближайшая точка AABB к глазу игрока */
    public static Vector3d nearestPoint(LivingEntity target) {
        AxisAlignedBB b = target.getBoundingBox();
        Vector3d eye = MC.player.getEyePosition(1f);
        return new Vector3d(
            MathHelper.clamp(eye.x, b.minX, b.maxX),
            MathHelper.clamp(eye.y, b.minY, b.maxY),
            MathHelper.clamp(eye.z, b.minZ, b.maxZ));
    }

    // ── Углы ──────────────────────────────────────────────────────────────────

    /** Считает [yaw, pitch] от глаза игрока до точки */
    public static float[] calcAngles(Vector3d point) {
        Vector3d eye = MC.player.getEyePosition(1f);
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        double hd = Math.sqrt(dx * dx + dz * dz);
        return new float[]{
            (float) Math.toDegrees(Math.atan2(-dx, dz)),
            (float) -Math.toDegrees(Math.atan2(dy, hd))
        };
    }

    /** Нормализация угла в [-180, 180] */
    public static float wrapDeg(float d) {
        d = d % 360f;
        if (d >= 180f)  d -= 360f;
        if (d < -180f) d += 360f;
        return d;
    }

    // ── GCD (анти-детект чувствительности) ────────────────────────────────────

    /**
     * Возвращает GCD-значение для текущей чувствительности.
     * Формула взята из MouseHelper ванильного клиента.
     */
    public static float gcdValue() {
        double s = MC.options.sensitivity * 0.6 + 0.2;
        return (float) (s * s * s * 8.0 * 0.15);
    }

    /** Применяет GCD-коррекцию к дельте угла */
    public static float applyGCD(float delta, float last) {
        float gcd = gcdValue();
        if (gcd <= 0f) return delta;
        return delta - (delta - last) % gcd;
    }

    // ── Raycast / видимость ───────────────────────────────────────────────────

    /** Есть ли прямая видимость до точки (не сквозь блоки) */
    public static boolean hasLOS(Vector3d from, Vector3d to) {
        if (MC.level == null || MC.player == null) return false;
        RayTraceResult res = MC.level.clip(new RayTraceContext(
            from, to,
            RayTraceContext.BlockMode.COLLIDER,
            RayTraceContext.FluidMode.NONE,
            MC.player));
        return res.getType() == RayTraceResult.Type.MISS;
    }

    /** Есть ли видимость до ближайшей точки хитбокса цели */
    public static boolean hasLOSToTarget(LivingEntity target) {
        return hasLOS(MC.player.getEyePosition(1f), nearestPoint(target));
    }

    // ── Overlap (игрок и цель в одном месте) ─────────────────────────────────

    public static boolean isOverlapping(LivingEntity target) {
        if (target == null || MC.player == null) return false;
        return Math.abs(MC.player.getX() - target.getX()) < 0.8
            && Math.abs(MC.player.getZ() - target.getZ()) < 0.8;
    }

    /** Yaw в направлении ОТ цели (для overlap-ротации: смотрим вниз/в сторону) */
    public static float awayYaw(LivingEntity target) {
        if (target == null || MC.player == null) return MC.player != null ? MC.player.yRot : 0f;
        Vector3d diff = MC.player.position().subtract(target.position());
        if (diff.x * diff.x + diff.z * diff.z < 1e-6) return MC.player.yRot;
        return (float) Math.toDegrees(Math.atan2(-diff.x, diff.z));
    }

    // ── Крит ─────────────────────────────────────────────────────────────────

    public static boolean canCrit() {
        if (MC.player == null) return false;
        return !MC.player.isOnGround()
            && MC.player.getDeltaMovement().y < 0
            && !MC.player.isInWater()
            && !MC.player.isInLava()
            && !MC.player.isSprinting();
    }

    // ── FOV ───────────────────────────────────────────────────────────────────

    /** Угол в градусах от взгляда игрока до цели */
    public static double fovToTarget(LivingEntity target) {
        if (MC.player == null || target == null) return 180.0;
        Vector3d look = MC.player.getLookAngle();
        Vector3d toTarget = target.position().add(0, target.getBbHeight() * 0.5, 0)
            .subtract(MC.player.getEyePosition(1f)).normalize();
        double dot = MathHelper.clamp(look.dot(toTarget), -1.0, 1.0);
        return Math.toDegrees(Math.acos(dot));
    }

    // ── Lerp/Random ───────────────────────────────────────────────────────────

    public static float randomFloat(float min, float max) {
        return min + RNG.nextFloat() * (max - min);
    }

    public static Vector3d lerpVec(Vector3d a, Vector3d b, double t) {
        return new Vector3d(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t);
    }

    // ── Cooldown ──────────────────────────────────────────────────────────────

    public static float attackCooldownProgress() {
        if (MC.player == null) return 1f;
        return MC.player.getAttackStrengthScale(1f);
    }
}
