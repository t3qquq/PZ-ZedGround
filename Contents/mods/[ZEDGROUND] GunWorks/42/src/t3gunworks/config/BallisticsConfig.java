package t3gunworks.config;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

import t3gunworks.Log;
import zombie.SandboxOptions;
import zombie.ZomboidFileSystem;

/**
 * Two layers of settings.
 *
 * Gameplay values live in sandbox options (media/sandbox-options.txt, page "GunWorks"). In multiplayer the
 * server's values are synced to every client by the game, so everyone simulates the same ballistics and
 * a client cannot give itself flatter bullets.
 *
 * Personal/developer switches (debug drawing, logging) live in a small local file
 * Zomboid/GunWorks/settings.ini that is created on first start.
 */
public final class BallisticsConfig {

    // ---- gameplay (sandbox; defaults used until the sandbox is available) ----
    public static volatile boolean enabled = true;
    public static volatile double velocityScale = 0.4;
    public static volatile double damageFalloff = 0.5;
    public static volatile double maxDistanceCap = 200.0;
    public static volatile boolean penetration = true;
    /** Zero distance in metres; no sandbox option, only an ADS/scope mod sets it (BallisticsAPI.setCurrentZero). */
    public static volatile double zeroDistance = 0.0;
    public static volatile double spreadScale = 1.0;
    public static volatile boolean serverValidation = true;
    /** PvP damage model: player wounds from the round's energy (combat.PvpDamage) instead of vanilla's weapon roll. */
    public static volatile boolean pvpDamageModel = true;
    /** Head multiplier of the PvP model (the neck takes 0.75 of it). */
    public static volatile double pvpHeadMultiplier = 2.35;
    /** Torso and groin multiplier for full-power and heavy rifles. */
    public static volatile double pvpRifleBodyMultiplier = 1.3;
    /**
     * Armour against PvP rounds (combat.ArmorLevels). Vanilla's bullet defence still decides by chance whether a
     * round is stopped; a stopped round leaves no wound but its blunt impact takes this share of the wound it
     * would have made off the overall health. Index 1..3 = armour level, 0 = armour without a level.
     */
    public static final double[] pvpImpactShare = {0.45, 0.45, 0.30, 0.15};
    /** Chance that a ZEDGROUND helmet breaks (condition 0) when it stops a round. Index 1..3 = level. */
    public static final double[] helmetBreakChance = {0.0, 0.90, 0.60, 0.33};
    /** Rounds stopping in cover or the ground make a noise zombies hear (effects.ImpactNoise). */
    public static volatile boolean impactNoise = true;
    /** Crack / whizz of rounds passing close to the local player (effects.NearMiss). */
    public static volatile boolean nearMiss = true;
    /** Server-wide switch for the shot / wound / network log lines (same output as the verbose + network switches). */
    public static volatile boolean debugLog = true;

    // ---- gunplay of the ADS code (t3gunworks.ads.Gunplay); players cannot override these ----
    public static volatile boolean gunplay = true;
    /** Sway multiplier at Aiming 0 and 10 (ADS's own curve is 1.35 -> 0.70). */
    public static volatile double swayAimingL0 = 2.0, swayAimingL10 = 0.35;
    /** Recoil multiplier at Aiming 0 and 10 (ADS has none). */
    public static volatile double recoilAimingL0 = 1.8, recoilAimingL10 = 0.8;
    /** Share of the sway steady aim removes at Aiming 0 and 10 (ADS: 0.88 for everyone). */
    public static volatile double steadyCutL0 = 0.70, steadyCutL10 = 0.92;
    /** Breath hold seconds = base + perFitness * Fitness; refill seconds = base - perFitness * Fitness. */
    public static volatile double steadyHoldBase = 2.0, steadyHoldPerFitness = 0.3;
    public static volatile double steadyRefillBase = 6.0, steadyRefillPerFitness = 0.2;
    /** ADS handling, written over every player's ADS settings. */
    public static volatile boolean adsInertia = true, adsEyeBox = true, adsWeaponCollision = true;
    public static volatile double adsScopeZoom = 1.5;

    // ---- local developer switches ----
    public static volatile boolean debugTrajectories = false;
    public static volatile boolean debugImpacts = false;
    public static volatile boolean debugNetwork = false;
    /** Live hit capsules of nearby characters (GW_debug("hitboxes", true)); this session only, not saved. */
    public static volatile boolean debugHitboxes = false;
    public static volatile boolean verbose = false;
    public static volatile int tracerEvery = 0;
    public static volatile double debugLifetime = 4.0;

