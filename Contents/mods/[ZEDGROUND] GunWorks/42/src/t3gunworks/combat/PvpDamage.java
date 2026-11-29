package t3gunworks.combat;

import java.util.ArrayList;
import java.util.List;

import t3gunworks.BallisticsUnits;
import t3gunworks.Log;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.weapon.BallisticProfile;
import zombie.characterTextures.BloodBodyPartType;
import zombie.characters.BodyDamage.BodyDamage;
import zombie.characters.BodyDamage.BodyPartType;
import zombie.characters.IsoGameCharacter;
import zombie.characters.WornItems.WornItems;
import zombie.core.random.Rand;
import zombie.inventory.InventoryItem;
import zombie.inventory.types.Clothing;
import zombie.inventory.types.HandWeapon;
import zombie.network.GameClient;
import zombie.network.GameServer;
import zombie.network.ServerOptions;

/**
 * Bullet wounds on players from the round's kinetic energy (PvP damage model), and what armour does against them.
 *
 * Vanilla never uses the projectile for a player's wound: IsoPlayer.hitConsequences ends in
 * BodyDamage.DamageFromWeapon, which rolls weapon Min..MaxDamage * 15 again (x4 head/neck, x2 upper torso,
 * x PVPFirearmDamageModifier on a server). So range, calibre and the energy a round lost never mattered.
 *
 * A round that gets through (vanilla: random 0..99 >= the part's bullet defence) takes
 *   X = PVP_DAMAGE_SCALE (1) * sqrt(E0) * (v / v0) * damageMultiplier * part multiplier [* PVPFirearmDamageModifier / 50]
 * off the overall health. The server option is read relative to vanilla's default 50 (50 = x1, 100 = x2, 0 = none).
 * The part receives X / damageModifier(part), so after vanilla's weighting (and DamageOverflow for what an emptied
 * part cannot take) the overall health drops by exactly X.
 *
 * Armour (ArmorLevels): vanilla decides by chance whether the part's bullet defence stops the round (100 = always)
 * and then calls IsoGameCharacter.addHoleFromZombieAttacks(part, false). That call is the "round stopped" signal:
 *   - impact: no wound, but X * impactShare(level of the best piece on the part) is taken off the overall health
 *   - helmet: a ZEDGROUND helmet breaks (condition 0) with helmetBreakChance(level); vanilla's hole roll is skipped
 *     for it, so zombies (which never get here) cannot break it
 *   - anything else: vanilla's hole roll stays (a vest gets a hole on that part with 33% at bite defence 100)
 *
 * Where the numbers come from:
 *   single player - DamageBridge knows the exact speed of the round when it hit
 *   multiplayer   - the server works it out from the distance with the profile's drag (v = v0 * e^(-k*x)),
 *                   times 0.6 for a round that went through another body; the client's numbers are not trusted
 * The hit is marked right before vanilla applies it (begin) and cleared after it (end), which also writes the line
 * of the PvP log (PvpLog).
 */
public final class PvpDamage {
    private static final int BULLET = 6;
    private static final int HEAD = BodyPartType.ToIndex(BodyPartType.Head);
    private static final double PIERCED_SPEED_KEEP = 0.6; // BallisticsManager: velocity * 0.6 after a body

    private static final ThreadLocal<Context> CTX = ThreadLocal.withInitial(Context::new);

    /** Everything one hit on one player decided; read by PvpLog at the end. */
    static final class Context {
        IsoGameCharacter victim;
        IsoGameCharacter shooter;
        String weapon;
        BallisticProfile profile;
        double speedRatio;
        double distance;      // m, -1 when not known (single player)
        String source;
        boolean applied;      // the current applyDamageFromWeapon call was rewritten
        float overallBefore;

        int part = -1;        // body part the round met (BodyPartType index)
        String armour;        // pieces with bullet defence on that part before vanilla touched them
        final List<Clothing> watched = new ArrayList<>();
        final List<Float> holesBefore = new ArrayList<>();

