package t3gunworks.combat;

import t3gunworks.BallisticsUnits;
import t3gunworks.Log;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.weapon.BallisticProfile;
import zombie.characters.BodyDamage.BodyDamage;
import zombie.characters.BodyDamage.BodyPartType;
import zombie.characters.IsoGameCharacter;
import zombie.network.GameServer;
import zombie.network.ServerOptions;

/**
 * Bullet wounds on players from the round's kinetic energy (PvP damage model).
 *
 * Vanilla never uses the projectile for a player's wound: IsoPlayer.hitConsequences ends in
 * BodyDamage.DamageFromWeapon, which rolls weapon Min..MaxDamage * 15 again (x4 head/neck, x2 upper torso,
 * x PVPFirearmDamageModifier on a server) and lets clothing block the whole round by chance. So range,
 * calibre and the energy a round lost never mattered against players.
 *
 * With this model the overall health a wound takes is
 *   X = PvpDamageScale * sqrt(E0) * (v / v0) * damageMultiplier * part multiplier * (1 - armour) [* PVPFirearmDamageModifier / 50]
 * The server option is read relative to vanilla's default 50: vanilla multiplies its x15 roll by the raw value, so
 * the default 50 means "normal" there; here 50 = x1, 100 = x2, 0 = no PvP bullet damage.
 * sqrt of the muzzle energy times the speed ratio is the square root of the energy left on arrival. The part
 * receives X / damageModifier(part), so after vanilla's weighting (and DamageOverflow for what an emptied part
 * cannot take) the overall health drops by exactly X.
 *
 * Armour: vanilla's chance-to-block-everything is switched off for these wounds; instead the part's bullet
 * defence takes a fixed share off (BulletDefense 100 = PvpArmorReduction). Placeholder until the armour levels.
 *
 * Where the numbers come from:
 *   single player - DamageBridge knows the exact speed of the round when it hit
 *   multiplayer   - the server works it out from the distance with the profile's drag (v = v0 * e^(-k*x)),
 *                   times 0.6 for a round that went through another body; the client's numbers are not trusted
 * The wound is marked right before vanilla applies the hit (begin) and cleared after it (end).
 */
public final class PvpDamage {
    private static final int BULLET = 6;
    private static final double PIERCED_SPEED_KEEP = 0.6; // BallisticsManager: velocity * 0.6 after a body

    private static final ThreadLocal<Context> CTX = ThreadLocal.withInitial(Context::new);

    private static final class Context {
        IsoGameCharacter victim;
        BallisticProfile profile;
        double speedRatio;
        double distance;      // m, -1 when not known (single player)
        String source;
        boolean readingDefence;
        boolean applied;      // the current applyDamageFromWeapon call was rewritten
    }

    private PvpDamage() {}

    /** Whether the model handles a wound on this target at all. */
    public static boolean appliesTo(IsoGameCharacter target) {
        return BallisticsConfig.pvpDamageModel && target instanceof zombie.characters.IsoPlayer && !target.isAnimal();
    }

    /** Single player: marks the next bullet wound on victim with the round's exact speed ratio. */
    public static void begin(IsoGameCharacter victim, BallisticProfile profile, double speedRatio) {
        Context c = CTX.get();
        if (!appliesTo(victim) || profile == null) { clear(c); return; }
        c.victim = victim;
        c.profile = profile;
        c.speedRatio = clamp01(speedRatio);
        c.distance = -1;
        c.source = "projectile";
        c.applied = false;
    }

    /** Server: marks the next bullet wound on victim, speed worked out from the distance to the shooter. */
    public static void beginServer(IsoGameCharacter shooter, IsoGameCharacter victim, BallisticProfile profile, boolean pierced) {
        Context c = CTX.get();
        if (!appliesTo(victim) || profile == null || shooter == null) { clear(c); return; }
        double dx = victim.getX() - shooter.getX(), dy = victim.getY() - shooter.getY();
        double du = BallisticsUnits.levelsToMeters(victim.getZ()) - BallisticsUnits.levelsToMeters(shooter.getZ());
        double dist = Math.sqrt(dx * dx + dy * dy + du * du);
        c.victim = victim;
        c.profile = profile;
        c.speedRatio = serverSpeedRatio(profile, dist, pierced);
        c.distance = dist;
        c.source = pierced ? "server, pierced" : "server";
        c.applied = false;
    }

    public static void end() {
        clear(CTX.get());
    }

    /** Speed ratio a round keeps after dist metres of quadratic drag (dv/dx = -k*v), gravity ignored. */
    public static double serverSpeedRatio(BallisticProfile p, double dist, boolean pierced) {
        double k = p.drag;
        double r = Math.exp(-Math.max(0.0, k) * Math.max(0.0, dist));
        if (pierced) r *= PIERCED_SPEED_KEEP;
        return clamp01(r);
    }

