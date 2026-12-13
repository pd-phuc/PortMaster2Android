-- SPDX-License-Identifier: GPL-3.0-or-later
-- A made-up LÖVE game for the packer's tests and the CI's test APK: it shows what reaches LÖVE, to check input on a
-- device: joysticks and their gamepad buttons and axes, keys (the port's gptokeyb map), touches, and the environment
-- the launch script set.
local keys, touches, log = {}, {}, {}
local screen = (love.filesystem.getInfo("screen.lua") and require("screen")) or {}

local function note(s)
    table.insert(log, 1, s)
    if #log > 12 then table.remove(log) end
end

function love.keypressed(k, sc) keys[k] = true; note("key down " .. k .. " (" .. sc .. ")") end
function love.keyreleased(k) keys[k] = nil; note("key up " .. k) end
function love.gamepadpressed(j, b) note(j:getName() .. ": " .. b) end
function love.joystickadded(j) note("added " .. j:getName() .. (j:isGamepad() and " (gamepad)" or "")) end
function love.joystickremoved(j) note("removed " .. j:getName()) end
function love.touchpressed(id, x, y) touches[id] = { x, y } end
function love.touchmoved(id, x, y) touches[id] = { x, y } end
function love.touchreleased(id) touches[id] = nil end
function love.mousepressed(x, y, b) note(string.format("mouse %d at %d,%d", b, x, y)) end

function love.draw()
    local g = love.graphics
    local w, h = g.getDimensions()
    local y = 10
    local function line(s) g.print(s, 10, y); y = y + 18 end
    local major, minor, rev = love.getVersion()
    line(string.format("PM2A LÖVE test  LÖVE %d.%d.%d  window %dx%d  patched for %sx%s", major, minor, rev, w, h,
        tostring(screen.w), tostring(screen.h)))
    line("FAKELOVE_LEVEL=" .. tostring(os.getenv("FAKELOVE_LEVEL")))
    for i, j in ipairs(love.joystick.getJoysticks()) do
        local s = string.format("joystick %d: %s%s", i, j:getName(), j:isGamepad() and " [gamepad]" or "")
        if j:isGamepad() then
            for _, b in ipairs({ "a", "b", "x", "y", "back", "start", "leftshoulder", "rightshoulder",
                                 "dpup", "dpdown", "dpleft", "dpright" }) do
                if j:isGamepadDown(b) then s = s .. " " .. b end
            end
            s = s .. string.format("  L %.2f,%.2f  R %.2f,%.2f  T %.2f,%.2f",
                j:getGamepadAxis("leftx"), j:getGamepadAxis("lefty"), j:getGamepadAxis("rightx"),
                j:getGamepadAxis("righty"), j:getGamepadAxis("triggerleft"), j:getGamepadAxis("triggerright"))
        end
        line(s)
    end
    local held = {}
    for k in pairs(keys) do held[#held + 1] = k end
    table.sort(held)
    line("keys: " .. table.concat(held, " "))
    for id, p in pairs(touches) do
        g.circle("line", p[1], p[2], 30)
    end
    y = y + 10
    for _, s in ipairs(log) do line(s) end
end
