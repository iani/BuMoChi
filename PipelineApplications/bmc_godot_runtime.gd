# Runtime host for scenes launched by BuMoChi. No project files are modified.
extends SceneTree

var socket := PacketPeerUDP.new()
var ready_path := ""
var scene_path := ""
var control_port := 57132
var placements: Dictionary = {}
var camera_defaults: Dictionary = {}
var avatar_nodes: Dictionary = {}
var avatar_forward: Dictionary = {}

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
	await scene_changed
	_snapshot_cameras(current_scene)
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
	avatar_nodes[path] = avatar
	var wrapper := Node3D.new()
	wrapper.name = "BuMoChiPlacement_" + str(placements.size())
	parent.add_child(wrapper)
	avatar.reparent(wrapper, true)
	placements[path] = wrapper
	return wrapper

func _command(message: Array) -> void:
	if message.size() < 2 or not message[1] is String: return
	if message[0] == "/bmc/avatar/position":
		if message.size() == 3 and message[2] is String:
			var avatar := _avatar_node(message[1])
			var values: Array = [message[2], "Avatar not found" if avatar == null else ""]
			if avatar != null:
				values.append_array([avatar.global_position.x, avatar.global_position.y, avatar.global_position.z])
			_reply("/bmc/avatar/position/reply", values)
		return
	if message[0] == "/bmc/avatar/forward":
		if message.size() == 5 and _finite_numbers(message.slice(2)):
			var direction := Vector3(message[2], message[3], message[4])
			if direction.length_squared() > 0.000001: avatar_forward[message[1]] = direction.normalized()
		return
	if str(message[0]).begins_with("/bmc/camera/"):
		_camera_command(message)
		return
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

func _snapshot_cameras(node: Node) -> void:
	if node is Camera3D:
		camera_defaults[node] = {"transform": node.global_transform, "fov": node.fov,
			"keep_aspect": node.keep_aspect, "projection": node.projection, "size": node.size,
			"near": node.near, "far": node.far, "frustum_offset": node.frustum_offset, "h_offset": node.h_offset, "v_offset": node.v_offset}
	for child in node.get_children():
		_snapshot_cameras(child)

func _camera_command(message: Array) -> void:
	var camera: Camera3D
	if message[1] == "@current":
		camera = root.get_camera_3d()
	elif current_scene != null:
		camera = current_scene.get_node_or_null(NodePath(message[1])) as Camera3D
	if camera == null or not camera_defaults.has(camera): return
	var command: String = message[0].trim_prefix("/bmc/camera/")
	if command == "frame":
		if message.size() == 5 and message[2] is String and message[4] in ["front", "back", "left", "right"]:
			if _finite_numbers([message[3]]) and message[3] >= 1:
				_frame_avatar(camera, message[2], message[3], message[4])
		return
	var sizes := {"activate": 2, "reset": 2, "position": 5, "transform": 9, "look_at": 5, "fov": 3}
	if not sizes.has(command) or message.size() != sizes[command]: return
	for value in message.slice(2):
		if not (value is float or value is int) or not is_finite(float(value)): return
	match command:
		"activate": camera.make_current()
		"reset":
			var saved: Dictionary = camera_defaults[camera]
			camera.global_transform = saved.transform
			camera.keep_aspect = saved.keep_aspect
			camera.projection = saved.projection
			camera.fov = saved.fov
			camera.size = saved.size
			camera.near = saved.near
			camera.far = saved.far
			camera.frustum_offset = saved.frustum_offset
			camera.h_offset = saved.h_offset
			camera.v_offset = saved.v_offset
		"position": camera.global_position = Vector3(message[2], message[3], message[4])
		"transform":
			var rotation := Quaternion(message[5], message[6], message[7], message[8])
			if rotation.length_squared() < 0.000001: return
			camera.global_transform = Transform3D(Basis(rotation.normalized()), Vector3(message[2], message[3], message[4]))
		"look_at":
			var target := Vector3(message[2], message[3], message[4])
			var direction := target - camera.global_position
			if direction.length_squared() < 0.000001: return
			if direction.cross(Vector3.UP).length_squared() < 0.000001: return
			camera.look_at(target, Vector3.UP)
		"fov":
			if message[2] <= 0 or message[2] >= 180: return
			camera.keep_aspect = Camera3D.KEEP_HEIGHT
			camera.set_perspective(message[2], camera.near, camera.far)


func _finite_numbers(values: Array) -> bool:
	for value in values:
		if not (value is float or value is int) or not is_finite(float(value)): return false
	return true

func _avatar_node(path: String) -> Node3D:
	if avatar_nodes.has(path) and is_instance_valid(avatar_nodes[path]): return avatar_nodes[path]
	if current_scene == null: return null
	return current_scene.get_node_or_null(NodePath(path)) as Node3D