        boolean pierced;
        double woundOverall;
        float woundPartDamage, vanillaRoll;

        boolean blocked;
        String decidedBy;
        double impactShare, impact;
        boolean impactApplying;

        String helmet;
        double helmetRoll = -1, helmetChance;
        boolean helmetBroken;
    }

    private PvpDamage() {}

    /** Whether the model handles a wound on this target at all. */
    public static boolean appliesTo(IsoGameCharacter target) {
        return BallisticsConfig.pvpDamageModel && target instanceof zombie.characters.IsoPlayer && !target.isAnimal();
    }

    /** Single player: marks the next bullet wound on victim with the round's exact speed ratio. */
    public static void begin(IsoGameCharacter victim, IsoGameCharacter shooter, HandWeapon weapon, BallisticProfile profile, double speedRatio) {
        Context c = CTX.get();
        clear(c);
        if (!appliesTo(victim) || profile == null) return;
        start(c, victim, shooter, weapon, profile);
        c.speedRatio = clamp01(speedRatio);
        c.distance = shooter == null ? -1 : distance(shooter, victim);
        c.source = "projectile";
    }

    /** Tests and callers without a shooter. */
    public static void begin(IsoGameCharacter victim, BallisticProfile profile, double speedRatio) {
        begin(victim, null, null, profile, speedRatio);
    }

    /** Server: marks the next bullet wound on victim, speed worked out from the distance to the shooter. */
    public static void beginServer(IsoGameCharacter shooter, IsoGameCharacter victim, HandWeapon weapon, BallisticProfile profile, boolean pierced) {
        Context c = CTX.get();
        clear(c);
        if (!appliesTo(victim) || profile == null || shooter == null) return;
        start(c, victim, shooter, weapon, profile);
        double dist = distance(shooter, victim);
        c.speedRatio = serverSpeedRatio(profile, dist, pierced);
        c.distance = dist;
        c.source = pierced ? "server, pierced" : "server";
    }

    private static void start(Context c, IsoGameCharacter victim, IsoGameCharacter shooter, HandWeapon weapon, BallisticProfile profile) {
        c.victim = victim;
        c.shooter = shooter;
        c.weapon = weapon == null ? null : weapon.getFullType();
        c.profile = profile;
        BodyDamage bd = victim.getBodyDamage();
        c.overallBefore = bd == null ? -1f : bd.getOverallBodyHealth();
    }

    /** Clears the mark and writes the PvP log line of the hit. */
    public static void end() {
        Context c = CTX.get();
        try {
            if (c.victim != null && (c.applied || c.pierced || c.blocked)) PvpLog.write(c);
        } catch (Throwable t) {
            Log.errorOnce("writing the pvp log", t);
        }
        clear(c);
    }

    private static double distance(IsoGameCharacter a, IsoGameCharacter b) {
        double dx = b.getX() - a.getX(), dy = b.getY() - a.getY();
        double du = BallisticsUnits.levelsToMeters(b.getZ()) - BallisticsUnits.levelsToMeters(a.getZ());
        return Math.sqrt(dx * dx + dy * dy + du * du);
    }

    /** Speed ratio a round keeps after dist metres of quadratic drag (dv/dx = -k*v), gravity ignored. */
    public static double serverSpeedRatio(BallisticProfile p, double dist, boolean pierced) {
        double k = p.drag;
        double r = Math.exp(-Math.max(0.0, k) * Math.max(0.0, dist));
        if (pierced) r *= PIERCED_SPEED_KEEP;
        return clamp01(r);
    }

    /**
     * BodyDamage.DamageFromWeapon entry, after the part is known: what the marked victim wears on it before vanilla
     * rolls the block and makes holes (for the log and to see which hole vanilla made).
     */
    public static void aboutToWound(Object bodyDamage, int partIndex) {
        Context c = CTX.get();
        if (c.victim == null || partIndex < 0 || !(bodyDamage instanceof BodyDamage bd) || bd.getParentChar() != c.victim) return;
        snapshot(c, partIndex);
    }

