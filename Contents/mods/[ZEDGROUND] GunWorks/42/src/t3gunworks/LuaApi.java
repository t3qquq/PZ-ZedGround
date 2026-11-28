package t3gunworks;

import java.util.HashMap;
import java.util.Map;

import me.zed_0xff.zombie_buddy.Exposer;
import se.krka.kahlua.integration.annotations.LuaMethod;
import se.krka.kahlua.vm.KahluaTable;
import se.krka.kahlua.vm.KahluaTableIterator;
import t3gunworks.aiming.ViewpointBridge;
import t3gunworks.api.BallisticsAPI;
import t3gunworks.config.BallisticsConfig;
import t3gunworks.network.BallisticsNetwork;
import t3gunworks.network.ServerValidator;
import t3gunworks.projectile.BallisticsManager;
import t3gunworks.weapon.WeaponBallisticsResolver;
import zombie.characters.IsoPlayer;
import zombie.inventory.InventoryItem;
import zombie.inventory.types.HandWeapon;

/**
 * Lua API. ZombieBuddy exposes this class to Lua as the table GunWorksJ (@LuaClass), which works
 * whatever the load order. The @LuaMethod(global) names are only registered when the jar loads before
 * Lua's exposeAll - which is not the case for mods enabled for a server or a save - so the GW_* globals
 * are defined in media/lua/shared/GunWorks/GunWorks_Core.lua as thin wrappers around GunWorksJ.
 * Values cross as Kahlua types (Double, Boolean, String, KahluaTable) and are converted defensively.
 */
@Exposer.LuaClass(name = "GunWorksJ")
public final class LuaApi {

    @LuaMethod(name = "GW_version", global = true)
    public static String version() { return BallisticsAPI.VERSION; }

    /** True when the Java side is loaded in this process (client or server). */
    @LuaMethod(name = "GW_available", global = true)
    public static Boolean available() { return Boolean.TRUE; }

    @LuaMethod(name = "GW_registerWeaponProfile", global = true)
    public static void registerWeaponProfile(Object fullType, Object table) {
        if (fullType == null || !(table instanceof KahluaTable t)) { Log.warn("GW_registerWeaponProfile(type, table) expected"); return; }
        BallisticsAPI.registerWeaponProfile(fullType.toString(), toMap(t));
    }

    @LuaMethod(name = "GW_registerAmmoProfile", global = true)
    public static void registerAmmoProfile(Object ammo, Object table) {
        if (ammo == null || !(table instanceof KahluaTable t)) { Log.warn("GW_registerAmmoProfile(ammo, table) expected"); return; }
        BallisticsAPI.registerAmmoProfile(ammo.toString(), toMap(t));
    }

    /** Text description of the resolved profile of the weapon in the local player's hands. */
    @LuaMethod(name = "GW_describeHeldWeapon", global = true)
    public static String describeHeldWeapon() {
        IsoPlayer p = IsoPlayer.players[0];
        if (p == null) return "no player";
        InventoryItem it = p.getPrimaryHandItem();
        if (!(it instanceof HandWeapon w) || !w.isAimedFirearm()) return "not holding a firearm";
        return w.getFullType() + " [" + WeaponBallisticsResolver.ammoKey(w) + "] " + WeaponBallisticsResolver.resolve(w)
            + " | range " + String.format("%.0f", WeaponBallisticsResolver.maxDistance(w, WeaponBallisticsResolver.resolve(w),
            BallisticsNetwork.vanillaRangeOnly())) + "m";
    }

    @LuaMethod(name = "GW_setZero", global = true)
    public static void setZero(Object meters) {
        BallisticsAPI.setCurrentZero(meters instanceof Number n ? n.doubleValue() : -1);
    }

    @LuaMethod(name = "GW_getZero", global = true)
    public static Double getZero() { return BallisticsAPI.getCurrentZero(); }

    /**
     * GW_debug("trajectories"|"impacts"|"network"|"verbose", true/false) - saved to settings.ini.
     * GW_debug("hitboxes", true/false) - live hit capsules of nearby characters, this session only.
     */
    @LuaMethod(name = "GW_debug", global = true)
    public static String debug(Object what, Object on) {
        boolean b = Boolean.TRUE.equals(on);
        String w = what == null ? "" : what.toString().toLowerCase();
        switch (w) {
            case "trajectories" -> BallisticsConfig.debugTrajectories = b;
            case "impacts" -> BallisticsConfig.debugImpacts = b;
            case "network" -> BallisticsConfig.debugNetwork = b;
            case "verbose" -> BallisticsConfig.verbose = b;
            case "hitboxes" -> {
                BallisticsConfig.debugHitboxes = b;
                return "hitboxes = " + b + " (this session only)";
            }
            case "all" -> {
                BallisticsConfig.debugTrajectories = b;
                BallisticsConfig.debugImpacts = b;
                BallisticsConfig.debugNetwork = b;
                BallisticsConfig.verbose = b;
            }
            default -> { return "use trajectories | impacts | network | verbose | hitboxes | all"; }
        }
        BallisticsConfig.saveLocal();
        return w + " = " + b;
    }

