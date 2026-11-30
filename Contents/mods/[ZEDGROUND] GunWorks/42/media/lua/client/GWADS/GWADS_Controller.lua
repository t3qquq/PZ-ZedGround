-- [ZEDGROUND] GunWorks - ADS module. Based on code by Matthew, used with permission.
require "GWADS/GWADS_Options"
require "TimedActions/ISTimedActionQueue"

--[[
ADS controller: decides each tick whether the local player wants the sights up, pushes the resolved
profile to the Java side when the weapon or its optic changes, and feeds the stability factor.
All of this is local to this client; nothing is sent over the network.

State machine (Java side, driven by "want"): NORMAL -> ENTERING -> ADS -> EXITING -> NORMAL.
Any interruption simply drops "want", so the sights always come down and can never stick.
]]

local C = { toggled = false, sig = nil, ticks = 0, profile = nil, ready = false, lastWant = false }
GWADS.Controller = C

local function localPlayer() return getSpecificPlayer(0) end

function C.weapon(pl)
    local w = pl and pl:getPrimaryHandItem()
    if w and instanceof(w, "HandWeapon") and w:isAimedFirearm() then return w end
    return nil
end

local function signature(w)
    if not w then return "none" end
    local s = w:getFullType()
    local parts = w:getAllWeaponParts()
    if parts then for i = 0, parts:size() - 1 do s = s .. "|" .. parts:get(i):getFullType() end end
    return s
end

function C.refresh(force)
    local pl = localPlayer()
    local w = C.weapon(pl)
    local sig = signature(w)
    if GWADS.pushOpticModelProfiles then GWADS.pushOpticModelProfiles() end
    if not force and sig == C.sig then return end
    local prevWeapon = C.sig and string.match(C.sig, "^[^|]*")
    C.sig = sig
    if prevWeapon ~= string.match(sig, "^[^|]*") then                          -- new gun starts at the hip
        C.toggled = false
        if GWADS_clearAimLock then GWADS_clearAimLock() end
    end
    if not w then C.profile = nil; GWADS_clearProfile(); if GWADS.Scope then GWADS.Scope.onProfile(nil) end; return end
    local ok, p = pcall(GWADS.ResolveProfile, w)
    if not ok then
        GWADS.log("profile error for " .. w:getFullType() .. ": " .. tostring(p))
        C.profile = nil; GWADS_clearProfile(); return
    end
    C.profile = p
    GWADS_setProfile(p)
    if GWADS.Scope then GWADS.Scope.onProfile(p, w) end
    if not GWADS.Generated.weapons[w:getFullType()] then
        GWADS.dev("Using generic ADS profile for " .. w:getFullType())
    end
    GWADS.dev("profile " .. p.weaponId .. " mode=" .. p.mode .. " optic=" .. tostring(p.opticId) .. " model=" .. tostring(p.opticModel) .. " iron=" .. tostring(p.ironSource))
end

-- Timed actions that keep the sights up (working the action of a bolt/pump gun between shots).
C.ALLOWED_ACTIONS = { ISRackFirearm = true }

-- type of the timed action at the head of the queue (any type, for the want log)
local function headAction(pl)
    local q = ISTimedActionQueue.queues and ISTimedActionQueue.queues[pl]
    local a = q and q.queue and q.queue[1]
    return a and (a.Type or "action") or "none"
end

-- 1.8.13: a reload is several timed actions in a row (eject, load rounds, insert, rack). Between them the queue can be
-- empty for a moment (over a second in MP while the next action is queued), and the sights used to pop up in every gap.
-- While a reload is going on the sights stay down, and they come back once when it is finished.
C.RELOAD_ACTIONS = { ISEjectMagazine = true, ISInsertMagazine = true, ISLoadBulletsInMagazine = true,
    ISReloadWeaponAction = true, ISQueueActionsAction = true }
