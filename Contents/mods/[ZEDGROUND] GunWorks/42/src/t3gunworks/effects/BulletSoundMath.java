package t3gunworks.effects;

/**
 * Pure arithmetic of the two bullet sounds (no game classes, unit-tested offline).
 *
 * Numbers and rules come from Physical Bullets 1.5.7 (Alkanshel, Steam Workshop 3839695306), reused for
 * ZEDGROUND with the author's permission:
 *
 *   impact noise  - a round that stops in cover or the ground is heard by zombies within
 *                   round((1.5 + 0.2 * sqrt(J)) * scale) tiles, clamped to 2 .. round(13 * max(1, scale));
 *                   nothing within 3 tiles of the shooter (the gunshot already covers it); at most 6 per
 *                   trigger pull, and a noise within 4 tiles of a louder (or equal) one of the same pull is dropped
 *   near miss     - a round that passes within 3.5 m of the listener's head, at least 4 m in front of its
 *                   muzzle, cracks (faster than sound: heavy from 1500 J, else light) or whizzes (subsonic);
 *                   volume = base * (1 - 0.4 * d / 3.5), at most 2; one sound per 70 ms, pellets per 250 ms
 *
 * Metric space as everywhere in GunWorks: x, y in tiles (= metres), u = height in metres.
 */
public final class BulletSoundMath {

    // ---- impact noise ----
    public static final int NOISE_MIN = 2;
    public static final int NOISE_MAX = 13;
    public static final double NOISE_BASE = 1.5;
    public static final double NOISE_PER_SQRT_J = 0.2;
    public static final double NOISE_SHOOTER_SKIP = 3.0;
    public static final int NOISE_PER_SHOT = 6;
    public static final double NOISE_MERGE = 4.0;

    // ---- near miss ----
    public static final double FLYBY_RANGE = 3.5;
    public static final double FLYBY_MIN_ALONG = 4.0;
    public static final double HEAD_HEIGHT = 1.5;
    public static final double SPEED_OF_SOUND = 343.0;
    public static final double HEAVY_CRACK_J = 1500.0;
    public static final double MAX_VOLUME = 2.0;
    public static final long THROTTLE_MS = 70;
    public static final long PELLET_THROTTLE_MS = 250;

    public static final int WHIZZ = 0, CRACK_LIGHT = 1, CRACK_HEAVY = 2;
    public static final String[] SOUND_NAMES = { "GunWorks_Whizz", "GunWorks_CrackLight", "GunWorks_CrackHeavy" };

    /** Hearing radius in tiles of a round stopping with energyJ real-world joules. */
    public static int noiseRadius(double energyJ, double scale) {
        double e = Double.isFinite(energyJ) ? Math.max(0.0, energyJ) : 0.0;
        double s = Double.isFinite(scale) ? Math.max(0.0, scale) : 1.0;
        int r = (int) Math.round((NOISE_BASE + NOISE_PER_SQRT_J * Math.sqrt(e)) * s);
        int cap = (int) Math.round(NOISE_MAX * Math.max(1.0, s));
        return Math.max(NOISE_MIN, Math.min(cap, r));
    }

    /** True when the impact is so close to the shooter that its own gunshot already covers it. */
    public static boolean nearShooter(double dx, double dy) {
        return dx * dx + dy * dy < NOISE_SHOOTER_SKIP * NOISE_SHOOTER_SKIP;
    }

    /**
     * Noises of the current trigger pull. One instance per machine; a new key starts a new pull. Not thread
     * safe (game thread / server main thread only).
     */
    public static final class ShotNoises {
        private long key = Long.MIN_VALUE;
        private int count;
        private final double[] xs = new double[NOISE_PER_SHOT], ys = new double[NOISE_PER_SHOT];
        private final int[] rs = new int[NOISE_PER_SHOT];
        public long dropped;

        /** True when a noise of radius r at x, y may be made for pull key (and records it). */
        public boolean admit(long shotKey, double x, double y, int r) {
            if (shotKey != key) {
                key = shotKey;
                count = 0;
            }
            if (count >= NOISE_PER_SHOT) { dropped++; return false; }
            for (int i = 0; i < count; i++) {
                double dx = x - xs[i], dy = y - ys[i];
                if (dx * dx + dy * dy < NOISE_MERGE * NOISE_MERGE && r <= rs[i]) { dropped++; return false; }
            }
            xs[count] = x;
            ys[count] = y;
            rs[count] = r;
            count++;
            return true;
        }

        public int count() { return count; }
    }

    // ------------------------------------------------------------------------------- near miss

