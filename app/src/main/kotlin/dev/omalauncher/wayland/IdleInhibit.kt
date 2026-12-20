package dev.omalauncher.wayland

class IdleInhibitManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_idle_inhibit_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.register(IdleInhibitorResource(client, newId, version, surface))
            }
        }
    }
}

class IdleInhibitorResource(
    client: Client,
    id: Int,
    version: Int,
    private val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "zwp_idle_inhibitor_v1"

    init {
        client.server.idleInhibitors.add(surface)
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    override fun onDestroy() {
        client.server.idleInhibitors.remove(surface)
    }
}
