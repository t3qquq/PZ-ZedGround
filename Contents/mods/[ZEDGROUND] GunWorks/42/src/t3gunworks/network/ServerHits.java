package t3gunworks.network;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;

import t3gunworks.Log;
import t3gunworks.combat.PvpDamage;
import t3gunworks.combat.TargetedWound;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.effects.ImpactNoise;
import t3gunworks.projectile.ShotGroup;
import t3gunworks.weapon.BallisticProfile;
import t3gunworks.weapon.WeaponBallisticsResolver;
import zombie.CombatManager;
import zombie.characters.IsoGameCharacter;
import zombie.characters.IsoPlayer;
import zombie.characters.animals.IsoAnimal;
import zombie.inventory.types.HandWeapon;
import zombie.network.GameServer;
import zombie.network.fields.hit.Hit;
import zombie.network.fields.hit.TracerInfo;
import zombie.network.packets.hit.PlayerHit;
import zombie.vehicles.BaseVehicle;

/**
 * Server side of the 42.22 hit packet (zombie.network.packets.hit.PlayerHitPacket).
 *
 * Since 42.22 the server decides hits on players, animals and vehicles itself: it rolls vanilla's hit
 * chance and damage again and ignores what the shooter sent (only zombie hits keep the shooter's
 * result, CombatManager.isHitRolledByClient). A projectile has already decided what it hit, where and
 * with how much energy, so for hits that carry GunWorks' marker the server keeps the shooter's
 * verdict - exactly what vanilla does for zombies and what 42.21 did for every target - and then runs
 * its usual validation (anti-cheat, ServerValidator).
 *
 * All of this happens inside PlayerHitPacket.processServer, on the server's main thread:
 *
 *   enter              the extra bits of every hit are read into a table and cleared, so vanilla only
 *                      ever sees its own values and relays clean packets to the other clients
 *   isHitRolledByClient   true for every target while a marked packet is processed
 *   getHitData         hit chance 100 while a marked packet is processed (vehicles)
 *   Hit.roll           a head hit keeps the shooter's head value (helmet, blood) - vanilla recomputes
 *                      it as 0 for firearms
 *   (also enter)       hit count per trigger pull checked against what the shot can produce (capHits)
 *   Hit.process        the victim is marked for the exact wound location (TargetedWound) and, for the PvP
 *                      damage model, with the energy the server works out from the distance (PvpDamage)
 *   exit               table cleared
 */
public final class ServerHits {
    private static final IdentityHashMap<Object, Integer> RAW = new IdentityHashMap<>();
    private static boolean packetBallistic;
    private static Field packetsField, hitsField, hitDataField;
    private static Method subPacket;
    private static boolean resolved, readable, usable;

    private static IsoPlayer packetShooter;
    private static HandWeapon packetWeapon;

    public static long ballisticPackets, trimmedShots;

    private ServerHits() {}

    /** PlayerHitPacket.processServer entry. */
    public static void packetEnter(Object playerHitPacket) {
        packetBallistic = false;
        packetShooter = null;
        packetWeapon = null;
        RAW.clear();
        if (!GameServer.server || playerHitPacket == null || !resolve(playerHitPacket)) return;
        try {
            List<?> packets = (List<?>) packetsField.get(playerHitPacket);
            if (packets == null) return;
            int counted = 0;
            for (Object entry : packets) {
                if (entry == null) continue;
                if (subPacket == null) {
                    subPacket = entry.getClass().getDeclaredMethod("playerHitPacket");
                    subPacket.setAccessible(true);
                }
                if (!(subPacket.invoke(entry) instanceof PlayerHit p)) continue;
                if (packetShooter == null) {
                    packetShooter = p.getPlayer();
                    packetWeapon = p.getHandWeapon();
                }
                List<?> hits = (List<?>) hitsField.get(p);
                if (hits == null) continue;
                if (countsAsHit(p.getTarget())) counted += hits.size();
                if (!usable) continue;
                for (Object h : hits) {
                    int raw = TargetedWound.raw(h);
                    if (raw < 0 || (raw & ~TargetedWound.HEAD_MASK) == 0) continue;
                    if (TargetedWound.isBallistic(raw)) packetBallistic = true;
                    RAW.put(h, raw);
                    TargetedWound.strip(h, raw);
                }
            }
            if (packetBallistic) ballisticPackets++;
            capHits(packets, counted);
            impactNoise(packets);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.errorOnce("reading a hit packet on the server (vanilla hit rules apply)", e);
            packetBallistic = false;
        }
    }

    /** Server-made impact noises, one key per hit packet (= one trigger pull). */
    private static long noiseShots;
    private static Field tracersField;
    private static boolean tracersUnreadable;
    /** Shooter muzzle height above the feet used for the end point distance (standing). */
    private static final double MUZZLE_HEIGHT = 1.38;
    /** End points further than the weapon's range plus this are not believed (metres). */
    private static final double RANGE_SLACK = 5.0;

