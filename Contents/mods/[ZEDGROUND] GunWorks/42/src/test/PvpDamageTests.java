import java.lang.reflect.Field;
import java.util.ArrayList;

import t3gunworks.combat.ArmorLevels;
import t3gunworks.combat.DamageOverflow;
import t3gunworks.combat.PvpDamage;
import t3gunworks.combat.PvpLog;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.network.ServerHits;
import t3gunworks.network.HitNesting;
import t3gunworks.weapon.AmmoBallisticsResolver;
import t3gunworks.weapon.BallisticProfile;
import zombie.characterTextures.BloodBodyPartType;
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
        BallisticsConfig.pvpHeadMultiplier = 2.35;
        BallisticsConfig.pvpRifleBodyMultiplier = 1.3;
        PvpLog.fileEnabled = false; // no game file system here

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
        String line = PvpLog.lastLine();
        check(line != null && line.contains("result=PIERCED") && line.contains("part=Torso_Upper") && line.contains("wound=44.")
            && line.contains("ammo=intermediate rifle"), "pvp log line of a wound: " + line);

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

        // armour stopping a round: only the marked victim's bullet block (scratch = false) counts
        check(!PvpDamage.blocked(victim, BloodBodyPartType.Torso_Upper, false), "not marked: vanilla hole roll");
        PvpDamage.begin(victim, rifle, 1.0);
        check(!PvpDamage.blocked(victim, BloodBodyPartType.Torso_Upper, true), "zombie scratch hole roll untouched");
        check(!PvpDamage.blocked(other, BloodBodyPartType.Torso_Upper, false), "other characters untouched");
        check(!PvpDamage.blocked(victim, "Torso_Upper", false), "not a body part");
        PvpDamage.end();

        // armour levels of the ZEDGROUND Armor Pack (every colour / strap / visor variant)
        String[][] levels = {
            {"ZGHelmet_Lv1_Green_On", "HELMET", "1"}, {"ZGHelmet_Lv1_Desert_Off", "HELMET", "1"},
            {"ZGHelmet_Lv2_Desert_On", "HELMET", "2"}, {"ZGHelmet_Lv2_Green_Off", "HELMET", "2"},
            {"ZGHelmet_Lv3_Green_On", "HELMET", "3"}, {"ZGHelmet_Lv3_Desert_Off", "HELMET", "3"},
            {"ZGBulletproofVest_Lv1_Green", "VEST", "1"}, {"ZGBulletproofVest_Lv1_Desert", "VEST", "1"},
            {"ZGBulletproofVest_Lv2_Green", "VEST", "2"}, {"ZGBulletproofVest_Lv2_Desert", "VEST", "2"},
            {"ZGBulletproofVest_Lv3_Green", "VEST", "3"}, {"ZGBulletproofVest_Lv3_Desert", "VEST", "3"},
            {"ElbowPads_Lynx_Armored-Green", "OTHER", "0"}, {"KneePads_Lynx_Armored-Desert", "OTHER", "0"},
            {"Military_Helmet_Patriot-Green", "OTHER", "0"}, {"BulletproofVest_Lynx-Green", "OTHER", "0"}, // old IDs are gone
            {"Vest_BulletArmy", "OTHER", "0"}, {"Hat_Army", "OTHER", "0"},
        };
        for (String[] l : levels) {
            check(ArmorLevels.kindOf(l[0]).name().equals(l[1]) && ArmorLevels.levelOf(l[0]) == Integer.parseInt(l[2]),
                l[0] + " = " + l[1] + " L" + l[2] + ", got " + ArmorLevels.kindOf(l[0]) + " L" + ArmorLevels.levelOf(l[0]));
        }
        check(ArmorLevels.kindOf(null) == ArmorLevels.Kind.OTHER && ArmorLevels.levelOf(null) == 0, "no type");

        // impact of a stopped round = the wound it would have made x the level's share
        check(near(ArmorLevels.impactShare(1), 0.45, 1e-9) && near(ArmorLevels.impactShare(2), 0.30, 1e-9)
            && near(ArmorLevels.impactShare(3), 0.15, 1e-9) && near(ArmorLevels.impactShare(0), 0.45, 1e-9), "impact shares 0.45/0.30/0.15, other 0.45");
        double chest556 = PvpDamage.baseDamage(rifle, 1.0) * PvpDamage.partMultiplier(CHEST, rifle);
        check(near(PvpDamage.impactLoss(chest556, 1), 19.9, 0.1), "5.56 chest on Lv.1 vest: impact 19.9, got " + PvpDamage.impactLoss(chest556, 1));
        check(near(PvpDamage.impactLoss(chest556, 3), 6.6, 0.1), "5.56 chest on Lv.3 vest: impact 6.6");
        double chest308 = PvpDamage.baseDamage(fullPower, 1.0) * PvpDamage.partMultiplier(CHEST, fullPower);
        check(near(PvpDamage.impactLoss(chest308, 1), 37.8, 0.2), ".308 chest on Lv.1 vest: impact 37.8, got " + PvpDamage.impactLoss(chest308, 1));
        double head556 = PvpDamage.baseDamage(rifle, 1.0) * PvpDamage.partMultiplier(HEAD, rifle);
        check(near(PvpDamage.impactLoss(head556, 2), 28.4, 0.2), "5.56 head on Lv.2 helmet: impact 28.4, got " + PvpDamage.impactLoss(head556, 2));
        check(PvpDamage.impactLoss(-5, 1) == 0.0, "never negative");
        BallisticsConfig.pvpImpactShare[2] = 7.0;
        check(near(ArmorLevels.impactShare(2), 1.0, 1e-9), "share clamped to 1");
        BallisticsConfig.pvpImpactShare[2] = 0.30;

        // helmet break roll: 90 / 60 / 33 %
        check(ArmorLevels.helmetBreaks(1, 0.89) && !ArmorLevels.helmetBreaks(1, 0.90), "Lv.1 breaks below 0.90");
        check(ArmorLevels.helmetBreaks(2, 0.59) && !ArmorLevels.helmetBreaks(2, 0.61), "Lv.2 breaks below 0.60");
        check(ArmorLevels.helmetBreaks(3, 0.32) && !ArmorLevels.helmetBreaks(3, 0.34), "Lv.3 breaks below 0.33");
        check(!ArmorLevels.helmetBreaks(0, 0.0) && !ArmorLevels.helmetBreaks(4, 0.0), "no level, no break roll");

        // hits per trigger pull: min(MaxHitCount, pellets * (1 + penetration))
        check(ServerHits.allowedHits(1, 1, 0) == 1, "pistol 1");
        check(ServerHits.allowedHits(2, 1, 1) == 2, "AR 2");
        check(ServerHits.allowedHits(9, 9, 0) == 9, "shotgun 9");
        check(ServerHits.allowedHits(1, 1, 2) == 1, "MaxHitCount 1 caps a penetrating rifle");
        check(ServerHits.allowedHits(5, 1, 2) == 3, "penetration caps a high MaxHitCount");
        check(ServerHits.allowedHits(0, 0, -1) == 1, "never below 1");

        // Hit.process nesting: the two-argument helper must not restart or end the hit
        check(HitNesting.depth() == 0, "nesting starts at 0");
        check(HitNesting.enter(), "outer Hit.process begins the hit");
        check(!HitNesting.enter(), "inner helper does not begin a hit");
        check(!HitNesting.exit(), "inner helper exit does not end the hit");
        check(HitNesting.exit(), "outer exit ends the hit");
        check(HitNesting.depth() == 0, "back to 0");
        check(HitNesting.exit() && HitNesting.depth() == 0, "unbalanced exit stays at 0");
        check(HitNesting.enter() && HitNesting.exit(), "next hit begins and ends again");

        System.out.println("PvpDamageTests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