    private static void snapshot(Context c, int partIndex) {
        c.part = partIndex;
        c.watched.clear();
        c.holesBefore.clear();
        BloodBodyPartType bp = BloodBodyPartType.FromIndex(partIndex);
        WornItems worn = c.victim.getWornItems();
        if (bp != null && worn != null) {
            for (int i = 0; i < worn.size(); i++) {
                InventoryItem it = worn.get(i).getItem();
                if (it instanceof Clothing cl && ArmorLevels.covers(cl, bp)) {
                    c.watched.add(cl);
                    c.holesBefore.add(cl.getVisual().getHole(bp));
                }
            }
        }
        List<String> names = new ArrayList<>();
        for (ArmorLevels.Piece p : ArmorLevels.covering(c.victim, partIndex)) names.add(p.describe());
        c.armour = names.isEmpty() ? "none" : String.join(", ", names);
    }

    /** The overall health a round that gets through takes off (before DamageOverflow spreads it). */
    static double overallLoss(Context c, int partIndex) {
        double base = baseDamage(c.profile, c.speedRatio);
        double part = partMultiplier(partIndex, c.profile);
        double server = GameServer.server ? serverFactor(ServerOptions.getInstance().pvpFirearmDamageModifier.getValue()) : 1.0;
        return base * part * server;
    }

    /**
     * BodyDamage.applyDamageFromWeapon entry: the damage the marked victim's part receives instead of vanilla's
     * roll (a round that got through). Returns vanilla's value for anything that is not a marked bullet wound.
     */
    public static float woundDamage(Object bodyDamage, int partIndex, float vanilla, int damageType) {
        Context c = CTX.get();
        c.applied = false;
        if (c.victim == null || damageType != BULLET || !(bodyDamage instanceof BodyDamage bd)) return vanilla;
        if (bd.getParentChar() != c.victim) return vanilla;
        float share = BodyPartType.getDamageModifyer(partIndex);
        if (!(share > 0f)) return vanilla;

        if (c.part != partIndex) snapshot(c, partIndex);
        double overall = overallLoss(c, partIndex);
        float damage = (float) (overall / share);
        c.applied = true;
        c.pierced = true;
        c.woundOverall = overall;
        c.woundPartDamage = damage;
        c.vanillaRoll = vanilla;
        if (BallisticsConfig.logVerbose()) {
            Log.info(String.format("pvp wound: %s part=%s %s sqrtE0=%.1f speed=%.2f%s base=%.1f partMul=%.2f armour=[%s] -> overall %.1f, part damage %.1f (vanilla roll %.1f)",
                c.victim, BodyPartType.ToString(BodyPartType.FromIndex(partIndex)), c.profile.category,
                Math.sqrt(c.profile.energy(c.profile.muzzleVelocity)), c.speedRatio,
                c.distance >= 0 ? String.format(" dist=%.1fm (%s)", c.distance, c.source) : " (" + c.source + ")",
                baseDamage(c.profile, c.speedRatio), partMultiplier(partIndex, c.profile), c.armour, overall, damage, vanilla));
        }
        return damage;
    }