    /** Settled design values: they used to be sandbox options and nobody tunes them. */
    public static final double PROJECTILE_LIFETIME = 3.0;       // s, a round without its own lifetime is removed after this
    public static final double MAX_DISTANCE_MULTIPLIER = 3.0;   // flight distance = weapon range x this (pistol 15 -> 45 m)
    public static final double HEAD_DAMAGE_SHARE = 1.0;
    public static final double PVP_DAMAGE_SCALE = 1.0;          // overall health per sqrt(joule) left (5.56 at the muzzle: ~40); the server's PVPFirearmDamageModifier scales PvP damage         // share of a head wound that counts against overall health (vanilla 0.6)
    public static final double IMPACT_NOISE_SCALE = 1.0;        // multiplies the hearing radius of impact noises (9mm: 6 tiles)
    public static final double NEAR_MISS_VOLUME = 1.0;          // volume of the crack / whizz
    public static final double RECOIL_RAMP_MAX = 1.7;           // sideways kick multiplier reached after RECOIL_RAMP_TIME s of a held burst
    public static final double RECOIL_RAMP_TIME = 1.5;
    public static final double ADS_SPREAD_SCALE = 0.0;          // random dispersion on top of ADS's simulated hold (0: the hold decides)
    public static final double ADS_RAISE_SPEED = 1.0;
    public static final double ADS_STEADY_ZOOM = 1.2;           // zoom while holding the breath with iron sights / red dots
    public static final double ADS_IRON_MAG = 1.5;              // view magnification at full ADS with iron sights / red dots / 1x optics

    /** Physical constants that are not worth a setting. */
    public static final double GRAVITY = 9.81;           // m/s^2
    public static final double MIN_SPEED = 40.0;         // m/s, below this (or 25% of muzzle speed) a round is spent
    public static final double MAX_SEGMENT = 4.0;        // m, longest straight piece of a curved path
    public static final double LOW_OBSTACLE_HEIGHT = 1.0;// m, low walls / hoppable fences
    public static final double WINDOW_VELOCITY_KEEP = 0.85;

    private static final String[] SANDBOX_KEYS = {
        "Enabled", "VelocityScale", "DamageFalloff", "MaxDistanceCap", "Penetration", "SpreadScale",
        "ServerValidation", "PvpDamageModel", "PvpHeadMultiplier", "PvpRifleBodyMultiplier", "PvpImpactL1",
        "PvpImpactL2", "PvpImpactL3", "PvpImpactOther", "HelmetBreakL1", "HelmetBreakL2", "HelmetBreakL3",
        "DebugLog", "ImpactNoise", "NearMiss", "Gunplay", "SwayAimingL0", "SwayAimingL10",
        "RecoilAimingL0", "RecoilAimingL10", "SteadyCutL0", "SteadyCutL10", "SteadyHoldBase", "SteadyHoldPerFitness",
        "SteadyRefillBase", "SteadyRefillPerFitness", "AdsInertia", "AdsEyeBox", "AdsScopeZoom", "AdsWeaponCollision"
    };
    private static boolean sandboxWarned;

