import t3gunworks.effects.BulletSoundMath;

/** Offline checks for 1.7.0: impact noise radius / limits and near-miss geometry, classification and throttle. */
public class NoiseTests {
    static int passed, failed;
    static void check(boolean ok, String what) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + what); } }
    static void eq(long a, long b, String what) { check(a == b, what + " (got " + a + ", want " + b + ")"); }
    static void near(double a, double b, double tol, String what) { check(Math.abs(a - b) <= tol, what + " (got " + a + ", want " + b + ")"); }

    static double e(double grams, double v) { return BulletSoundMath.energy(grams, v); }

    public static void main(String[] args) {
        // ---- radius table: Physical Bullets' .22 4, 9mm 6, 5.56 10 tiles, with GunWorks' own profiles at the muzzle
        eq(BulletSoundMath.noiseRadius(e(2.6, 370), 1.0), 4, ".22 rimfire 178 J");
        eq(BulletSoundMath.noiseRadius(e(8.0, 360), 1.0), 6, "9mm handgun 518 J");
        eq(BulletSoundMath.noiseRadius(e(4.0, 900), 1.0), 10, "5.56 intermediate 1620 J");
        eq(BulletSoundMath.noiseRadius(e(10.0, 830), 1.0), 13, ".308 full power 3445 J (cap)");
        eq(BulletSoundMath.noiseRadius(e(45.0, 880), 1.0), 13, "heavy rifle capped at 13");
        eq(BulletSoundMath.noiseRadius(e(3.5, 400), 1.0), 5, "buckshot pellet 280 J");
        // clamps and scale
        eq(BulletSoundMath.noiseRadius(0, 1.0), 2, "spent round still makes the minimum");
        eq(BulletSoundMath.noiseRadius(Double.NaN, 1.0), 2, "NaN energy -> minimum");
        eq(BulletSoundMath.noiseRadius(-50, 1.0), 2, "negative energy -> minimum");
        eq(BulletSoundMath.noiseRadius(e(8.0, 360), 2.0), 12, "scale 2 doubles 9mm");
        eq(BulletSoundMath.noiseRadius(e(45.0, 880), 2.0), 26, "scale 2 raises the cap to 26");
        eq(BulletSoundMath.noiseRadius(e(45.0, 880), 3.0), 39, "scale 3 cap 39");
        eq(BulletSoundMath.noiseRadius(e(8.0, 360), 0.25), 2, "scale 0.25: 9mm 1.5 -> minimum 2");
        eq(BulletSoundMath.noiseRadius(e(45.0, 880), 0.5), 13, "scale below 1 keeps the cap at 13");
        // monotonic in energy
        int prev = 0;
        boolean mono = true;
        for (int j = 0; j <= 20000; j += 250) {
            int r = BulletSoundMath.noiseRadius(j, 1.0);
            if (r < prev) mono = false;
            prev = r;
        }
        check(mono, "radius never shrinks with more energy");

        // ---- shooter proximity
        check(BulletSoundMath.nearShooter(2.9, 0), "2.9 tiles: inside the gunshot");
        check(!BulletSoundMath.nearShooter(3.0, 0), "3.0 tiles: outside (strict)");
        check(BulletSoundMath.nearShooter(2, 2), "2,2 diagonal = 2.83");
        check(!BulletSoundMath.nearShooter(2.2, 2.2), "2.2,2.2 diagonal = 3.11");

        // ---- per-shot book
        BulletSoundMath.ShotNoises book = new BulletSoundMath.ShotNoises();
        check(book.admit(1, 10, 10, 6), "first noise of shot 1");
        check(!book.admit(1, 11, 10, 6), "same radius within 4 tiles merged");
        check(!book.admit(1, 12, 12, 5), "quieter within 4 tiles merged");
        check(book.admit(1, 12, 10, 8), "louder within 4 tiles kept");
        check(book.admit(1, 16.1, 10, 6), "4.1 tiles from the nearest kept");
        check(book.admit(1, 30, 30, 6), "far away kept");
        check(book.admit(1, 40, 40, 6), "5th");
        check(book.admit(1, 50, 50, 6), "6th");
        check(!book.admit(1, 60, 60, 6), "7th refused (6 per pull)");
        eq(book.count(), 6, "count at the limit");
        check(book.admit(2, 11, 10, 6), "new shot resets (same spot as shot 1)");
        eq(book.count(), 1, "count restarts");
        check(book.admit(-7, 11, 10, 6), "NPC keys (negative) are their own pulls");
        eq(book.dropped, 3, "dropped counter");

        // ---- near miss geometry: shooter at origin, muzzle 1.38 m, round along +x at head height 1.5
        BulletSoundMath.Pass p = new BulletSoundMath.Pass();
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, 20, 2, 1.5, false, p);
        eq(p.reject, BulletSoundMath.OK, "passes 2 m beside at 20 m");
        near(p.distance, 2.0, 1e-9, "closest distance");
        near(p.along, 20.0, 1e-9, "along");
        near(p.x, 20.0, 1e-9, "closest point x");
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, 20, 3.6, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_FAR, "3.6 m away: too far");
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, 20, 3.5, 1.5, false, p);
        eq(p.reject, BulletSoundMath.OK, "exactly 3.5 m: heard");
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, 3, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_TOO_CLOSE_TO_MUZZLE, "3 m from the muzzle: none");
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, 4, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.OK, "4 m from the muzzle: heard");
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, -10, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_BEHIND, "listener behind the shooter");
        BulletSoundMath.pass(0, 0, 1.5, 15, 0, 1.5, 0, 20, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_SHORT, "round stopped at 15 m, listener at 20 m");
        BulletSoundMath.pass(0, 0, 1.5, 100, 0, 1.5, 0, 20, 0.1, 1.5, true, p);
        eq(p.reject, BulletSoundMath.REJECT_HIT, "round that hit the listener");
        // height counts: 2 m beside and 3 m above the head -> 3.6 m
        BulletSoundMath.pass(0, 0, 4.5, 100, 0, 4.5, 0, 20, 2, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_FAR, "round over a roof 3 m above");
        // a live step: segment from 18 m to 22 m (alongStart 18) beside the head at x=20
        BulletSoundMath.pass(18, 0, 1.5, 22, 0, 1.5, 18, 20, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.OK, "live step passing the listener");
        near(p.along, 20.0, 1e-9, "live step along = start + piece");
        BulletSoundMath.pass(10, 0, 1.5, 14, 0, 1.5, 10, 20, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_SHORT, "live step before the listener: wait");
        BulletSoundMath.pass(22, 0, 1.5, 26, 0, 1.5, 22, 20, 1, 1.5, false, p);
        eq(p.reject, BulletSoundMath.REJECT_BEHIND, "live step already past");
        BulletSoundMath.pass(5, 5, 1.5, 5, 5, 1.5, 0, 5, 5, 1.5, false, p);
        check(Double.isFinite(p.distance), "zero-length piece is safe");

        // ---- classification (real-world speed and energy at the closest point)
        eq(BulletSoundMath.soundKind(300, 720), BulletSoundMath.WHIZZ, "subsonic rifle whizzes");
        eq(BulletSoundMath.soundKind(343, 2000), BulletSoundMath.WHIZZ, "exactly the speed of sound: whizz");
        eq(BulletSoundMath.soundKind(360, 518), BulletSoundMath.CRACK_LIGHT, "9mm at the muzzle: light crack");
        eq(BulletSoundMath.soundKind(900, 1620), BulletSoundMath.CRACK_HEAVY, "5.56: heavy crack");
        eq(BulletSoundMath.soundKind(900, 1499.9), BulletSoundMath.CRACK_LIGHT, "just under 1500 J: light");
        eq(BulletSoundMath.soundKind(Double.NaN, 5000), BulletSoundMath.WHIZZ, "unknown speed: whizz");
        // a 9mm slows below Mach 1 after ~30 m of drag (k 0.0016/m)
        double v30 = BulletSoundMath.speedAfter(360, 0.0016, 30);
        check(v30 < 343.5 && v30 > 342, "9mm at 30 m ~343 m/s (" + v30 + ")");
        eq(BulletSoundMath.soundKind(BulletSoundMath.speedAfter(360, 0.0016, 50), 0), BulletSoundMath.WHIZZ, "9mm at 50 m whizzes");
        near(BulletSoundMath.speedAfter(900, 0.001, 0), 900, 1e-9, "no distance, no loss");
        near(BulletSoundMath.speedAfter(900, -1, 100), 900, 1e-9, "negative drag ignored");
        eq(BulletSoundMath.SOUND_NAMES.length, 3, "three sound names");
        check(BulletSoundMath.SOUND_NAMES[BulletSoundMath.CRACK_HEAVY].equals("GunWorks_CrackHeavy"), "heavy crack name");

        // ---- volume
        near(BulletSoundMath.volume(1.0, 0), 1.0, 1e-9, "point blank full volume");
        near(BulletSoundMath.volume(1.0, 3.5), 0.6, 1e-9, "edge 0.6");
        near(BulletSoundMath.volume(1.0, 10), 0.6, 1e-9, "beyond the edge clamps");
        near(BulletSoundMath.volume(2.0, 0), 2.0, 1e-9, "max 2");
        near(BulletSoundMath.volume(5.0, 0), 2.0, 1e-9, "capped at 2");
        near(BulletSoundMath.volume(0, 1), 0, 1e-9, "volume 0 silent");
        near(BulletSoundMath.volume(Double.NaN, 1), 1.0 * (1 - 0.4 / 3.5), 1e-9, "NaN base -> 1");

        // ---- throttle
        BulletSoundMath.Throttle th = new BulletSoundMath.Throttle();
        check(th.allow(1000, false), "first allowed");
        th.played(1000, false);
        check(!th.allow(1069, false), "69 ms later refused");
        check(th.allow(1070, false), "70 ms later allowed");
        th.played(1070, true);
        check(!th.allow(1200, true), "pellet 130 ms after a pellet refused");
        check(th.allow(1200, false), "single round 130 ms after a pellet allowed");
        check(th.allow(1320, true), "pellet 250 ms after a pellet allowed");

        System.out.println("NoiseTests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