    /**
     * IsoGameCharacter.addHoleFromZombieAttacks entry. DamageFromWeapon calls it (with scratch = false) right after
     * the part's bullet defence stopped the round, so for the marked victim it means "armour stopped this round":
     * the impact is applied and a ZEDGROUND helmet rolls its break. Returns true to skip vanilla's hole roll (only
     * for a ZEDGROUND helmet, which the level roll replaces).
     */
    public static boolean blocked(Object character, Object bloodPart, boolean scratch) {
        Context c = CTX.get();
        if (c.victim == null || scratch || character != c.victim || c.blocked || c.pierced) return false;
        if (!(bloodPart instanceof BloodBodyPartType bp)) return false;
        int partIndex = bp.index();
        if (partIndex < 0 || partIndex >= BodyPartType.ToIndex(BodyPartType.MAX)) return false;
        if (c.part != partIndex) snapshot(c, partIndex);
        c.blocked = true;

        List<ArmorLevels.Piece> pieces = ArmorLevels.covering(c.victim, partIndex);
        ArmorLevels.Piece deciding = ArmorLevels.best(pieces);
        c.decidedBy = deciding == null ? "none" : deciding.describe();
        c.impactShare = ArmorLevels.impactShare(deciding == null ? 0 : deciding.level);

        boolean skipVanilla = false;
        ArmorLevels.Piece helmet = partIndex == HEAD ? ArmorLevels.helmet(pieces) : null;
        if (helmet != null) {
            c.helmet = helmet.describe();
            c.helmetChance = ArmorLevels.helmetBreakChance(helmet.level);
            c.helmetRoll = Rand.Next(0.0f, 1.0f);
            if (ArmorLevels.helmetBreaks(helmet.level, c.helmetRoll)) {
                breakItem(helmet.item);
                c.helmetBroken = true;
            }
            skipVanilla = true;
        }

        applyImpact(c, partIndex);
        return skipVanilla;
    }

    /** The overall health a stopped round still takes: the wound it would have made times the impact share. */
    public static double impactLoss(double woundOverall, int level) {
        return Math.max(0.0, woundOverall) * ArmorLevels.impactShare(level);
    }

    private static void applyImpact(Context c, int partIndex) {
        c.impact = Math.max(0.0, overallLoss(c, partIndex)) * c.impactShare;
        float share = BodyPartType.getDamageModifyer(partIndex);
        BodyDamage bd = c.victim.getBodyDamage();
        if (!(c.impact > 0.0) || !(share > 0f) || bd == null) return;
        float pain = bd.getInitialThumpPain() * BodyPartType.getPainModifyer(partIndex) * (float) c.impactShare;
        c.impactApplying = true;
        try {
            // damage type 0: no wound of any kind, only the part's health (and the server's damage sync)
            bd.applyDamageFromWeapon(partIndex, (float) (c.impact / share), 0, pain);
        } finally {
            c.impactApplying = false;
        }
    }

    /** Same as vanilla's BloodClothingType.setConditionAndSync: the server owns the item and tells the owner. */
    private static void breakItem(Clothing item) {
        if (GameClient.client) return;
        item.setCondition(0);
        if (GameServer.server) GameServer.sendItemStats(item);
    }

    /** True while PvpDamage applies the impact of a stopped round (DamageOverflow treats it like a model wound). */
    public static boolean impactFor(Object bodyDamage) {
        Context c = CTX.get();
        return c.impactApplying && bodyDamage instanceof BodyDamage bd && bd.getParentChar() == c.victim;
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

    /** K * sqrt(muzzle energy) * speed ratio * the profile's damage multiplier. */
    public static double baseDamage(BallisticProfile p, double speedRatio) {
        double e0 = p.energy(p.muzzleVelocity);
        return BallisticsConfig.PVP_DAMAGE_SCALE * Math.sqrt(Math.max(0.0, e0)) * clamp01(speedRatio) * p.damageMultiplier;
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

    private static void clear(Context c) {
        c.victim = null;
        c.shooter = null;
        c.weapon = null;
        c.profile = null;
        c.applied = false;
        c.part = -1;
        c.armour = null;
        c.watched.clear();
        c.holesBefore.clear();
        c.pierced = false;
        c.woundOverall = 0;
        c.woundPartDamage = 0;
        c.vanillaRoll = 0;
        c.blocked = false;
        c.decidedBy = null;
        c.impactShare = 0;
        c.impact = 0;
        c.impactApplying = false;
        c.helmet = null;
        c.helmetRoll = -1;
        c.helmetChance = 0;
        c.helmetBroken = false;
    }

    private static double clamp01(double v) {
        return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 0.0;
    }
}
