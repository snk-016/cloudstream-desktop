local mp = require "mp"
local binding_name = "cloudstream-exit-fullscreen"

-- mpv.net merges its defaults and the user's input.conf into one in-memory section.
local input = mp.get_property("options/input-conf", "")
if not input:match("^memory://") then return end

local config = mp.find_config_file("input.conf")
if config then
    local file = io.open(config, "rb")
    if not file then return end
    local bindings = file:read("*a")
    file:close()
    if not bindings or bindings:find("\0", 1, true) then return end
    bindings = bindings:gsub("^\239\187\191", "")
    for line in bindings:gmatch("[^\r\n]+") do
        if line:lower():match("^%s*esc%s") then return end
    end
end

local function exit_fullscreen()
    if mp.get_property_bool("fullscreen") then
        mp.set_property_bool("fullscreen", false)
    end
end

mp.observe_property("fullscreen", "bool", function(_, fullscreen)
    if not fullscreen then
        mp.remove_key_binding(binding_name)
        return
    end

    local active
    for _, binding in ipairs(mp.get_property_native("input-bindings", {})) do
        if binding.key == "ESC" and binding.priority >= 0 and
            (not active or (active.is_weak and not binding.is_weak) or
                (active.is_weak == binding.is_weak and binding.priority > active.priority)) then
            active = binding
        end
    end
    if active and active.section == "default" and active.cmd == "quit" then
        mp.add_forced_key_binding("ESC", binding_name, exit_fullscreen)
    end
end)
