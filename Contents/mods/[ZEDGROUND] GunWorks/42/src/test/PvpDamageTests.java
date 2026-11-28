import java.lang.reflect.Field;
import java.util.ArrayList;

import t3gunworks.combat.DamageOverflow;
import t3gunworks.combat.PvpDamage;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.network.ServerHits;
import t3gunworks.weapon.AmmoBallisticsResolver;
import t3gunworks.weapon.BallisticProfile;
import zombie.characters.BodyDamage.BodyDamage;
import zombie.characters.BodyDamage.BodyPart;
import zombie.characters.BodyDamage.BodyPartType;
import zombie.characters.IsoGameCharacter;
import zombie.characters.IsoPlayer;

/**
 * combat.PvpDamage (energy based player wounds) and ServerHits.allowedHits (hits per trigger pull), without a
 * world: profiles from AmmoBallisticsResolver, a bare IsoPlayer/BodyDamage with 17 full-health parts.
 * Run: java -cp tout2:GunWorks.jar:CP PvpDamageTests
 */
public class PvpDamageTests {
    static int passed, failed;
    static final int BULLET = 6;
    static final int HEAD = BodyPartType.ToIndex(BodyPartType.Head);
    static final int NECK = BodyPartType.ToIndex(BodyPartType.Neck);
    static final int CHEST = BodyPartType.ToIndex(BodyPartType.Torso_Upper);
    static final int BELLY = BodyPartType.ToIndex(BodyPartType.Torso_Lower);
    static final int HAND = BodyPartType.ToIndex(BodyPartType.Hand_L);
    static final int THIGH = BodyPartType.ToIndex(BodyPartType.UpperLeg_R);

    static void check(boolean ok, String what) { if (ok) passed++; else { failed++; System.out.println("FAIL " + what); } }
    static boolean near(double a, double b, double tol) { return Math.abs(a - b) < tol; }

    static Object alloc(Class<?> c) throws Exception {
        Field u = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        u.setAccessible(true);
        return ((sun.misc.Unsafe) u.get(null)).allocateInstance(c);
    }

