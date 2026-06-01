package com.clientpvp.mod;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.MobEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * KillAura — Forge 1.16.5, Java 8.
 * Порт из RelevantFree.
 *
 * ── РЕЖИМЫ РОТАЦИИ ────────────────────────────────────────────────────────────
 *
 *   "SPOOKY" (по умолчанию) — человекоподобные импульсы, 6 зон прицела,
 *                              micro-drift, GCD-коррекция.
 *
 *   "SMOOTH" — классическая плавная ротация с разгоном/торможением.
 *
 * ── РЕЖИМЫ КАМЕРЫ (FreeLook) ──────────────────────────────────────────────────
 *
 *   FreeLook.enabled = false  →  камера следит за врагом (стандарт).
 *
 *   FreeLook.enabled = true   →  камера свободна (мышь двигает только камеру),
 *                                а тело игрока поворачивается на врага невидимо.
 *                                Работает от 1-го и 3-го лица.
 *                                Требует MouseHelperMixin + RotationPacketMixin.
 *
 * ── КАК ПОДКЛЮЧИТЬ ────────────────────────────────────────────────────────────
 *
 *   1. Все файлы в com/clientpvp/mod/:
 *        AuraHelper.java, SpookyRotation.java,
 *        KillAura.java (этот), FreeLook.java,
 *        MouseHelperMixin.java, RotationPacketMixin.java
 *
 *   2. src/main/resources/clientpvpmod.mixins.json
 *
 *   3. В mods.toml добавить в конец:
 *        [[mixins]]
 *        config="clientpvpmod.mixins.json"
 *
 *   4. В build.gradle в dependencies:
 *        annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'
 *
 *   5. В ClientPvpMod.ClientInit.init():
 *        MinecraftForge.EVENT_BUS.register(new KillAura());
 *        MinecraftForge.EVENT_BUS.register(new FreeLook());
 *
 *   6. Управление:
 *        KillAura.enabled        = true/false
 *        KillAura.rotationMode   = "SPOOKY" / "SMOOTH"
 *        KillAura.attackRange    = 3.0f
 *        KillAura.targetPlayers  = true
 *        KillAura.onlyCrits      = false
 *        KillAura.throughWalls   = false
 *        KillAura.currentTarget  → читать для ESP
 *        FreeLook.enabled        = true/false
 */
public class KillAura {

    // ── Настройки (менять из GUI) ─────────────────────────────────────────────
    public static boolean enabled           = false;
    public static String  rotationMode      = "SPOOKY"; // "SPOOKY" | "SMOOTH"
    public static float   attackRange       = 3.0f;
    public static boolean targetPlayers     = true;
    public static boolean targetMobs        = true;
    public static boolean targetAnimals     = false;
    public static boolean throughWalls      = false;
    public static boolean requireLOS        = true;
    public static boolean onlyCrits         = false;
    public static boolean waitCooldown      = true;
    public static boolean focusSingleTarget = true;

    /** Текущая цель — читается снаружи для ESP, хайлайта и т.д. */
    public static LivingEntity currentTarget = null;

    /**
     * Серверный угол — тот что отправляется на сервер.
     * В обычном режиме = углу камеры.
     * В FreeLook-режиме = углу на врага (камера остаётся свободной).
     * Читается RotationPacketMixin.
     */
    public static float serverYaw   = 0f;
    public static float serverPitch = 0f;
    public static boolean isRotating = false;

    // ── Внутреннее состояние ──────────────────────────────────────────────────
    private final Minecraft      mc     = Minecraft.getInstance();
    private final SpookyRotation spooky = new SpookyRotation();

    private int  ticksToAttack         = 0;
    private int  spookyExtraDelay      = 0;
    private int  spookyHitWindowDelay  = 0;
    private int  targetHysteresisTick  = 0;
    private static final int HYSTERESIS = 6;

    // SMOOTH state
    private float   smoothAccel = 0f;
    private boolean smoothBack  = false;
    private float   lastSYaw    = 0f;
    private float   lastSPitch  = 0f;

    // ══════════════════════════════════════════════════════════════════════════
    //  Forge-тик
    // ══════════════════════════════════════════════════════════════════════════

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;

        if (!enabled) {
            reset();
            return;
        }
        if (mc.player == null || mc.level == null) return;

        if (ticksToAttack         > 0) ticksToAttack--;
        if (spookyExtraDelay      > 0) spookyExtraDelay--;
        if (spookyHitWindowDelay  > 0) spookyHitWindowDelay--;

        updateTarget();

        LivingEntity target = currentTarget;
        if (target == null) {
            spooky.reset();
            smoothAccel  = 0f;
            smoothBack   = false;
            isRotating   = false;
            return;
        }

        // Overlap: игрок внутри хитбокса цели — смотрим вниз-в сторону
        if (AuraHelper.isOverlapping(target)) {
            applyOverlapRotation(target);
            return;
        }

        // Основная ротация
        float[] angles = "SPOOKY".equals(rotationMode)
                ? spooky.rotate(target)
                : rotateSmooth(target);

        applyRotation(angles[0], angles[1]);

