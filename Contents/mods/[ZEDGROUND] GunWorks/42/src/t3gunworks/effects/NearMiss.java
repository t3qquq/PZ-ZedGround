package t3gunworks.effects;

import t3gunworks.BallisticsUnits;
import t3gunworks.Log;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.projectile.BallisticProjectile;
import t3gunworks.weapon.BallisticProfile;
import t3gunworks.weapon.WeaponBallisticsResolver;
import zombie.audio.BaseSoundEmitter;
import zombie.characters.IsoGameCharacter;
import zombie.characters.IsoPlayer;
import zombie.inventory.InventoryItem;
import zombie.inventory.types.HandWeapon;
import zombie.iso.IsoObject;
import zombie.iso.IsoWorld;
import zombie.network.GameServer;
import zombie.network.fields.hit.TracerInfo;

/**
 * Near-miss sound: the crack (supersonic) or whizz (subsonic) of a round passing close to the local player
 * (rules in BulletSoundMath). Client / single player only; nothing here ever runs on a dedicated server.
 *
 * Two sources of rounds:
 *   another player's shot  - vanilla relays the shot's end points (TracerInfo, one per pellet) to the other
 *                            clients inside the hit packet; TracerInfo.process is patched (ClientPatches) and the
 *                            straight line from the shooter to each end point is tested. The packet leaves when
 *                            every pellet has landed, so the sound comes flight time + ping after the shot.
 *   an NPC round           - NpcBallistics flies it here (authoritative in single player, a visual replay on
 *                            multiplayer clients); every simulation step is tested as it happens.
 */
public final class NearMiss {
    private static final BulletSoundMath.Throttle THROTTLE = new BulletSoundMath.Throttle();
    private static final BulletSoundMath.Pass PASS = new BulletSoundMath.Pass();
    /** Muzzle height above the feet of a standing / crouching shooter (MuzzleResolver's fallback). */
    private static final double MUZZLE_STANDING = 1.38, MUZZLE_SNEAKING = 1.0;
    private static final double UNKNOWN_SPEED = 400.0, UNKNOWN_MASS = 8.0;
    private static boolean firstLogged;
    public static long played, throttled, rejected;

    private NearMiss() {}

    /** ClientPatches.RemoteTracer: vanilla is about to draw another player's tracer to (endX, endY, endZ). */
    public static void remoteTracer(Object tracerObj, Object wielderObj) {
        if (!BallisticsConfig.nearMiss || GameServer.server) return;
        if (!(tracerObj instanceof TracerInfo t) || !(wielderObj instanceof IsoPlayer shooter)) return;
        try {
            if (!t.hasEndPosition || shooter.isLocal()) return;
            IsoPlayer me = listener();
            if (me == null || me == shooter) return;
            double ox = shooter.getX(), oy = shooter.getY();
            double ou = BallisticsUnits.levelsToMeters(shooter.getZ()) + (shooter.isSneaking() ? MUZZLE_SNEAKING : MUZZLE_STANDING);
            double ex = t.endX, ey = t.endY, eu = BallisticsUnits.levelsToMeters(t.endZ);
            double hx = me.getX(), hy = me.getY(), hu = headOf(me);
            // a round ending inside the listener hit them: the hit itself is heard, not a fly-by
            double dex = ex - hx, dey = ey - hy, deu = eu - (hu - 0.6);
            boolean hitMe = dex * dex + dey * dey < 0.36 && Math.abs(deu) < 1.2;
            BulletSoundMath.pass(ox, oy, ou, ex, ey, eu, 0.0, hx, hy, hu, hitMe, PASS);
            if (PASS.reject != BulletSoundMath.OK) {
                reject("remote " + shooter.getUsername());
                return;
            }
            BallisticProfile prof = profileOf(shooter);
            double speed, energy;
            boolean pellet;
            if (prof != null) {
                speed = BulletSoundMath.speedAfter(prof.muzzleVelocity, prof.drag * BallisticsConfig.dragScale, PASS.along);
                energy = prof.energy(speed);
                pellet = prof.pelletCount > 1;
            } else {
                speed = UNKNOWN_SPEED;
                energy = BulletSoundMath.energy(UNKNOWN_MASS, speed);
                pellet = false;
            }
            play(PASS, speed, energy, pellet, "remote " + shooter.getUsername());
        } catch (RuntimeException | LinkageError e) {
            Log.errorOnce("near miss (remote shot)", e);
        }
    }