local RELOAD_GAP_MS = 2000     -- a magazine gun without a magazine in it: longest wait for the next reload action
local RELOAD_END_MS = 300      -- otherwise: the reload is over this long after its last action
C.reloadSince = nil            -- first reload action seen (ms)
C.reloadAt = nil               -- last reload action seen (ms)
C.reloadBy = nil

local function reloadInQueue(pl)
    local q = ISTimedActionQueue.queues and ISTimedActionQueue.queues[pl]
    if not q or not q.queue then return nil end
    for i = 1, #q.queue do
        local t = q.queue[i] and q.queue[i].Type
        if t and C.RELOAD_ACTIONS[t] then return t end
    end
    return nil
end

--- true while a reload is going on (keeps the sights down through the gaps between its actions)
local function reloadHold(pl, w, now)
    local t = reloadInQueue(pl)
    if t then
        if not C.reloadAt then
            C.reloadSince, C.reloadBy = now, t
            GWADS.log("ADS reload hold: started by " .. t)
        end
        C.reloadAt = now
        return true
    end
    if not C.reloadAt then return false end
    -- the rack queued by the insert / reload belongs to the reload
    if headAction(pl) == "ISRackFirearm" then C.reloadAt = now; return true end
    local waitMs = RELOAD_END_MS
    if w and w:getMagazineType() and not w:isContainsClip() then waitMs = RELOAD_GAP_MS end
    if now - C.reloadAt < waitMs then return true end
    GWADS.log("ADS reload hold: ended after " .. tostring(now - C.reloadSince) .. " ms (started by " .. tostring(C.reloadBy)
        .. ", magazine " .. ((w and w:getMagazineType()) and (w:isContainsClip() and "in" or "out") or "n/a") .. ")")
    C.reloadSince, C.reloadAt, C.reloadBy = nil, nil, nil
    return false
end

local function blockingAction(pl)
    local q = ISTimedActionQueue.queues and ISTimedActionQueue.queues[pl]
    if not q or not q.queue then return nil end
    local a = q.queue[1]
    if a and not C.ALLOWED_ACTIONS[a.Type or ""] then return a.Type or "action" end
    return nil
end

--- Reasons the sights must come down. Returns (reason, hard): hard reasons drop ADS at once,
--- soft ones only after they persist (so a one-frame state flicker while firing never drops ADS).
--- Firing itself is never a reason: shooting is what ADS is for.
function C.blocked(pl)
    if pl:isDead() or pl:isAsleep() then return "dead/asleep", true end
    if pl:getVehicle() then return "vehicle", true end
    if pl:isSprinting() or pl:isRunning() then return "running", true end
    if pl:isClimbing() then return "climbing", true end
    if pl:isKnockedDown() or pl:isSitOnGround() then return "down", true end
    if pl:isBumped() then return "bumped", false end
    local act = blockingAction(pl)
    if act then return act, false end                 -- reload, magazine, eat, etc.
    if C.profile and C.profile.noIrons and not C.profile.opticId then return "no sights", true end
    return nil
end

C.softSince = nil
local SOFT_GRACE = 0.15   -- seconds a soft reason must persist before the sights come down
-- 1.6.1: a shove / gun bash plays a big arm swing; ADS pulling the arms and gun to the eye at the same time
-- made the view and the gun thrash. The sights drop for the shove and come back after this many ms.
local SHOVE_HOLD_MS = 250
C.shoveUntil = 0
C.suspended = false
-- reasons that lower the sights only while they last (click aiming keeps its lock through them)
C.PAUSE_REASONS = { crawling = true, shove = true }

local function setSuspended(b)
    if b == C.suspended then return end
    C.suspended = b
    if GWADS_setSuspended then GWADS_setSuspended(b) end
end