        // Атака
        if (canAttack(target)) {
            doAttack(target);
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  Применение ротации — ключевая логика FreeLook
    // ══════════════════════════════════════════════════════════════════════════

    private void applyRotation(float yaw, float pitch) {
        serverYaw   = yaw;
        serverPitch = pitch;
        isRotating  = true;

        if (FreeLook.isActive()) {
            // ── FreeLook режим ────────────────────────────────────────────────
            // Камера остаётся там где смотрит игрок (управляется MouseHelperMixin).
            // player.yRot/xRot = клиентский угол (камера).
            // На сервер уходит serverYaw/serverPitch (RotationPacketMixin подменяет).
            mc.player.yRot  = FreeLook.cameraYaw;
            mc.player.xRot  = FreeLook.cameraPitch;
            mc.player.yRotO = FreeLook.cameraYaw;
        } else {
            // ── Обычный режим ─────────────────────────────────────────────────
            // Камера следит за врагом — всё одно значение.
            mc.player.yRot  = yaw;
            mc.player.xRot  = pitch;
            mc.player.yRotO = yaw;
        }
    }

    private void applyOverlapRotation(LivingEntity target) {
        float awayYaw   = AuraHelper.awayYaw(target);
        float downPitch = 55f + (float)(Math.random() * 20f);
        applyRotation(awayYaw, downPitch);
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  Таргетинг (порт из KillAura.java updateTarget)
    // ══════════════════════════════════════════════════════════════════════════

    private void updateTarget() {
        if (focusSingleTarget && currentTarget != null && isValidTarget(currentTarget)) return;

        LivingEntity best      = null;
        double       bestScore = -Double.MAX_VALUE;

        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity)) continue;
            LivingEntity le = (LivingEntity) e;
            if (!isValidTarget(le)) continue;

            // Ближайший по расстоянию до ближайшей точки хитбокса
            double score = -AuraHelper.nearestDistance(le);
            if (score > bestScore) { bestScore = score; best = le; }
        }

        // Гистерезис — не меняем цель слишком часто
        if (currentTarget != null && isValidTarget(currentTarget)) {
            if (best != null && best != currentTarget) {
                if (++targetHysteresisTick >= HYSTERESIS) {
                    currentTarget = best;
                    targetHysteresisTick = 0;
                    spooky.reset();
                }
            } else {
                targetHysteresisTick = 0;
            }
        } else {
            if (currentTarget != best) spooky.reset();
            currentTarget = best;
            targetHysteresisTick = 0;
        }
    }

    private boolean isValidTarget(LivingEntity e) {
        if (e == null || !e.isAlive() || e == mc.player) return false;
        if (e instanceof PlayerEntity  && !targetPlayers) return false;
        if (e instanceof AnimalEntity  && !targetAnimals) return false;
        if (e instanceof MobEntity && !(e instanceof AnimalEntity) && !targetMobs) return false;
        return AuraHelper.nearestDistance(e) <= attackRange + 0.5;
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  Атака
    // ══════════════════════════════════════════════════════════════════════════

    private boolean canAttack(LivingEntity target) {
        if (ticksToAttack > 0) return false;
        if (waitCooldown  && mc.player.getAttackStrengthScale(1f) < 0.95f) return false;
        if (onlyCrits     && !AuraHelper.canCrit()) return false;
        if (!throughWalls && requireLOS && !AuraHelper.hasLOSToTarget(target)) return false;
        if (AuraHelper.nearestDistance(target) > attackRange) return false;
        if ("SPOOKY".equals(rotationMode)) {
            if (spookyExtraDelay > 0 || spookyHitWindowDelay > 0) return false;
        }
        return true;
    }

    private void doAttack(LivingEntity target) {
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(Hand.MAIN_HAND);

        spooky.onAttack();

        if ("SPOOKY".equals(rotationMode)) {
            // Гауссовская задержка ~11 тиков (порт из doSpookyAttack)
            int gauss = (int) Math.round(Math.random() * 3 - 1.5);
            ticksToAttack        = Math.max(8, Math.min(15, 11 + gauss));
            spookyExtraDelay     = (int)(Math.random() * 3);       // 0–2 тика
            spookyHitWindowDelay = Math.random() < 0.4 ? 1 : 0;  // 0–1 тик
        } else {
            ticksToAttack = 10;
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  SMOOTH ротация
    // ══════════════════════════════════════════════════════════════════════════

    private float[] rotateSmooth(LivingEntity target) {
        float[] ideal  = AuraHelper.calcAngles(AuraHelper.nearestPoint(target));
        float tYaw     = ideal[0], tPitch = ideal[1];
        float dYaw     = AuraHelper.wrapDeg(tYaw - lastSYaw);
        float dPitch   = tPitch - lastSPitch;
        float absYaw   = Math.abs(dYaw);

        if (!smoothBack && smoothAccel <= 0.16f) {
            smoothAccel += absYaw > 40 ? 0.004f : 0.003f;
        } else {
            smoothBack   = true;
            smoothAccel -= absYaw > 50 ? 0.030f : 0.010f;
            if (smoothAccel <= -0.01f) smoothBack = false;
        }

        float s    = Math.max(smoothAccel, 0f);
        float nYaw = lastSYaw   + dYaw   * Math.min(s, 1f);
        float nPit = lastSPitch + dPitch * Math.min(s / 2f, 1f);

        float gcd = AuraHelper.gcdValue();
        nYaw -= (nYaw - lastSYaw)   % gcd;
        nPit -= (nPit - lastSPitch) % gcd;
        nPit  = MathHelper.clamp(nPit, -90f, 90f);

        lastSYaw   = nYaw;
        lastSPitch = nPit;
        return new float[]{ nYaw, nPit };
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  Reset
    // ══════════════════════════════════════════════════════════════════════════

    private void reset() {
        currentTarget = null;
        isRotating    = false;
        ticksToAttack = spookyExtraDelay = spookyHitWindowDelay = 0;
        targetHysteresisTick = 0;
        spooky.reset();
        smoothAccel = 0f; smoothBack = false;
    }
}