    /**
     * BodyDamage.applyDamageFromWeapon entry: the damage the marked victim's part receives instead of vanilla's
     * roll. Returns vanilla's value for anything that is not a marked bullet wound.
     */
    public static float woundDamage(Object bodyDamage, int partIndex, float vanilla, int damageType) {
        Context c = CTX.get();
        c.applied = false;
        if (c.victim == null || damageType != BULLET || !(bodyDamage instanceof BodyDamage bd)) return vanilla;
        if (bd.getParentChar() != c.victim) return vanilla;
        float share = BodyPartType.getDamageModifyer(partIndex);
        if (!(share > 0f)) return vanilla;

        double base = baseDamage(c.profile, c.speedRatio);
        double part = partMultiplier(partIndex, c.profile);
        double defence = defence(c, partIndex);
        double armour = Math.min(1.0, Math.max(0.0, defence / 100.0)) * BallisticsConfig.pvpArmorReduction;
        double server = GameServer.server ? serverFactor(ServerOptions.getInstance().pvpFirearmDamageModifier.getValue()) : 1.0;
        double overall = base * part * (1.0 - armour) * server;
        float damage = (float) (overall / share);
        c.applied = true;
        if (BallisticsConfig.logVerbose()) {
            Log.info(String.format("pvp wound: %s part=%s %s sqrtE0=%.1f speed=%.2f%s base=%.1f partMul=%.2f defence=%.0f armour=%.2f pvpMod=%.2f -> overall %.1f, part damage %.1f (vanilla roll %.1f)",
                c.victim, BodyPartType.ToString(BodyPartType.FromIndex(partIndex)), c.profile.category,
                Math.sqrt(c.profile.energy(c.profile.muzzleVelocity)), c.speedRatio,
                c.distance >= 0 ? String.format(" dist=%.1fm (%s)", c.distance, c.source) : " (" + c.source + ")",
                base, part, defence, armour, server, overall, damage, vanilla));
        }
        return damage;
    }

    /** Vanilla default of the server option PVPFirearmDamageModifier (ServerOptions, range 0..500). */
    static final double VANILLA_PVP_FIREARM_MODIFIER = 50.0;
    private static double loggedModifier = Double.NaN;

    /** PVPFirearmDamageModifier as a multiplier of the model: 50 (the default) = 1.0. */
    public static double serverFactor(double modifier) {
        if (!Double.isFinite(modifier) || modifier < 0) modifier = VANILLA_PVP_FIREARM_MODIFIER;
        double f = modifier / VANILLA_PVP_FIREARM_MODIFIER;
        if (modifier != loggedModifier) {
            loggedModifier = modifier;
            Log.info(String.format("pvp model: server PVPFirearmDamageModifier=%.2f -> damage x%.2f (50 = x1)", modifier, f));
        }
        return f;
    }

    /** True while the current applyDamageFromWeapon call carries a model wound (DamageOverflow uses vanilla shares). */
    public static boolean appliedFor(Object bodyDamage) {
        Context c = CTX.get();
        return c.applied && bodyDamage instanceof BodyDamage bd && bd.getParentChar() == c.victim;
    }

    /**
     * IsoGameCharacter.getBodyPartClothingDefense exit: no chance to block the whole round for a marked
     * wound (the defence becomes a fixed reduction in woundDamage instead).
     */
    public static float clothingDefence(Object character, boolean bullet, float vanilla) {
        if (!bullet) return vanilla;
        Context c = CTX.get();
        if (c.victim == null || c.readingDefence || character != c.victim) return vanilla;
        return 0f;
    }

    /** K * sqrt(muzzle energy) * speed ratio * the profile's damage multiplier. */
    public static double baseDamage(BallisticProfile p, double speedRatio) {
        double e0 = p.energy(p.muzzleVelocity);
        return BallisticsConfig.pvpDamageScale * Math.sqrt(Math.max(0.0, e0)) * clamp01(speedRatio) * p.damageMultiplier;
    }

    /**
     * Hit area multipliers (PUBG's table, shared by every gun class) with the head multiplier and a body bonus for
     * full-power and heavy rifles from the sandbox.
     */
    public static double partMultiplier(int partIndex, BallisticProfile p) {
        BodyPartType t = BodyPartType.FromIndex(partIndex);
        if (t == null) return 1.0;
        double head = BallisticsConfig.pvpHeadMultiplier;
        double body = isHeavyRifle(p) ? BallisticsConfig.pvpRifleBodyMultiplier : 1.0;
        return switch (t) {
            case Head -> head;
            case Neck -> 0.75 * head;
            case Torso_Upper -> 1.10 * body;
            case Torso_Lower, Groin -> 1.00 * body;
            case UpperArm_L, UpperArm_R, UpperLeg_L, UpperLeg_R -> 0.60;
            case ForeArm_L, ForeArm_R, LowerLeg_L, LowerLeg_R -> 0.50;
            case Hand_L, Hand_R, Foot_L, Foot_R -> 0.30;
            default -> 1.0;
        };
    }

    /** Full-power and heavy rifle templates (AmmoBallisticsResolver); packs can opt in with the same category. */
    public static boolean isHeavyRifle(BallisticProfile p) {
        return p != null && ("full-power rifle".equals(p.category) || "heavy rifle".equals(p.category));
    }

    private static double defence(Context c, int partIndex) {
        if (!(BallisticsConfig.pvpArmorReduction > 0.0)) return 0.0;
        c.readingDefence = true;
        try {
            return c.victim.getBodyPartClothingDefense(partIndex, false, true);
        } catch (RuntimeException e) {
            Log.errorOnce("reading bullet defence for a pvp wound", e);
            return 0.0;
        } finally {
            c.readingDefence = false;
        }
    }

    private static void clear(Context c) {
        c.victim = null;
        c.profile = null;
        c.applied = false;
        c.readingDefence = false;
    }

    private static double clamp01(double v) {
        return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 0.0;
    }
}
