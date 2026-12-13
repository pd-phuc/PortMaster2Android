# SPDX-License-Identifier: GPL-3.0-or-later
# Shows the input Godot gets: keys, joypad buttons and axes (the on-screen controller is joypad 15), touches.
extends Node2D

func _ready():
	print("pm2a stand-in: Godot ", Engine.get_version_info().string, " started")

func _input(event):
	if event is InputEventKey or event is InputEventJoypadButton or event is InputEventScreenTouch:
		print("pm2a stand-in: ", event.as_text())
		$Label.text = event.as_text()
