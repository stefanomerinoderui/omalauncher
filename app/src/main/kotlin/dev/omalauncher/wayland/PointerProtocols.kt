package dev.omalauncher.wayland

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

private const val ALREADY_CONSTRAINED = 1
private const val LIFETIME_ONESHOT = 1

class RelativePointerManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_relative_pointer_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(RelativePointerResource(client, args.newId(), version))
        }
    }
}

class RelativePointerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_relative_pointer_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    fun motion(
        micros: Long,
        dx: Float,
        dy: Float,
    ) = send(event(0).uint((micros ushr 32).toInt()).uint(micros.toInt()).fixed(dx).fixed(dy).fixed(dx).fixed(dy))
}

class PointerConstraintsResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_pointer_constraints_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) return destroy()
        if (opcode != 1 && opcode != 2) return
        val newId = args.newId()
        val surface = client.get<Surface>(args.obj()) ?: return
        args.obj()
        val region = client.get<Region>(args.obj())?.ops
        val oneshot = args.uint() == LIFETIME_ONESHOT
        if (client.server.constraints.any { it.surface === surface }) {
            return client.postError(id, ALREADY_CONSTRAINED, "surface ${surface.id} already has a pointer constraint")
        }
        val constraint = PointerConstraint(client, newId, version, surface, confines = opcode == 2, oneshot, region)
        client.register(constraint)
        client.server.constraints.add(constraint)
        client.server.input.constraintAdded(constraint)
    }
}

class PointerConstraint(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
    val confines: Boolean,
    private val oneshot: Boolean,
    var region: List<IntArray>?,
) : Resource(client, id, version) {
    override val iface = if (confines) "zwp_confined_pointer_v1" else "zwp_locked_pointer_v1"

    var spent by mutableStateOf(false)
        private set

    var positionHint: Pair<Float, Float>? = null
        private set

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when {
            opcode == 0 -> destroy()
            opcode == 1 && !confines -> positionHint = args.fixed() to args.fixed()
            else -> region = client.get<Region>(args.obj())?.ops
        }
    }

    fun activate() = send(event(0))

    fun deactivate() {
        send(event(1))
        if (oneshot) spent = true
    }

    override fun onDestroy() {
        client.server.constraints.remove(this)
        client.server.input.constraintGone(this)
    }
}