    /**
     * Impact noise for a player's shot (effects.ImpactNoise). The shooting client put one end point per pellet into
     * the packet (vanilla TracerInfo, the same list in every sub-packet, so the first one is read); end points with a
     * square are rounds that stopped in cover or the ground (BallisticsManager.worldImpact / objectHit), the others hit
     * a body or a vehicle or ran out of range and make no noise. The energy at the end point is worked out here from
     * the distance (PvpDamage.serverSpeedRatio), so a client cannot make louder noises than its round could.
     */
    private static void impactNoise(List<?> packets) throws ReflectiveOperationException {
        if (!BallisticsConfig.impactNoise || tracersUnreadable || packetShooter == null || packetWeapon == null
            || !packetWeapon.isAimedFirearm() || packets.isEmpty()) return;
        Object entry = packets.get(0);
        if (entry == null || !(subPacket.invoke(entry) instanceof PlayerHit first)) return;
        if (tracersField == null) {
            try {
                tracersField = PlayerHit.class.getDeclaredField("tracers");
                tracersField.setAccessible(true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                tracersUnreadable = true;
                Log.error("PlayerHit.tracers not found; the server makes no impact noise for player shots", e);
                return;
            }
        }
        if (!(tracersField.get(first) instanceof List<?> tracers) || tracers.isEmpty()) return;
        BallisticProfile prof = WeaponBallisticsResolver.resolve(packetWeapon);
        double maxDist = WeaponBallisticsResolver.maxDistance(packetWeapon, prof, false) + RANGE_SLACK;
        double sx = packetShooter.getX(), sy = packetShooter.getY();
        double su = t3gunworks.BallisticsUnits.levelsToMeters(packetShooter.getZ()) + MUZZLE_HEIGHT;
        long key = ++noiseShots;
        int n = 0;
        for (Object o : tracers) {
            if (++n > ShotGroup.MAX_TRACERS) break;
            if (!(o instanceof TracerInfo t) || !t.hasEndPosition || !t.hasSquare) continue;
            double ex = t.endX, ey = t.endY, eu = t3gunworks.BallisticsUnits.levelsToMeters(t.endZ);
            double dx = ex - sx, dy = ey - sy, du = eu - su;
            double dist = Math.sqrt(dx * dx + dy * dy + du * du);
            if (!Double.isFinite(dist) || dist > maxDist) {
                Log.warnOnce("noise-far-" + packetShooter.getUsername(), "impact noise: end point " + String.format("%.0fm", dist)
                    + " from " + packetShooter.getUsername() + " is beyond the range of " + packetWeapon.getFullType()
                    + String.format(" (%.0fm); ignored (logged once per player)", maxDist));
                continue;
            }
            double energy = prof.energy(prof.muzzleVelocity * PvpDamage.serverSpeedRatio(prof, dist, false));
            ImpactNoise.emit(packetShooter, ex, ey, eu, energy, key, sx, sy, "server, " + packetShooter.getUsername());
        }
    }

    /** Characters (players, zombies, animals) and vehicles: what the shooter's client counts against MaxHitCount. */
    private static boolean countsAsHit(Object target) {
        return target instanceof IsoGameCharacter || target instanceof BaseVehicle;
    }

    /**
     * Most hits one trigger pull can honestly produce: the shooter's client stops at the weapon's MaxHitCount
     * (DamageBridge), and each pellet hits at most 1 + penetration bodies.
     */
    public static int allowedHits(int maxHitCount, int pellets, int penetration) {
        int physical = Math.max(1, pellets) * (1 + Math.max(0, penetration));
        return Math.max(1, Math.min(Math.max(1, maxHitCount), physical));
    }

    /**
     * Server-side hit count check per trigger pull. One PlayerHitPacket is one shot (ShotGroup); a client that
     * reports more hits than that shot can produce is modified, so the excess hits are removed (first ones kept)
     * and logged. The shot itself is still processed.
     */
    private static void capHits(List<?> packets, int counted) throws ReflectiveOperationException {
        if (!BallisticsConfig.serverValidation || counted <= 1 || packetWeapon == null || !packetWeapon.isAimedFirearm()) return;
        BallisticProfile prof = WeaponBallisticsResolver.resolve(packetWeapon);
        int allowed = allowedHits(packetWeapon.getMaxHitCount(), prof.pelletCount, BallisticsConfig.penetration ? prof.penetration : 0);
        if (counted <= allowed) return;
        int kept = 0;
        for (Object entry : packets) {
            if (entry == null || !(subPacket.invoke(entry) instanceof PlayerHit p) || !countsAsHit(p.getTarget())) continue;
            List<?> hits = (List<?>) hitsField.get(p);
            if (hits == null) continue;
            while (hits.size() > Math.max(0, allowed - kept)) {
                Object removed = hits.remove(hits.size() - 1);
                RAW.remove(removed);
            }
            kept += hits.size();
        }
        trimmedShots++;
        Log.warn("trimmed firearm hits from " + (packetShooter != null ? packetShooter.getUsername() : "?") + ": " + counted
            + " hits in one shot of " + packetWeapon.getFullType() + ", at most " + allowed + " possible (MaxHitCount "
            + packetWeapon.getMaxHitCount() + ", pellets " + prof.pelletCount + ", penetration "
            + (BallisticsConfig.penetration ? prof.penetration : 0) + ")");
    }

    /** PlayerHitPacket.processServer exit. */
    public static void packetExit() {
        packetBallistic = false;
        packetShooter = null;
        packetWeapon = null;
        RAW.clear();
    }

    /** True while the server processes a packet whose hits were decided by projectiles. */
    public static boolean ballisticPacket() { return packetBallistic; }

    /** hitHead byte a hit arrived with (before the extra bits were cleared), or -1. */
    public static int rawOf(Object hit) {
        if (RAW.isEmpty()) return -1;
        Integer v = RAW.get(hit);
        return v != null ? v : -1;
    }

    /** Hit.roll exit: vanilla recomputes the head value on the server (0 for firearms); keep the shooter's. */
    public static void rolled(Object hit, boolean kept) {
        if (!kept || !packetBallistic || hitDataField == null) return;
        int raw = rawOf(hit);
        if (raw < 0 || !TargetedWound.isBallistic(raw) || (raw & TargetedWound.HEAD_MASK) == 0) return;
        try {
            if (hitDataField.get(hit) instanceof CombatManager.HitData d && d.hitHead() == 0) {
                hitDataField.set(hit, new CombatManager.HitData((byte) (raw & TargetedWound.HEAD_MASK), d.hitLegs(), d.isIgnoreDamage(),
                    d.isPiercedTargetDamageReduction(), d.isValidHitLocation()));
            }
        } catch (IllegalAccessException | RuntimeException e) {
            Log.errorOnce("keeping the head hit of a projectile", e);
        }
    }

    /**
     * Hit.process entry: the wound of a player lands on the body part the round hit, with the PvP damage model's
     * energy worked out here on the server (PvpDamage.beginServer).
     */
    public static void processEnter(Object hit, Object target) {
        if (!packetBallistic) return;
        if (!(target instanceof IsoPlayer p) || p instanceof IsoAnimal) return;
        if (BallisticsConfig.hitLocations) {
            int type = TargetedWound.partOf(rawOf(hit));
            if (type >= 0) TargetedWound.begin((IsoGameCharacter) p, type);
        }
        if (PvpDamage.appliesTo(p) && packetWeapon != null && packetWeapon.isAimedFirearm()) {
            PvpDamage.beginServer(packetShooter, p, WeaponBallisticsResolver.resolve(packetWeapon), pierced(hit));
        }
    }

    /** The hit's "went through another body first" flag (vanilla HitData.isPiercedTargetDamageReduction). */
    private static boolean pierced(Object hit) {
        if (hitDataField == null) return false;
        try {
            return hitDataField.get(hit) instanceof CombatManager.HitData d && d.isPiercedTargetDamageReduction();
        } catch (IllegalAccessException | RuntimeException e) {
            Log.errorOnce("reading the pierced flag of a hit", e);
            return false;
        }
    }

    /** True when the packet's hit lists can be read; usable additionally says whether the extra hit bits can. */
    private static boolean resolve(Object playerHitPacket) {
        if (!resolved) {
            resolved = true;
            try {
                packetsField = playerHitPacket.getClass().getDeclaredField("packets");
                packetsField.setAccessible(true);
                hitsField = PlayerHit.class.getDeclaredField("hits");
                hitsField.setAccessible(true);
                readable = true;
                usable = TargetedWound.available();
                try {
                    hitDataField = Hit.class.getDeclaredField("hitData");
                    hitDataField.setAccessible(true);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Log.warn("Hit.hitData not found (" + e + "); head hits of projectiles use vanilla's server-side head value");
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                readable = false;
                usable = false;
                Log.error("PlayerHitPacket.packets / PlayerHit.hits not found; the server applies vanilla's own hit rolls to projectile hits", e);
            }
        }
        return readable;
    }

    /** The hits of a sub-packet (validation), or null. */
    @SuppressWarnings("unchecked")
    public static List<Hit> hitsOf(PlayerHit p) {
        try {
            if (hitsField == null) {
                hitsField = PlayerHit.class.getDeclaredField("hits");
                hitsField.setAccessible(true);
            }
            return (List<Hit>) hitsField.get(p);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.errorOnce("reading the hits of a packet", e);
            return null;
        }
    }
}