    /** Every n-th round is a visible tracer (0 = off). Saved to settings.ini. */
    @LuaMethod(name = "GW_tracers", global = true)
    public static void tracers(Object every) {
        BallisticsConfig.tracerEvery = every instanceof Number n ? Math.max(0, Math.min(100, n.intValue())) : 0;
        BallisticsConfig.saveLocal();
    }

    /** Spawns n inert test rounds from the player's gun (no damage, no network) - performance testing only. */
    @LuaMethod(name = "GW_stress", global = true)
    public static String stress(Object count) {
        IsoPlayer p = IsoPlayer.players[0];
        if (p == null) return "no player";
        InventoryItem it = p.getPrimaryHandItem();
        if (!(it instanceof HandWeapon w) || !w.isAimedFirearm()) return "hold a firearm first";
        int n = count instanceof Number num ? Math.max(1, Math.min(2000, num.intValue())) : 100;
        BallisticsManager.INSTANCE.resetStats();
        int spawned = BallisticsManager.INSTANCE.stress(p, w, n);
        return "spawned " + spawned + " test rounds; check GW_stats() over the next seconds";
    }

    /**
     * Rounds this client fired whose results have not been sent to the server yet. The server only
     * consumes ammo when those packets arrive, so GunWorks_Client.lua refuses to fire past the magazine while
     * rounds are pending (otherwise the server's "not enough ammo" anti-cheat could trigger).
     */
    @LuaMethod(name = "GW_pendingRounds", global = true)
    public static Double pendingRounds() {
        return (double) BallisticsManager.INSTANCE.net.pendingRealShots();
    }

    @LuaMethod(name = "GW_stats", global = true)
    public static String stats() {
        String s = BallisticsManager.INSTANCE.stats();
        if (zombie.network.GameServer.server) s += " | server checked=" + ServerValidator.checked + " rejected=" + ServerValidator.rejected;
        s += " | " + t3gunworks.effects.ImpactNoise.stats() + " | " + t3gunworks.effects.NearMiss.stats();
        Log.info(s);
        return s;
    }

    @LuaMethod(name = "GW_status", global = true)
    public static String status() {
        String s = "GunWorks " + BallisticsAPI.VERSION + (Hooks.disabled ? " DISABLED (" + Hooks.disabledReason + ")" : "")
            + " | hooks " + (Hooks.patchesLive ? "live" : "NOT RUNNING (patches not applied?)")
            + " | viewpoint bridge " + (ViewpointBridge.available ? "ok" : "unavailable")
            + " | server " + (BallisticsNetwork.serverConfirmed ? "confirmed " + BallisticsNetwork.serverVersion : "not confirmed")
            + " | overrides " + WeaponBallisticsResolver.overrideCount()
            + " | NPC rounds " + t3gunworks.npc.NpcBallistics.INSTANCE.activeCount() + " live, " + t3gunworks.npc.NpcBallistics.INSTANCE.fired + " fired"
            + " | " + BallisticsConfig.describe();
        Log.info(s);
        return s;
    }

    /** Client: the server answered the handshake (called from GunWorks_Client.lua). */
    @LuaMethod(name = "GW_setServerConfirmed", global = true)
    public static void setServerConfirmed(Object confirmed, Object serverVersion) {
        BallisticsNetwork.serverConfirmed = Boolean.TRUE.equals(confirmed);
        BallisticsNetwork.serverVersion = serverVersion == null ? "" : serverVersion.toString();
        Log.info(BallisticsNetwork.serverConfirmed
            ? "server runs GunWorks " + BallisticsNetwork.serverVersion + " - full ballistic range enabled"
            : "server does not run the GunWorks Java component - hits limited to vanilla weapon range");
    }

    /** Server: answers the handshake (called from GunWorks_Server.lua). */
    @LuaMethod(name = "GW_serverInfo", global = true)
    public static String serverInfo() { return BallisticsAPI.VERSION; }

    // ------------------------------------------------------------------ NPC mods (see t3gunworks.npc.NpcBallistics)

    /**
     * Fires a real projectile for a scripted shooter (an NPC). target may be nil (then aimX/aimY/aimZ is the
     * point aimed at, z in levels). hitChance 0..1 is the NPC mod's own chance to hit a person at this
     * range; maxDistance caps the round (m). Returns the launch data (id, origin, directions, physics) for
     * client tracers, or nil.
     */
    @LuaMethod(name = "GW_npcFire", global = true)
    public static KahluaTable npcFire(Object shooter, Object target, Object aimX, Object aimY, Object aimZ, Object weapon,
                                      Object hitChance, Object maxDistance, Object authoritative, Object tracer) {
        try {
            return t3gunworks.npc.NpcBallistics.INSTANCE.fire(shooter, target, d(aimX, 0), d(aimY, 0), d(aimZ, 0), weapon,
                d(hitChance, 0.5), d(maxDistance, 0), !Boolean.FALSE.equals(authoritative), Boolean.TRUE.equals(tracer));
        } catch (RuntimeException e) {
            Log.errorOnce("GW_npcFire", e);
            return null;
        }
    }