local function stability(pl, w)
    local f = 1.0
    local aiming = pl:getPerkLevel(Perks.Aiming) or 0
    f = f * (1.35 - 0.065 * aiming)
    local st = pl:getStats()
    if st and CharacterStat then
        local endu = st:get(CharacterStat.ENDURANCE) or 1
        local fat = st:get(CharacterStat.FATIGUE) or 0
        local pan = st:get(CharacterStat.PANIC) or 0
        if pan > 1 then pan = pan / 100 end
        f = f * (1 + (1 - math.min(1, math.max(0, endu))) * 0.9)
        f = f * (1 + math.min(1, math.max(0, fat)) * 0.5)
        f = f * (1 + math.min(1, math.max(0, pan)) * 0.8)
    end
    if pl:isPlayerMoving() then f = f * 1.7 elseif pl:isSneaking() then f = f * 0.8 end
    return f
end

local function onPlayerUpdate(pl)
    if not C.ready or pl ~= localPlayer() then return end
    C.ticks = C.ticks + 1
    if C.ticks % 15 == 0 or C.dirty then C.dirty = false; C.refresh(false) end

    local s = GWADS.Settings
    local w = C.weapon(pl)
    local want = false
    local reason, hard = C.blocked(pl)
    local stop = false
    -- soft reason: click aiming keeps its lock, so the sights come back by themselves when the reload is done
    if reloadHold(pl, w, getTimestampMs()) and not reason then reason, hard = "reload", false end
    -- shoving with the gun (vanilla IsoGameCharacter.isDoShove, as ISReloadWeaponAction uses it)
    local now0 = getTimestampMs()
    if pl.isDoShove and pl:isDoShove() then C.shoveUntil = now0 + SHOVE_HOLD_MS end
    local shoving = now0 < C.shoveUntil
    -- click aiming (mode 4): a click may lock the sights with a firearm in hand unless something really stops ADS.
    -- 1.7.2: running is not one of them (aiming wins, as in DayZ: the click stops the run); a shove or Advanced
    -- Movement's prone crawl only pause the sights. A fresh press of the run / sprint key lowers locked sights.
    if s.mode == 4 and GWADS_setAimAllowed then
        local why = nil
        if not w then why = "no firearm in hand"
        elseif not C.profile then why = "no ADS profile for this gun"
        elseif not GWADS_canAds() then why = "view does not allow ADS (third person ADS off?)"
        elseif reason and hard and reason ~= "running" and not C.PAUSE_REASONS[reason] then why = reason end
        local allow = why == nil
        if allow ~= C.aimAllowed or why ~= C.aimWhy then
            C.aimAllowed, C.aimWhy = allow, why
            GWADS_setAimAllowed(allow, why or "")
        end
        -- key lookup as vanilla MainOptions / Tutorial do it
        local runDown = false
        if KeybindId then
            local core = getCore()
            local runKey, sprintKey = core:getKey(KeybindId.RUN), core:getKey(KeybindId.SPRINT)
            -- 1.8.7: a key that is also the Steady aim key steadies the raised sights instead of lowering them
            -- (while aiming the game does not run or sprint anyway: IsoPlayer.updateInternal2 clears both)
            local sk = s.steady and s.steadyKey or 0
            runDown = (runKey ~= sk and isKeyDown(runKey)) or (sprintKey ~= sk and isKeyDown(sprintKey))
        end
        if runDown and not C.runWasDown and GWADS_aimLocked and GWADS_aimLocked() then
            GWADS.log("aim: run / sprint key pressed -> sights lowered")
            GWADS_clearAimLock()
        end
        C.runWasDown = runDown
    end
    if shoving and not reason then reason, hard = "shove", true end
    setSuspended(shoving and (C.lastWant or C.suspended))   -- sights were up when the shove began: stay in first person
    if reason then
        if hard then stop = true
        else
            local now = getTimestampMs()
            C.softSince = C.softSince or now
            stop = (now - C.softSince) >= SOFT_GRACE * 1000
        end
    else
        C.softSince = nil
    end
    C.lastBlock = reason
    -- the aim flag can drop for a frame or two inside the fire/rack animation: bridge short gaps
    local aiming = pl:isAiming()
    local aimingRaw = aiming
    if aiming then C.aimLostAt = nil
    elseif C.lastWant then
        local now = getTimestampMs()
        C.aimLostAt = C.aimLostAt or now
        aiming = (now - C.aimLostAt) < SOFT_GRACE * 1000
    end
    if w and C.profile and GWADS_canAds() and aiming and not stop then
        if s.mode == 1 then want = true
        elseif s.mode == 2 then
            -- the bound key re-read every second, not every tick
            C.keyTick = (C.keyTick or 0) + 1
            if C.keyTick >= 60 then C.keyTick = 0; if GWADS.refreshKeys then GWADS.refreshKeys() end end
            want = s.key ~= 0 and isKeyDown(s.key)
        elseif s.mode == 4 then want = GWADS_aimLocked ~= nil and GWADS_aimLocked()
        else want = C.toggled end
        if C.forceADS then want = true end
    end
    if want ~= C.lastWant then
        -- why the sights went up or down (rack / reload flicker diagnosis)
        local lostMs = C.aimLostAt and (getTimestampMs() - C.aimLostAt) or 0
        GWADS.log("ADS want " .. tostring(want) .. " (reason=" .. tostring(reason) .. " hard=" .. tostring(hard)
            .. " stop=" .. tostring(stop) .. " action=" .. headAction(pl) .. " aiming=" .. tostring(aimingRaw)
            .. " aimLostMs=" .. tostring(lostMs) .. " mode=" .. tostring(s.mode) .. ")")
        C.lastWant = want; GWADS_setWant(want)
    end
    -- 1.8.7 steady aim: the key state goes to the Java part, which only uses it with the sights fully up
    if GWADS_setSteady then
        local down = want and s.steady and (s.steadyKey or 0) ~= 0 and isKeyDown(s.steadyKey) or false
        if down ~= C.steadyDown then C.steadyDown = down; GWADS_setSteady(down) end
    end
    -- ZEDGROUND: the sway multiplier is computed in Java from the server sandbox (t3gunworks.ads.Gunplay).
    -- physical weapon presence: the world query for the local player's gun (Java; no-op while inactive)
    if GWADS_presenceTick then GWADS_presenceTick() end
