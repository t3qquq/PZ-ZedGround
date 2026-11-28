-- [ZEDGROUND] GunWorks - ADS module. Based on code by Matthew, used with permission.
require "GWADS/GWADS_Options"

--[[
1.7.8: this mod's keys are in the game's own Options > Keybinds, in a "GunWorks ADS" section.

Done the way vanilla adds its own sections (client/Foraging/ISSearchManager.lua: on OnGameBoot,
table.insert(keyBinding, { value = "[Search Mode]" }) and { value = id, key = code }). MainOptions then lists them,
saves them in keysB42.ini with the rest and registers them with getCore():addKeyBinding(name, ...); this mod reads
them with getCore():getKey(name) (Core.getKey(String)). Labels: UI_optionscreen_binding_<name> in
Translate/EN/UI.json. Ids are namespaced "GunWorksADS:<name>".

]]

GWADS.Keys = GWADS.Keys or {}
local K = GWADS.Keys

-- GWADS.Settings field, keybind name, default
K.LIST = {
    { field = "key",         name = "GunWorksADS:ADS",        default = Keyboard.KEY_V },
    { field = "zoomInKey",   name = "GunWorksADS:ZoomIn",     default = 0 },
    { field = "zoomOutKey",  name = "GunWorksADS:ZoomOut",    default = 0 },
    { field = "zeroUpKey",   name = "GunWorksADS:ZeroUp",     default = Keyboard.KEY_PRIOR },
    { field = "zeroDownKey", name = "GunWorksADS:ZeroDown",   default = Keyboard.KEY_NEXT },
    { field = "calibKey",    name = "GunWorksADS:Calibrator", default = Keyboard.KEY_F9 },
    -- 1.8.7: hold to steady the sights (hold breath) once they are fully up
    { field = "steadyKey",   name = "GunWorksADS:Steady",     default = Keyboard.KEY_LSHIFT },
    -- 1.9.0: deploy / fold the held gun's bipod by hand (unbound: bipods deploy on their own when prone or rested)
    { field = "bipodKey",    name = "GunWorksADS:Bipod",      default = 0 },
}

local added = false
function K.addBindings()
    if added or type(keyBinding) ~= "table" then return end
    added = true
    table.insert(keyBinding, { value = "[GunWorksADS]" })
    for _, k in ipairs(K.LIST) do
        local code = k.default
        k.start = code
        table.insert(keyBinding, { value = k.name, key = code })
    end
end

--- MainOptions.loadKeys has registered our binds (it puts every bind it registers in MainOptions.keys).
local registered = false
local function isRegistered()
    if registered then return true end
    if type(MainOptions) ~= "table" or type(MainOptions.keys) ~= "table" then return false end
    for _, b in ipairs(MainOptions.keys) do
        if b.value == K.LIST[1].name then registered = true; return true end
    end
    return false
end

--- Current keys from the game's key bindings into GWADS.Settings (cheap: a lookup per key). Until the game has
--- registered them (it does when its options screen is built at start-up), the starting keys are used.
function K.refresh()
    local core = getCore and getCore()
    if not core then return end
    local s = GWADS.Settings
    local live = isRegistered()
    for _, k in ipairs(K.LIST) do
        if live then
            local ok, code = pcall(core.getKey, core, k.name)
            if ok and type(code) == "number" then s[k.field] = code end
        elseif k.start ~= nil then
            s[k.field] = k.start
        end
    end
end
GWADS.refreshKeys = K.refresh

Events.OnGameBoot.Add(K.addBindings)
Events.OnGameStart.Add(K.refresh)