    /** Result of {@link #pass}. */
    public static final class Pass {
        /** Distance along the path from the muzzle to the closest point, and the closest distance to the head. */
        public double along, distance;
        /** Closest point of the path to the head (metric). */
        public double x, y, u;
        /** 0 = the round passes close enough, else a REJECT_* reason. */
        public int reject;
    }

    public static final int OK = 0, REJECT_BEHIND = 1, REJECT_SHORT = 2, REJECT_FAR = 3, REJECT_TOO_CLOSE_TO_MUZZLE = 4, REJECT_HIT = 5;
    public static final String[] REJECT_NAMES = { "ok", "behind the shooter", "stopped before reaching the listener",
        "passed too far away", "too close to the muzzle", "hit the listener" };

    /**
     * A straight piece of path from (ax, ay, au) to (bx, by, bu) that starts alongStart metres after the muzzle,
     * against a listener whose head is at (hx, hy, hu). Used for a whole remote shot (muzzle to end point) and
     * for one simulation step of a live round. hitListener marks a piece that ends in the listener's own body.
     */
    public static Pass pass(double ax, double ay, double au, double bx, double by, double bu, double alongStart,
                            double hx, double hy, double hu, boolean hitListener, Pass out) {
        Pass p = out != null ? out : new Pass();
        double sx = bx - ax, sy = by - ay, su = bu - au;
        double len2 = sx * sx + sy * sy + su * su;
        double t;
        if (len2 < 1e-12) {
            t = 0.0;
        } else {
            t = ((hx - ax) * sx + (hy - ay) * sy + (hu - au) * su) / len2;
        }
        double len = Math.sqrt(len2);
        double tc = Math.max(0.0, Math.min(1.0, t));
        p.x = ax + sx * tc;
        p.y = ay + sy * tc;
        p.u = au + su * tc;
        double dx = hx - p.x, dy = hy - p.y, du = hu - p.u;
        p.distance = Math.sqrt(dx * dx + dy * dy + du * du);
        p.along = alongStart + len * tc;
        // behind the start: behind the shooter (whole shot), or already passed (one step of a live round)
        if (t < 0.0) p.reject = REJECT_BEHIND;
        else if (t > 1.0) p.reject = REJECT_SHORT;
        else if (hitListener) p.reject = REJECT_HIT;
        else if (p.along < FLYBY_MIN_ALONG) p.reject = REJECT_TOO_CLOSE_TO_MUZZLE;
        else if (p.distance > FLYBY_RANGE) p.reject = REJECT_FAR;
        else p.reject = OK;
        return p;
    }

    /** Which sound a round makes: real-world speed in m/s and kinetic energy in J at the closest point. */
    public static int soundKind(double realSpeed, double energyJ) {
        if (!(realSpeed > SPEED_OF_SOUND)) return WHIZZ;
        return energyJ >= HEAVY_CRACK_J ? CRACK_HEAVY : CRACK_LIGHT;
    }

    /** Emitter volume for a pass at distance d (m) with the sandbox volume base. */
    public static double volume(double base, double d) {
        double b = Double.isFinite(base) ? Math.max(0.0, base) : 1.0;
        double dd = Double.isFinite(d) ? Math.max(0.0, Math.min(FLYBY_RANGE, d)) : FLYBY_RANGE;
        return Math.min(MAX_VOLUME, b * (1.0 - 0.4 * dd / FLYBY_RANGE));
    }

    /** Real-world speed a round keeps after dist metres of quadratic drag (dv/dx = -k v), gravity ignored. */
    public static double speedAfter(double muzzleSpeed, double dragPerMeter, double dist) {
        return muzzleSpeed * Math.exp(-Math.max(0.0, dragPerMeter) * Math.max(0.0, dist));
    }

    /** Kinetic energy in joules. */
    public static double energy(double massGrams, double speed) {
        return 0.5 * (Math.max(0.0, massGrams) / 1000.0) * speed * speed;
    }

    /** One fly-by sound per 70 ms; after a pellet, none for 250 ms (a shotgun cracks once, not nine times). */
    public static final class Throttle {
        private long last = Long.MIN_VALUE / 2, lastPellet = Long.MIN_VALUE / 2;

        public boolean allow(long nowMs, boolean pellet) {
            if (nowMs - last < THROTTLE_MS) return false;
            if (pellet && nowMs - lastPellet < PELLET_THROTTLE_MS) return false;
            return true;
        }

        public void played(long nowMs, boolean pellet) {
            last = nowMs;
            if (pellet) lastPellet = nowMs;
        }
    }

    private BulletSoundMath() {}
}