end

local function onKey(key)
    if not C.ready then return end
    local s = GWADS.Settings
    if GWADS.refreshKeys then GWADS.refreshKeys() end
    -- Toggle mode: the choice (hip or sights) is remembered across aim releases, so the next time you
    -- aim you come up the way you left it. It can be set while not aiming too. Reset on weapon change.
    if key == s.key and key ~= 0 and s.mode == 3 then
        C.toggled = not C.toggled
    end
    if key == s.calibKey and key ~= 0 and s.developer and GWADS.Calibrator then GWADS.Calibrator.toggle() end
end

local function onEquip(chr) if chr == localPlayer() then C.dirty = true end end

local function init()
    GWADS.bindJava()
    if not GWADS_available then
        GWADS.log("Java part not loaded (ZombieBuddy / Viewpoint missing or the jar was not approved); ADS disabled")
        return
    end
    if not GWADS_available() then
        GWADS.log("Viewpoint was not found by the Java part; ADS disabled")
        return
    end
    for _, o in pairs(GWADS.Generated.optics) do
        if o.shapes then
            for model, sh in pairs(o.shapes) do GWADS_setOpticShape(model, sh.height or 0.03, sh.length or 0.12, sh.window or 0) end
        end
    end
    if GWADS.loadUserProfiles then GWADS.loadUserProfiles() end
    GWADS.applySettings()
    C.ready = true
    C.refresh(true)
    GWADS.log("ready (" .. GWADS.VERSION .. ", java " .. tostring(GWADS_version()) .. ")")
end

Events.OnGameStart.Add(init)
Events.OnPlayerUpdate.Add(onPlayerUpdate)
Events.OnKeyStartPressed.Add(onKey)
Events.OnEquipPrimary.Add(onEquip)
Events.OnPlayerDeath.Add(function(p) if C.ready and p == localPlayer() then GWADS_setWant(false); C.lastWant = false; C.toggled = false; if GWADS_clearAimLock then GWADS_clearAimLock() end; C.shoveUntil = 0; setSuspended(false) end end)
