package t3gunworks.effects;

import t3gunworks.BallisticsUnits;
import t3gunworks.Log;
import t3gunworks.config.BallisticsConfig;
import zombie.WorldSoundManager;

/**
 * Impact noise: where a round stops in cover or the ground, zombies hear it (BulletSoundMath has the rules).
 *
 * Authority: the noise is made where the hit is authoritative, so every client's zombies react the same way.
 *   single player            BallisticsManager (player rounds) and NpcBallistics (NPC rounds), locally
 *   multiplayer, player      the server, from the end points (TracerInfo) in the shot's hit packet (ServerHits)
 *   multiplayer, NPC         the server, where NpcBallistics flies the authoritative round
 * WorldSoundManager.addSound on the server sends the sound to the clients (GameServer.sendWorldSound), so
 * shooting clients never make it themselves.
 */
public final class ImpactNoise {
    private static final BulletSoundMath.ShotNoises BOOK = new BulletSoundMath.ShotNoises();
    private static boolean firstLogged;
    public static long made, skippedNearShooter;

    private ImpactNoise() {}

    /**
     * A round stopped at (x, y, u) (metric) with energyJ real-world joules.
     *
     * @param source   the shooter (sound source; may be null)
     * @param shotKey  identifies the trigger pull (player rounds: shot sequence, NPC rounds: negative launch id,
     *                 server: per packet), for the per-pull limit
     * @param shooterX shooter position, for the "too close to the shooter" rule
     */
    public static void emit(Object source, double x, double y, double u, double energyJ, long shotKey,
                            double shooterX, double shooterY, String what) {
        if (!BallisticsConfig.impactNoise) return;
        try {
            if (!Double.isFinite(x + y + u)) return;
            if (BulletSoundMath.nearShooter(x - shooterX, y - shooterY)) {
                skippedNearShooter++;
                return;
            }
            int r = BulletSoundMath.noiseRadius(energyJ, BallisticsConfig.impactNoiseScale);
            if (!BOOK.admit(shotKey, x, y, r)) {
                if (BallisticsConfig.logVerbose()) {
                    Log.info(String.format("impact noise (%s): skipped at %.1f,%.1f r=%d (shot %d already has %d noise(s) nearby or at the limit)",
                        what, x, y, r, shotKey, BOOK.count()));
                }
                return;
            }
            int tx = (int) Math.floor(x), ty = (int) Math.floor(y);
            int tz = BallisticsUnits.levelOf(u + 1e-6);
            WorldSoundManager.instance.addSound(source, tx, ty, tz, r, r);
            made++;
            if (!firstLogged) {
                firstLogged = true;
                Log.info(String.format("impact noise: first one made (%s) at %d,%d,%d, heard within %d tiles (%.0f J)", what, tx, ty, tz, r, energyJ));
            } else if (BallisticsConfig.logVerbose()) {
                Log.info(String.format("impact noise (%s) at %d,%d,%d r=%d (%.0f J, shot %d)", what, tx, ty, tz, r, energyJ, shotKey));
            }
        } catch (RuntimeException | LinkageError e) {
            Log.errorOnce("impact noise", e);
        }
    }

    public static String stats() {
        return "impact noise: made=" + made + " nearShooter=" + skippedNearShooter + " merged/limited=" + BOOK.dropped
            + " on=" + BallisticsConfig.impactNoise + " scale=" + BallisticsConfig.impactNoiseScale;
    }
}
