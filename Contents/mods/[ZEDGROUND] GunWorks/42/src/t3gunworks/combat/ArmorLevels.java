package t3gunworks.combat;

import java.util.ArrayList;
import java.util.List;

import t3gunworks.config.BallisticsConfig;
import zombie.characterTextures.BloodBodyPartType;
import zombie.characterTextures.BloodClothingType;
import zombie.characters.IsoGameCharacter;
import zombie.characters.WornItems.WornItems;
import zombie.inventory.InventoryItem;
import zombie.inventory.types.Clothing;
import zombie.scripting.objects.Item;

/**
 * Armour levels of the ZEDGROUND Armor Pack and what a body part wears against bullets.
 *
 * The level only matters once vanilla's bullet defence has stopped a round (BodyDamage.DamageFromWeapon, chance =
 * the part's bullet defence): the stopped round's impact takes pvpImpactShare[level] of the wound it would have
 * made, and a ZEDGROUND helmet breaks with helmetBreakChance[level]. Vests get holes the vanilla way (33% for bite
 * defence 100); helmets cannot have holes, so zombies never break them and only rounds do (PvpDamage.blocked).
 *
 * Items are matched by the start of their type (module-less), so every colour and strap / visor variant of one
 * piece shares a line. Armour that is not in the table (vanilla vests, the armoured pads) counts as level 0.
 */
public final class ArmorLevels {
    public enum Kind { HELMET, VEST, OTHER }

    /** One worn piece with bullet defence on a part. */
    public static final class Piece {
        public final Clothing item;
        public final Kind kind;
        public final int level;      // 1..3, 0 = not in the table
        public final float defence;  // bullet defence on the part (vanilla Clothing.getDefForPart)

        Piece(Clothing item, Kind kind, int level, float defence) {
            this.item = item;
            this.kind = kind;
            this.level = level;
            this.defence = defence;
        }

        public String describe() {
            String lv = level > 0 ? (kind == Kind.HELMET ? "helmet L" : "vest L") + level : "other";
            return item.getType() + "(" + lv + ", bullet " + Math.round(defence) + ", cond " + item.getCondition() + ")";
        }
    }

    /** Longest prefixes first: "BulletproofVest_Lynx-" must not catch the kits. */
    private static final String[][] TABLE = {
        {"BulletproofVest_Lynx_AssaultKit", "VEST", "3"},
        {"BulletproofVest_Lynx_HighMobilityKit", "VEST", "2"},
        {"BulletproofVest_Lynx-", "VEST", "1"},
        {"Helmet_RysT_Lynx", "HELMET", "3"},
        {"Military_Helmet_Defender", "HELMET", "2"},
        {"Military_Helmet_Patriot", "HELMET", "1"},
    };

    private ArmorLevels() {}

    public static Kind kindOf(String type) {
        if (type == null) return Kind.OTHER;
        for (String[] row : TABLE) if (type.startsWith(row[0])) return Kind.valueOf(row[1]);
        return Kind.OTHER;
    }

    public static int levelOf(String type) {
        if (type == null) return 0;
        for (String[] row : TABLE) if (type.startsWith(row[0])) return Integer.parseInt(row[2]);
        return 0;
    }

    /** Share of the would-be wound a stopped round's impact still takes (level 0 = armour without a level). */
    public static double impactShare(int level) {
        double[] t = BallisticsConfig.pvpImpactShare;
        return clamp01(t[level >= 1 && level <= 3 ? level : 0]);
    }

    public static double helmetBreakChance(int level) {
        return level >= 1 && level <= 3 ? clamp01(BallisticsConfig.helmetBreakChance[level]) : 0.0;
    }

    /** True when a roll in [0, 1) breaks a helmet of the given level. */
    public static boolean helmetBreaks(int level, double roll) {
        return roll < helmetBreakChance(level);
    }

    /** Pieces covering a body part (BodyPartType index) with bullet defence left there (no hole, condition > 0). */
    public static List<Piece> covering(IsoGameCharacter c, int partIndex) {
        List<Piece> out = new ArrayList<>();
        BloodBodyPartType part = BloodBodyPartType.FromIndex(partIndex);
        WornItems worn = c == null ? null : c.getWornItems();
        if (part == null || worn == null) return out;
        for (int i = 0; i < worn.size(); i++) {
            InventoryItem it = worn.get(i).getItem();
            if (!(it instanceof Clothing cl) || !covers(cl, part)) continue;
            float def = cl.getDefForPart(part, false, true);
            if (!(def > 0f)) continue;
            String type = cl.getType();
            out.add(new Piece(cl, kindOf(type), levelOf(type), def));
        }
        return out;
    }

    /** Every worn piece with bullet defence anywhere (for the log). */
    public static List<String> wornBallistic(IsoGameCharacter c) {
        List<String> out = new ArrayList<>();
        WornItems worn = c == null ? null : c.getWornItems();
        if (worn == null) return out;
        for (int i = 0; i < worn.size(); i++) {
            InventoryItem it = worn.get(i).getItem();
            if (!(it instanceof Clothing cl) || !(cl.getBulletDefense() > 0f)) continue;
            int lv = levelOf(cl.getType());
            Kind k = kindOf(cl.getType());
            String tag = lv > 0 ? (k == Kind.HELMET ? "helmet L" : "vest L") + lv : "other";
            out.add(cl.getType() + "(" + tag + ", cond " + cl.getCondition() + ", holes " + cl.getVisual().getHolesNumber() + ")");
        }
        return out;
    }

    /** The piece that decides the impact: the best (lowest share) of those on the part. */
    public static Piece best(List<Piece> pieces) {
        Piece best = null;
        for (Piece p : pieces) if (best == null || impactShare(p.level) < impactShare(best.level)) best = p;
        return best;
    }

    /** The ZEDGROUND helmet on the part, if any. */
    public static Piece helmet(List<Piece> pieces) {
        for (Piece p : pieces) if (p.kind == Kind.HELMET && p.level > 0) return p;
        return null;
    }

    static boolean covers(Clothing cl, BloodBodyPartType part) {
        Item script = cl.getScriptItem();
        ArrayList<BloodClothingType> types = script == null ? null : script.getBloodClothingType();
        if (types == null) return false;
        ArrayList<BloodBodyPartType> parts = BloodClothingType.getCoveredParts(types);
        return parts != null && parts.contains(part);
    }

    private static double clamp01(double v) {
        return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 0.0;
    }
}