    static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) { /* superclass */ }
        }
        throw new NoSuchFieldException(name);
    }

    static BodyDamage body(IsoGameCharacter owner) throws Exception {
        BodyDamage bd = (BodyDamage) alloc(BodyDamage.class);
        ArrayList<BodyPart> parts = new ArrayList<>();
        for (int i = 0; i < BodyPartType.ToIndex(BodyPartType.MAX); i++) {
            BodyPart p = (BodyPart) alloc(BodyPart.class);
            p.SetHealth(100f);
            parts.add(p);
        }
        field(BodyDamage.class, "bodyParts").set(bd, parts);
        field(BodyDamage.class, "parentChar").set(bd, owner);
        bd.calculateOverallHealth();
        return bd;
    }

    /** One wound the way the game applies it: our applyDamageFromWeapon entry advice, vanilla AddDamage, exit advice. */
    static float shot(BodyDamage bd, int part, float vanilla) {
        float d = PvpDamage.woundDamage(bd, part, vanilla, BULLET);
        DamageOverflow.enter(bd, part, d, BULLET);
        bd.getBodyParts().get(part).ReduceHealth(d);
        DamageOverflow.exit(bd);
        bd.calculateOverallHealth();
        return bd.getOverallBodyHealth();
    }

    public static void main(String[] args) throws Exception {
        BallisticsConfig.debugLog = false;
        BallisticsConfig.verbose = false;
        BallisticsConfig.pvpDamageModel = true;
        BallisticsConfig.pvpDamageScale = 1.0;
        BallisticsConfig.pvpHeadMultiplier = 2.35;
        BallisticsConfig.pvpRifleBodyMultiplier = 1.3;
        BallisticsConfig.pvpArmorReduction = 0.0; // a bare test player has no clothing to read

        BallisticProfile rifle = AmmoBallisticsResolver.resolve("base:bullets_556", 1, 30, 1.6, 0);
        BallisticProfile pistol = AmmoBallisticsResolver.resolve("base:bullets_9mm", 1, 15, 1.0, 0);
        BallisticProfile fullPower = AmmoBallisticsResolver.resolve("base:bullets_308", 1, 40, 3.0, 0);
        BallisticProfile buck = AmmoBallisticsResolver.resolve("base:shotgun_shells", 9, 12, 2.2, 1.0);

        // base damage = sqrt(muzzle energy) * speed ratio
        check(near(PvpDamage.baseDamage(rifle, 1.0), 40.2, 0.1), "5.56 base 40.2, got " + PvpDamage.baseDamage(rifle, 1.0));
        check(near(PvpDamage.baseDamage(pistol, 1.0), 22.8, 0.1), "9mm base 22.8");
        check(near(PvpDamage.baseDamage(fullPower, 1.0), 58.7, 0.1), ".308 base 58.7");
        check(near(PvpDamage.baseDamage(buck, 1.0), 16.7, 0.1), "buckshot pellet 16.7");
        check(near(PvpDamage.baseDamage(rifle, 0.5), 20.1, 0.1), "half speed halves the damage");
        BallisticsConfig.pvpDamageScale = 2.0;
        check(near(PvpDamage.baseDamage(rifle, 1.0), 80.5, 0.1), "scale doubles");
        BallisticsConfig.pvpDamageScale = 1.0;

        // server option PVPFirearmDamageModifier is read relative to vanilla's default 50
        check(near(PvpDamage.serverFactor(50), 1.0, 1e-9), "PVPFirearmDamageModifier 50 = x1");
        check(near(PvpDamage.serverFactor(100), 2.0, 1e-9), "PVPFirearmDamageModifier 100 = x2");
        check(near(PvpDamage.serverFactor(3), 0.06, 1e-9), "PVPFirearmDamageModifier 3 = x0.06");
        check(PvpDamage.serverFactor(0) == 0.0, "PVPFirearmDamageModifier 0 = no damage");
        check(near(PvpDamage.serverFactor(Double.NaN), 1.0, 1e-9), "broken value falls back to the default");

        // hit areas
        check(near(PvpDamage.partMultiplier(HEAD, rifle), 2.35, 1e-9), "head 2.35");
        check(near(PvpDamage.partMultiplier(NECK, rifle), 1.7625, 1e-9), "neck 0.75 * head");
        check(near(PvpDamage.partMultiplier(CHEST, rifle), 1.1, 1e-9), "chest 1.1");
        check(near(PvpDamage.partMultiplier(CHEST, fullPower), 1.43, 1e-9), "full-power chest 1.1 * 1.3");
        check(near(PvpDamage.partMultiplier(HEAD, fullPower), 2.35, 1e-9), "rifle bonus not on the head");
        check(near(PvpDamage.partMultiplier(THIGH, fullPower), 0.6, 1e-9), "rifle bonus not on limbs");
        check(near(PvpDamage.partMultiplier(HAND, rifle), 0.3, 1e-9), "hand 0.3");
        check(PvpDamage.isHeavyRifle(fullPower) && !PvpDamage.isHeavyRifle(rifle) && !PvpDamage.isHeavyRifle(buck), "heavy rifle classes");

        // server speed from distance: v = v0 * e^(-k x), x0.6 after a body
        check(near(PvpDamage.serverSpeedRatio(rifle, 0, false), 1.0, 1e-9), "no distance, full speed");
        check(near(PvpDamage.serverSpeedRatio(rifle, 100, false), Math.exp(-0.1), 1e-9), "5.56 at 100 m");
        check(near(PvpDamage.serverSpeedRatio(rifle, 100, true), 0.6 * Math.exp(-0.1), 1e-9), "pierced keeps 0.6");
        check(PvpDamage.serverSpeedRatio(buck, 1e6, false) >= 0.0, "never negative");

        // wounds: the overall health drops by exactly the model's value (vanilla shares, overflow always on)
        IsoPlayer victim = (IsoPlayer) alloc(IsoPlayer.class);
        BodyDamage bd = body(victim);
        PvpDamage.begin(victim, rifle, 1.0);
        check(near(shot(bd, CHEST, 50f), 100 - 44.2, 0.1), "5.56 chest takes 44.2, got " + bd.getOverallBodyHealth());
        PvpDamage.end();

        bd = body(victim);
        PvpDamage.begin(victim, rifle, 1.0);
        check(near(shot(bd, HEAD, 50f), 100 - 94.5, 0.2), "5.56 head takes 94.5, got " + bd.getOverallBodyHealth());
        PvpDamage.end();

        bd = body(victim);
        PvpDamage.begin(victim, rifle, 1.0);
        check(near(shot(bd, HAND, 50f), 100 - 12.1, 0.1), "5.56 hand 12.1 (part empties, rest overflows), got " + bd.getOverallBodyHealth());
        PvpDamage.end();

        bd = body(victim);
        PvpDamage.begin(victim, rifle, 1.0);
        shot(bd, CHEST, 50f); shot(bd, CHEST, 50f);
        check(near(shot(bd, CHEST, 50f), 100 - 3 * 44.2, 0.5) || bd.getOverallBodyHealth() <= 0f, "three 5.56 to the chest kill");
        PvpDamage.end();

        // not marked: vanilla's damage passes through untouched
        bd = body(victim);
        check(PvpDamage.woundDamage(bd, CHEST, 37f, BULLET) == 37f, "unmarked wound keeps vanilla damage");
        PvpDamage.begin(victim, rifle, 1.0);
        check(PvpDamage.woundDamage(bd, CHEST, 37f, 2) == 37f, "a cut is not a bullet wound");
        IsoPlayer other = (IsoPlayer) alloc(IsoPlayer.class);
        check(PvpDamage.woundDamage(body(other), CHEST, 37f, BULLET) == 37f, "another character keeps vanilla damage");
        PvpDamage.end();
        BallisticsConfig.pvpDamageModel = false;
        PvpDamage.begin(victim, rifle, 1.0);
        check(PvpDamage.woundDamage(bd, CHEST, 37f, BULLET) == 37f, "model off keeps vanilla damage");
        PvpDamage.end();
        BallisticsConfig.pvpDamageModel = true;

        // vanilla's chance to block the round is off only for the marked victim's bullet defence
        PvpDamage.begin(victim, rifle, 1.0);
        check(PvpDamage.clothingDefence(victim, true, 100f) == 0f, "marked victim: no block chance");
        check(PvpDamage.clothingDefence(victim, false, 100f) == 100f, "bite/blade defence unchanged");
        check(PvpDamage.clothingDefence(other, true, 100f) == 100f, "other characters unchanged");
        PvpDamage.end();
        check(PvpDamage.clothingDefence(victim, true, 100f) == 100f, "after end unchanged");

        // hits per trigger pull: min(MaxHitCount, pellets * (1 + penetration))
        check(ServerHits.allowedHits(1, 1, 0) == 1, "pistol 1");
        check(ServerHits.allowedHits(2, 1, 1) == 2, "AR 2");
        check(ServerHits.allowedHits(9, 9, 0) == 9, "shotgun 9");
        check(ServerHits.allowedHits(1, 1, 2) == 1, "MaxHitCount 1 caps a penetrating rifle");
        check(ServerHits.allowedHits(5, 1, 2) == 3, "penetration caps a high MaxHitCount");
        check(ServerHits.allowedHits(0, 0, -1) == 1, "never below 1");

        System.out.println("PvpDamageTests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
