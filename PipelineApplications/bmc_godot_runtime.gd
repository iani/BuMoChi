# Runtime host for scenes launched by BuMoChi. No project files are modified.
extends SceneTree

var socket := PacketPeerUDP.new()
var ready_path := ""
var scene_path := ""
var control_port := 57132
var placements: Dictionary = {}

func _init() -> void:
	var args := OS.get_cmdline_user_args()
	for i in range(args.size() - 1):
		match args[i]:
			"--bmc-scene": scene_path = args[i + 1]
			"--bmc-ready": ready_path = args[i + 1]
			"--bmc-control-port": control_port = int(args[i + 1])
	call_deferred("_start")

func _start() -> void:
	if scene_path.is_empty() or change_scene_to_file(scene_path) != OK:
		push_error("BuMoChi could not open scene: " + scene_path)
		quit(1)
		return
	await process_frame
	if socket.bind(control_port, "127.0.0.1") != OK:
		push_error("BuMoChi control port unavailable: %s" % control_port)
		quit(1)
		return
	if not ready_path.is_empty():
		var file := FileAccess.open(ready_path, FileAccess.WRITE)
		if file == null:
			quit(1)
			return
		file.store_string("ready")
		file.close()

func _process(_delta: float) -> bool:
	# Bound work per frame, so an OSC burst cannot starve rendering.
	for _i in range(128):
		if socket.get_available_packet_count() == 0: break
		var message := _decode(socket.get_packet())
		if not message.is_empty(): _command(message)
	return false

func _osc_string(buffer: StreamPeerBuffer) -> Variant:
	var begin := buffer.get_position()
	var data := buffer.data_array
	var end := begin
	while end < data.size() and data[end] != 0: end += 1
	if end >= data.size(): return null
	var next := (end + 4) & ~3
	if next > data.size(): return null
	buffer.seek(next)
	return data.slice(begin, end).get_string_from_utf8()

func _decode(data: PackedByteArray) -> Array:
	var buffer := StreamPeerBuffer.new()
	buffer.big_endian = true
	buffer.data_array = data
	var address = _osc_string(buffer)
	var tags = _osc_string(buffer)
	if not address is String or not tags is String or not tags.begins_with(","): return []
	var message: Array = [address]
	for tag in tags.substr(1):
		match tag:
			"s":
				var value = _osc_string(buffer)
				if value == null: return []
				message.append(value)
			"i", "f":
				if buffer.get_available_bytes() < 4: return []
				message.append(buffer.get_32() if tag == "i" else buffer.get_float())
			_: return []
	return message

func _placement(path: String) -> Node3D:
	if placements.has(path) and is_instance_valid(placements[path]): return placements[path]
	if current_scene == null: return null
	var avatar := current_scene.get_node_or_null(NodePath(path)) as Node3D
	if avatar == null: return null
	var parent := avatar.get_parent()
	var wrapper := Node3D.new()
	wrapper.name = "BuMoChiPlacement_" + str(placements.size())
	parent.add_child(wrapper)
	avatar.reparent(wrapper, true)
	placements[path] = wrapper
	return wrapper

func _command(message: Array) -> void:
	if message.size() < 2 or not message[1] is String: return
	if message[0] not in ["/bmc/avatar/visible", "/bmc/avatar/transform"]: return
	if message[0] == "/bmc/avatar/visible":
		if message.size() != 3 or not message[2] is int: return
		var node := _placement(message[1])
		if node != null: node.visible = message[2] != 0
	else:
		if message.size() != 9: return
		for value in message.slice(2):
			if not (value is float or value is int) or not is_finite(float(value)): return
		var rotation := Quaternion(message[5], message[6], message[7], message[8])
		if rotation.length_squared() < 0.000001: return
		var node := _placement(message[1])
		if node != null:
			node.global_transform = Transform3D(Basis(rotation.normalized()), Vector3(message[2], message[3], message[4]))

func _finalize() -> void:
	socket.close()