func _osc_text(value: String) -> PackedByteArray:
	var bytes := value.to_utf8_buffer()
	bytes.append(0)
	while bytes.size() % 4 != 0: bytes.append(0)
	return bytes

func _reply(address: String, values: Array) -> void:
	var tags := ","
	var payload := PackedByteArray()
	for value in values:
		if value is String:
			tags += "s"
			payload.append_array(_osc_text(value))
		else:
			tags += "f"
			var buffer := StreamPeerBuffer.new()
			buffer.big_endian = true
			buffer.put_float(float(value))
			payload.append_array(buffer.data_array)
	socket.set_dest_address(socket.get_packet_ip(), socket.get_packet_port())
	socket.put_packet(_osc_text(address) + _osc_text(tags) + payload)

func _mesh_points(node: Node, points: Array[Vector3]) -> void:
	if node is MeshInstance3D and node.mesh != null and node.is_visible_in_tree():
		var bounds: AABB = node.get_aabb()
		# One-shot framing can afford a pose snapshot; never do this per frame.
		if node.skin != null and node.get_node_or_null(node.skeleton) is Skeleton3D:
			var baked: ArrayMesh = node.bake_mesh_from_current_skeleton_pose()
			if baked != null and baked.get_surface_count() > 0: bounds = baked.get_aabb()
		for i in range(8): points.append(node.global_transform * bounds.get_endpoint(i))
	for child in node.get_children(): _mesh_points(child, points)

func _first_skeleton(node: Node) -> Skeleton3D:
	if node is Skeleton3D: return node
	for child in node.get_children():
		var found := _first_skeleton(child)
		if found != null: return found
	return null

func _frame_avatar(camera: Camera3D, path: String, margin: float, view: String) -> void:
	var avatar := _avatar_node(path)
	if avatar == null: return
	var points: Array[Vector3] = []
	_mesh_points(avatar, points)
	if points.is_empty():
		push_warning("BuMoChi: avatar has no visible mesh to frame: " + path)
		return
	var bounds := AABB(points[0], Vector3.ZERO)
	for point in points: bounds = bounds.expand(point)
	var center := bounds.get_center()
	var forward := avatar.global_basis * Vector3.MODEL_FRONT
	if avatar_forward.has(path):
		forward = avatar.global_basis * avatar_forward[path]
	else:
		# Imported model transforms can differ from the enclosing XR avatar.
		var skeleton := _first_skeleton(avatar)
		if skeleton != null:
			var hips := skeleton.find_bone("Hips")
			if hips < 0: hips = skeleton.find_bone("J_Bip_C_Hips")
			var basis := skeleton.global_basis
			if hips >= 0: basis = basis * skeleton.get_bone_global_pose(hips).basis
			forward = basis * Vector3.MODEL_FRONT
	forward.y = 0
	if forward.length_squared() < 0.000001:
		push_warning("BuMoChi: cannot infer horizontal facing; set avatar.forward_")
		return
	forward = forward.normalized()
	match view:
		"back": forward = -forward
		"left": forward = forward.rotated(Vector3.UP, PI / 2)
		"right": forward = forward.rotated(Vector3.UP, -PI / 2)
	var right := Vector3.UP.cross(forward).normalized()
	var viewport_size := camera.get_viewport().get_visible_rect().size
	var aspect: float = viewport_size.x / maxf(viewport_size.y, 1.0)
	var vertical_tan: float = tan(deg_to_rad(camera.fov) / 2)
	if camera.keep_aspect == Camera3D.KEEP_WIDTH: vertical_tan /= aspect
	var horizontal_tan: float = vertical_tan * aspect
	var distance: float = camera.near + 0.1
	var half_size: float = 0.01
	var farthest_depth: float = 0.0
	for point in points:
		var offset := point - center
		var depth := offset.dot(forward)
		distance = maxf(distance, depth + camera.near + 0.1)
		distance = maxf(distance, depth + margin * maxf(absf(offset.dot(right)) / horizontal_tan, absf(offset.y) / vertical_tan))
		half_size = maxf(half_size, margin * maxf(absf(offset.y), absf(offset.dot(right)) / aspect))
		farthest_depth = minf(farthest_depth, depth)
	if camera.projection == Camera3D.PROJECTION_ORTHOGONAL:
		camera.size = half_size * 2 * (aspect if camera.keep_aspect == Camera3D.KEEP_WIDTH else 1.0)
	elif camera.projection == Camera3D.PROJECTION_FRUSTUM:
		push_warning("BuMoChi: set a perspective or orthogonal camera before framing")
		return
	camera.h_offset = 0
	camera.v_offset = 0
	camera.global_position = center + forward * distance
	camera.look_at(center, Vector3.UP)
	camera.far = maxf(camera.far, distance - farthest_depth + 1.0)


func _finalize() -> void:
	socket.close()
