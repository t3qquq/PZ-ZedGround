package t3gunworks.combat;

import java.util.ArrayList;
import java.util.List;

import t3gunworks.Log;
import t3gunworks.config.BallisticsConfig;
import zombie.characterTextures.BloodBodyPartType;
import zombie.characters.BodyDamage.BodyDamage;
import zombie.characters.BodyDamage.BodyPart;
import zombie.characters.BodyDamage.BodyPartType;
import zombie.characters.IsoGameCharacter;
import zombie.characters.IsoPlayer;
import zombie.core.logger.LoggerManager;
import zombie.core.logger.ZLogger;
import zombie.inventory.types.Clothing;

/**
 * One line per PvP bullet hit in Zomboid/Logs/<start time>_gunworks_pvp.txt, written wherever the wound is applied
 * (the server in multiplayer, the game in single player). Vanilla's <start time>_pvp.txt (PVPLogTool) stays as it
 * is, but its damage is vanilla's roll, not the wound the model made.
 *
 *   PvP hit: shooter="a" victim="b" weapon=Base.AssaultRifle ammo=intermediate rifle dist=34.2m (server)
 *     part=Torso_Upper result=STOPPED armour=[...] by=... impact=0.30 -> 13.3 hole=+ZGBulletproofVest_Lv1_Green
 *     hp 100.0->86.7 wound=none worn=[...] killed=no
 *
 * The same line goes to console.txt / server-console.txt when the DebugLog option (or the verbose switch) is on.
 */
public final class PvpLog {
    /** Off in the unit tests (no game file system). */
    public static volatile boolean fileEnabled = true;
    private static ZLogger logger;
    private static volatile String lastLine;

    private PvpLog() {}

    static void write(PvpDamage.Context c) {
        String line = line(c);
        lastLine = line;
        if (BallisticsConfig.logVerbose()) Log.info(line);
        if (!fileEnabled) return;
        try {
            if (logger == null) logger = LoggerManager.getLogger("gunworks_pvp");
            logger.write(line);
        } catch (Throwable t) {
            fileEnabled = false;
            Log.errorOnce("opening the gunworks_pvp log", t);
        }
    }

    static String line(PvpDamage.Context c) {
        StringBuilder sb = new StringBuilder(320);
        sb.append("PvP hit: shooter=\"").append(name(c.shooter)).append("\" victim=\"").append(name(c.victim)).append('"');
        sb.append(" weapon=").append(c.weapon == null ? "?" : c.weapon);
        if (c.profile != null) sb.append(" ammo=").append(c.profile.category);
        if (c.distance >= 0) sb.append(String.format(" dist=%.1fm", c.distance));
        sb.append(" (").append(c.source).append(')');
        sb.append(String.format(" speed=%.2f", c.speedRatio));
        sb.append(" part=").append(c.part >= 0 ? BodyPartType.ToString(BodyPartType.FromIndex(c.part)) : "?");

        if (c.blocked) {
            sb.append(" result=STOPPED armour=[").append(c.armour).append("] by=").append(c.decidedBy);
            sb.append(String.format(" impact=%.2f -> %.1f", c.impactShare, c.impact));
            if (c.helmet != null) {
                sb.append(String.format(" helmet=%s roll=%.2f chance=%.2f %s", c.helmet, c.helmetRoll, c.helmetChance,
                    c.helmetBroken ? "BROKEN" : "kept"));
            }
        } else {
            sb.append(" result=PIERCED armour=[").append(c.armour == null ? "none" : c.armour).append(']');
            sb.append(String.format(" wound=%.1f (part damage %.1f, vanilla roll %.1f)", c.woundOverall, c.woundPartDamage, c.vanillaRoll));
        }

        String holes = newHoles(c);
        if (!holes.isEmpty()) sb.append(" hole=").append(holes);

        BodyDamage bd = c.victim.getBodyDamage();
        float after = -1f;
        if (bd != null) {
            bd.calculateOverallHealth();
            after = bd.getOverallBodyHealth();
        }
        sb.append(String.format(" hp %.1f->%.1f", c.overallBefore, after));
        sb.append(" injury=").append(injury(bd, c.part));
        List<String> worn = ArmorLevels.wornBallistic(c.victim);
        sb.append(" worn=[").append(worn.isEmpty() ? "none" : String.join(", ", worn)).append(']');
        boolean dead;
        try { dead = c.victim.isDead(); } catch (Throwable t) { dead = false; }
        sb.append(" killed=").append(dead || (bd != null && after <= 0f) ? "yes" : "no");
        return sb.toString();
    }

    /** Pieces on the part that got a hole during this hit (vanilla's hole roll or a round that went through). */
    private static String newHoles(PvpDamage.Context c) {
        if (c.part < 0) return "";
        BloodBodyPartType bp = BloodBodyPartType.FromIndex(c.part);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < c.watched.size(); i++) {
            Clothing cl = c.watched.get(i);
            float before = c.holesBefore.get(i);
            if (before <= 0f && cl.getVisual().getHole(bp) > 0f) out.add("+" + cl.getType());
        }
        return String.join(",", out);
    }

    private static String injury(BodyDamage bd, int part) {
        if (bd == null || part < 0) return "?";
        BodyPart p = bd.getBodyPart(BodyPartType.FromIndex(part));
        if (p == null) return "?";
        List<String> out = new ArrayList<>();
        if (p.haveBullet()) out.add("bullet");
        if (p.bleeding()) out.add("bleeding");
        if (p.isDeepWounded()) out.add("deep");
        if (p.getFractureTime() > 0f) out.add("fracture");
        out.add(String.format("partHp %.1f", p.getHealth()));
        return String.join(",", out);
    }

    /** The last line written (tests, console checks). */
    public static String lastLine() { return lastLine; }

    static String name(IsoGameCharacter ch) {
        if (ch == null) return "?";
        if (ch instanceof IsoPlayer p) {
            String u = p.getUsername();
            if (u != null && !u.isEmpty()) return u;
            try {
                String d = p.getDisplayName();
                if (d != null && !d.isEmpty()) return d;
            } catch (Throwable t) { /* no name yet */ }
        }
        return String.valueOf(ch);
    }
}