    /** Re-reads the sandbox values. Cheap (a few hash lookups); called about once a second. */
    public static void refreshSandbox() {
        try {
            SandboxOptions so = SandboxOptions.instance;
            if (so == null) return;
            enabled = bool(so, "Enabled", enabled);
            velocityScale = num(so, "VelocityScale", velocityScale, 0.05, 3);
            damageFalloff = num(so, "DamageFalloff", damageFalloff, 0, 1);
            maxDistanceCap = num(so, "MaxDistanceCap", maxDistanceCap, 10, 1000);
            penetration = bool(so, "Penetration", penetration);
            spreadScale = num(so, "SpreadScale", spreadScale, 0, 10);
            serverValidation = bool(so, "ServerValidation", serverValidation);
            pvpDamageModel = bool(so, "PvpDamageModel", pvpDamageModel);
            pvpHeadMultiplier = num(so, "PvpHeadMultiplier", pvpHeadMultiplier, 1, 5);
            pvpRifleBodyMultiplier = num(so, "PvpRifleBodyMultiplier", pvpRifleBodyMultiplier, 1, 3);
            pvpImpactShare[1] = num(so, "PvpImpactL1", pvpImpactShare[1], 0, 1);
            pvpImpactShare[2] = num(so, "PvpImpactL2", pvpImpactShare[2], 0, 1);
            pvpImpactShare[3] = num(so, "PvpImpactL3", pvpImpactShare[3], 0, 1);
            pvpImpactShare[0] = num(so, "PvpImpactOther", pvpImpactShare[0], 0, 1);
            helmetBreakChance[1] = num(so, "HelmetBreakL1", helmetBreakChance[1], 0, 1);
            helmetBreakChance[2] = num(so, "HelmetBreakL2", helmetBreakChance[2], 0, 1);
            helmetBreakChance[3] = num(so, "HelmetBreakL3", helmetBreakChance[3], 0, 1);
            debugLog = bool(so, "DebugLog", debugLog);
            impactNoise = bool(so, "ImpactNoise", impactNoise);
            nearMiss = bool(so, "NearMiss", nearMiss);
            gunplay = bool(so, "Gunplay", gunplay);
            swayAimingL0 = num(so, "SwayAimingL0", swayAimingL0, 0, 6);
            swayAimingL10 = num(so, "SwayAimingL10", swayAimingL10, 0, 6);
            recoilAimingL0 = num(so, "RecoilAimingL0", recoilAimingL0, 0, 5);
            recoilAimingL10 = num(so, "RecoilAimingL10", recoilAimingL10, 0, 5);
            steadyCutL0 = num(so, "SteadyCutL0", steadyCutL0, 0, 1);
            steadyCutL10 = num(so, "SteadyCutL10", steadyCutL10, 0, 1);
            steadyHoldBase = num(so, "SteadyHoldBase", steadyHoldBase, 0.5, 15);
            steadyHoldPerFitness = num(so, "SteadyHoldPerFitness", steadyHoldPerFitness, 0, 2);
            steadyRefillBase = num(so, "SteadyRefillBase", steadyRefillBase, 0.5, 30);
            steadyRefillPerFitness = num(so, "SteadyRefillPerFitness", steadyRefillPerFitness, 0, 2);
            adsInertia = bool(so, "AdsInertia", adsInertia);
            adsEyeBox = bool(so, "AdsEyeBox", adsEyeBox);
            adsScopeZoom = num(so, "AdsScopeZoom", adsScopeZoom, 1, 2.5);
            adsWeaponCollision = bool(so, "AdsWeaponCollision", adsWeaponCollision);
        } catch (Throwable t) {
            if (!sandboxWarned) { sandboxWarned = true; Log.error("reading sandbox options failed; defaults stay in use", t); }
        }
    }

    /** Shot / wound log lines: the local verbose switch or the sandbox DebugLog option. */
    public static boolean logVerbose() { return verbose || debugLog; }

    /** Network log lines: the local network switch or the sandbox DebugLog option. */
    public static boolean logNetwork() { return debugNetwork || debugLog; }

    private static Object raw(SandboxOptions so, String key) {
        SandboxOptions.SandboxOption o = so.getOptionByName("GunWorks." + key);
        if (o == null) return null;
        return o.asConfigOption().getValueAsObject();
    }

    private static boolean bool(SandboxOptions so, String key, boolean def) {
        Object v = raw(so, key);
        return v instanceof Boolean b ? b : def;
    }

    private static double num(SandboxOptions so, String key, double def, double min, double max) {
        Object v = raw(so, key);
        double d = v instanceof Number n ? n.doubleValue() : def;
        if (!Double.isFinite(d)) d = def;
        return Math.max(min, Math.min(max, d));
    }

    // ------------------------------------------------------------------ local file

    public static File localFile() {
        String dir = ZomboidFileSystem.instance.getCacheDir();
        return new File(new File(dir, "GunWorks"), "settings.ini");
    }