    /** Advances NPC rounds; returns the impacts of authoritative rounds since the last call (or nil). */
    @LuaMethod(name = "GW_npcTick", global = true)
    public static KahluaTable npcTick() {
        try {
            return t3gunworks.npc.NpcBallistics.INSTANCE.tick();
        } catch (RuntimeException e) {
            Log.errorOnce("GW_npcTick", e);
            return null;
        }
    }

    /** Client: replays a server NPC launch (the table GW_npcFire returned) as visual tracer rounds. */
    @LuaMethod(name = "GW_npcVisual", global = true)
    public static void npcVisual(Object launch) {
        try {
            if (launch instanceof KahluaTable t) t3gunworks.npc.NpcBallistics.INSTANCE.visual(t);
        } catch (RuntimeException e) {
            Log.errorOnce("GW_npcVisual", e);
        }
    }

    // ------------------------------------------------------------------ bullet holes / impact debris relay

    /** Client: this player's world impacts since the last call, flattened for GunWorks_Client.lua to send; or nil. */
    @LuaMethod(name = "GW_takeImpacts", global = true)
    public static KahluaTable takeImpacts() {
        try {
            double[] d = t3gunworks.effects.ImpactEffects.INSTANCE.takeForNetwork();
            if (d == null) return null;
            KahluaTable t = zombie.Lua.LuaManager.platform.newTable();
            for (int i = 0; i < d.length; i++) t.rawset((double) (i + 1), d[i]);
            return t;
        } catch (RuntimeException e) {
            Log.errorOnce("GW_takeImpacts", e);
            return null;
        }
    }

    /** Client: another player's impacts relayed by the server (the table GW_takeImpacts produced there). */
    @LuaMethod(name = "GW_remoteImpacts", global = true)
    public static void remoteImpacts(Object table) {
        try {
            if (!(table instanceof KahluaTable t)) return;
            int max = 64 * 13;
            double[] d = new double[max];
            int n = 0;
            while (n < max && t.rawget((double) (n + 1)) instanceof Number v) d[n++] = v.doubleValue();
            t3gunworks.effects.ImpactEffects.INSTANCE.remote(d, n / 13);
        } catch (RuntimeException e) {
            Log.errorOnce("GW_remoteImpacts", e);
        }
    }

    /**
     * GW_effects() shows the settings; GW_effects("on"|"off"), GW_effects("holes", n), GW_effects("minutes", m),
     * GW_effects("debris", 0..3), GW_effects("clear"). Saved to settings.ini.
     */
    @LuaMethod(name = "GW_effects", global = true)
    public static String effects(Object what, Object value) {
        String w = what == null ? "" : what.toString().trim().toLowerCase(java.util.Locale.ROOT);
        switch (w) {
            case "on" -> t3gunworks.effects.ImpactEffects.enabled = true;
            case "off" -> t3gunworks.effects.ImpactEffects.enabled = false;
            case "holes" -> t3gunworks.effects.ImpactEffects.maxHoles = (int) Math.max(0, Math.min(2000, d(value, 400)));
            case "minutes" -> t3gunworks.effects.ImpactEffects.holeMinutes = Math.max(0.5, Math.min(1440, d(value, 30)));
            case "debris" -> t3gunworks.effects.ImpactEffects.debrisAmount = Math.max(0, Math.min(3, d(value, 1)));
            case "clear" -> t3gunworks.effects.ImpactEffects.INSTANCE.clear();
            case "" -> { return t3gunworks.effects.ImpactEffects.describe(); }
            default -> { return "use on | off | holes <0-2000> | minutes <0.5-1440> | debris <0-3> | clear"; }
        }
        BallisticsConfig.saveLocal();
        return t3gunworks.effects.ImpactEffects.describe();
    }

    private static double d(Object o, double def) {
        return o instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : def;
    }

    /** Clears live rounds and per-session state (called on game start). */
    @LuaMethod(name = "GW_onGameStart", global = true)
    public static void onGameStart() {
        BallisticsManager.INSTANCE.reset();
        t3gunworks.npc.NpcBallistics.INSTANCE.reset();
        t3gunworks.effects.ImpactEffects.INSTANCE.clear();
        BallisticsNetwork.serverConfirmed = false;
        BallisticsConfig.refreshSandbox();
        BallisticsAPI.reapplyZero();
        Log.info("game start: " + BallisticsConfig.describe());
    }

    private static Map<String, Object> toMap(KahluaTable t) {
        Map<String, Object> m = new HashMap<>();
        KahluaTableIterator it = t.iterator();
        while (it.advance()) {
            Object k = it.getKey();
            if (k != null) m.put(k.toString(), it.getValue());
        }
        return m;
    }

    private LuaApi() {}
}