    /**
     * One simulation step of a live NPC round, from (ax, ay, au) to its current position. Marks the round done once
     * it has passed the listener (or the listener is behind it). shooter may be null (visual replays).
     */
    public static void liveStep(BallisticProjectile p, double ax, double ay, double au, double alongStart,
                                boolean pellet, IsoGameCharacter hit) {
        if (p.nearMissDone || !BallisticsConfig.nearMiss || GameServer.server) return;
        try {
            IsoPlayer me = listener();
            if (me == null) { p.nearMissDone = true; return; }
            for (int i = 0; i < p.ignoreCount; i++) if (p.ignore[i] == me) { p.nearMissDone = true; return; }
            double hx = me.getX(), hy = me.getY(), hu = headOf(me);
            BulletSoundMath.pass(ax, ay, au, p.position.x, p.position.y, p.position.u, alongStart, hx, hy, hu, hit == me, PASS);
            switch (PASS.reject) {
                case BulletSoundMath.REJECT_SHORT -> {
                    // not there yet: the next step decides (a round that dies first never sounds)
                    return;
                }
                case BulletSoundMath.OK -> {
                    p.nearMissDone = true;
                    double speed = p.speed() / Math.max(0.01, BallisticsConfig.velocityScale);
                    double energy = p.massGrams > 0 ? BulletSoundMath.energy(p.massGrams, speed) : 0.0;
                    play(PASS, speed, energy, pellet, "npc round");
                }
                default -> {
                    p.nearMissDone = true;
                    reject("npc round");
                }
            }
        } catch (RuntimeException | LinkageError e) {
            p.nearMissDone = true;
            Log.errorOnce("near miss (npc round)", e);
        }
    }

    private static void play(BulletSoundMath.Pass pass, double realSpeed, double energyJ, boolean pellet, String what) {
        long now = System.currentTimeMillis();
        if (!THROTTLE.allow(now, pellet)) { throttled++; return; }
        int kind = BulletSoundMath.soundKind(realSpeed, energyJ);
        String name = BulletSoundMath.SOUND_NAMES[kind];
        float vol = (float) BulletSoundMath.volume(BallisticsConfig.nearMissVolume, pass.distance);
        if (vol <= 0.001f) return;
        BaseSoundEmitter em = IsoWorld.instance.getFreeEmitter((float) pass.x, (float) pass.y, (float) BallisticsUnits.metersToLevels(pass.u));
        if (em == null) {
            Log.warnOnce("near-miss-emitter", "near miss: no free sound emitter; sound skipped");
            return;
        }
        long h = em.playSoundImpl(name, (IsoObject) null);
        if (h == 0L) {
            Log.warnOnce("near-miss-missing-" + name, "near miss: sound " + name + " did not play (missing from media/scripts/GunWorks_sounds.txt?)");
            return;
        }
        em.setVolume(h, vol);
        THROTTLE.played(now, pellet);
        played++;
        if (!firstLogged) {
            firstLogged = true;
            Log.info(String.format("near miss: first one played (%s, %s, passed %.1f m from you, %.0f m from the muzzle, %.0f m/s, %.0f J)",
                name, what, pass.distance, pass.along, realSpeed, energyJ));
        } else if (BallisticsConfig.logVerbose()) {
            Log.info(String.format("near miss: %s (%s) passed %.1f m from you, %.0f m from the muzzle, %.0f m/s, %.0f J, volume %.2f",
                name, what, pass.distance, pass.along, realSpeed, energyJ, vol));
        }
    }

    private static void reject(String what) {
        rejected++;
        if (BallisticsConfig.logVerbose() && PASS.reject != BulletSoundMath.REJECT_BEHIND) {
            Log.info(String.format("near miss: no sound for %s, %s (%.1f m away, %.1f m from the muzzle)",
                what, BulletSoundMath.REJECT_NAMES[PASS.reject], PASS.distance, PASS.along));
        }
    }

    /** The player who listens on this machine (split screen: the first local player), alive. */
    private static IsoPlayer listener() {
        IsoPlayer p = IsoPlayer.getInstance();
        return p != null && !p.isDead() ? p : null;
    }

    private static double headOf(IsoGameCharacter c) {
        double feet = BallisticsUnits.levelsToMeters(c.getZ());
        return feet + (c.isSneaking() ? 1.0 : BulletSoundMath.HEAD_HEIGHT);
    }

    private static BallisticProfile profileOf(IsoPlayer shooter) {
        InventoryItem it = shooter.getPrimaryHandItem();
        if (it instanceof HandWeapon w && w.isAimedFirearm()) return WeaponBallisticsResolver.resolve(w);
        return null;
    }

    public static String stats() {
        return "near miss: played=" + played + " throttled=" + throttled + " rejected=" + rejected
            + " on=" + BallisticsConfig.nearMiss + " volume=" + BallisticsConfig.nearMissVolume;
    }
}