    public static void loadLocal() {
        try {
            File f = localFile();
            if (!f.exists()) { saveLocal(); return; }
            Properties p = new Properties();
            try (InputStream in = new FileInputStream(f)) { p.load(in); }
            debugTrajectories = pb(p, "debugTrajectories", debugTrajectories);
            debugImpacts = pb(p, "debugImpacts", debugImpacts);
            debugNetwork = pb(p, "debugNetwork", debugNetwork);
            verbose = pb(p, "verbose", verbose);
            tracerEvery = (int) pd(p, "tracerEvery", tracerEvery, 0, 100);
            debugLifetime = pd(p, "debugLifetime", debugLifetime, 0.5, 60);
            t3gunworks.effects.ImpactEffects.enabled = pb(p, "impactEffects", t3gunworks.effects.ImpactEffects.enabled);
            t3gunworks.effects.ImpactEffects.maxHoles = (int) pd(p, "bulletHoles", t3gunworks.effects.ImpactEffects.maxHoles, 0, 2000);
            t3gunworks.effects.ImpactEffects.holeMinutes = pd(p, "bulletHoleMinutes", t3gunworks.effects.ImpactEffects.holeMinutes, 0.5, 1440);
            t3gunworks.effects.ImpactEffects.debrisAmount = pd(p, "debrisAmount", t3gunworks.effects.ImpactEffects.debrisAmount, 0, 3);
            if (p.getProperty("impactEffects") == null) saveLocal(); // add the new keys to an older file
        } catch (Throwable t) {
            Log.error("could not read " + localFile(), t);
        }
    }

    public static void saveLocal() {
        try {
            File f = localFile();
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                Log.warn("could not create " + parent);
                return;
            }
            Properties p = new Properties();
            p.setProperty("debugTrajectories", Boolean.toString(debugTrajectories));
            p.setProperty("debugImpacts", Boolean.toString(debugImpacts));
            p.setProperty("debugNetwork", Boolean.toString(debugNetwork));
            p.setProperty("verbose", Boolean.toString(verbose));
            p.setProperty("tracerEvery", Integer.toString(tracerEvery));
            p.setProperty("debugLifetime", Double.toString(debugLifetime));
            p.setProperty("impactEffects", Boolean.toString(t3gunworks.effects.ImpactEffects.enabled));
            p.setProperty("bulletHoles", Integer.toString(t3gunworks.effects.ImpactEffects.maxHoles));
            p.setProperty("bulletHoleMinutes", Double.toString(t3gunworks.effects.ImpactEffects.holeMinutes));
            p.setProperty("debrisAmount", Double.toString(t3gunworks.effects.ImpactEffects.debrisAmount));
            try (OutputStream out = new FileOutputStream(f)) {
                p.store(out, "GunWorks - personal/developer settings. Gameplay values are sandbox options (page GunWorks).");
            }
        } catch (Throwable t) {
            Log.error("could not write " + localFile(), t);
        }
    }

    private static boolean pb(Properties p, String k, boolean def) {
        String v = p.getProperty(k);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    private static double pd(Properties p, String k, double def, double min, double max) {
        String v = p.getProperty(k);
        if (v == null) return def;
        try { return Math.max(min, Math.min(max, Double.parseDouble(v.trim()))); }
        catch (NumberFormatException e) { Log.warn("settings.ini: " + k + " is not a number"); return def; }
    }

    public static String describe() {
        return "enabled=" + enabled + " velocity=" + velocityScale
            + " falloff=" + damageFalloff + " maxDistCap=" + maxDistanceCap + " penetration=" + penetration
            + " zero=" + zeroDistance + " spread=" + spreadScale + " serverValidation=" + serverValidation
            + " pvpModel=" + pvpDamageModel + " pvpHead=" + pvpHeadMultiplier
            + " pvpRifleBody=" + pvpRifleBodyMultiplier + " pvpImpact=" + pvpImpactShare[1] + "/" + pvpImpactShare[2] + "/" + pvpImpactShare[3] + "(other " + pvpImpactShare[0] + ")"
            + " helmetBreak=" + helmetBreakChance[1] + "/" + helmetBreakChance[2] + "/" + helmetBreakChance[3] + " debugLog=" + debugLog
            + " impactNoise=" + impactNoise + " nearMiss=" + nearMiss
            + " gunplay=" + gunplay + " sway L0/L10=" + swayAimingL0 + "/" + swayAimingL10
            + " recoil L0/L10=" + recoilAimingL0 + "/" + recoilAimingL10
            + " steadyCut=" + steadyCutL0 + "/" + steadyCutL10 + " hold=" + steadyHoldBase + "+" + steadyHoldPerFitness + "*fit"
            + " refill=" + steadyRefillBase + "-" + steadyRefillPerFitness + "*fit"
            + " adsInertia=" + adsInertia + " eyeBox=" + adsEyeBox + " scopeZoom=" + adsScopeZoom
            + " weaponCollision=" + adsWeaponCollision;
    }

    public static String[] sandboxKeys() { return SANDBOX_KEYS.clone(); }

    private BallisticsConfig() {}
}
