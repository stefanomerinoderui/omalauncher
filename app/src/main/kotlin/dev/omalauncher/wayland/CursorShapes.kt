package dev.omalauncher.wayland

import android.view.PointerIcon

class CursorShapeManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_cursor_shape_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val pointer = client.get<PointerResource>(args.obj())
                client.register(CursorShapeDeviceResource(client, newId, version) { pointer?.registered == true })
            }
            2 -> {
                val newId = args.newId()
                val tool = client.get<TabletToolResource>(args.obj())
                client.register(CursorShapeDeviceResource(client, newId, version) { tool?.registered == true && client.server.input.tablet.focus?.client === client })
            }
        }
    }

    private val Resource.registered get() = client.objects[id] === this
}

class CursorShapeDeviceResource(
    client: Client,
    id: Int,
    version: Int,
    private val controlsCursor: () -> Boolean,
) : Resource(client, id, version) {
    override val iface = "wp_cursor_shape_device_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                args.uint()
                val shape = args.uint()
                val icon = pointerIconType(shape, version) ?: return client.postError(id, INVALID_SHAPE, "invalid shape $shape")
                if (controlsCursor()) client.setCursorShape(CursorShape.Named(icon))
            }
        }
    }

    private companion object {
        const val INVALID_SHAPE = 1
    }
}

private const val LAST_SHAPE_OF_VERSION_1 = 34

internal fun pointerIconType(
    shape: Int,
    version: Int,
): Int? = if (version < 2 && shape > LAST_SHAPE_OF_VERSION_1) null else POINTER_ICONS.getOrNull(shape - 1)

private val POINTER_ICONS =
    listOf(
        "default" to PointerIcon.TYPE_ARROW,
        "context_menu" to PointerIcon.TYPE_CONTEXT_MENU,
        "help" to PointerIcon.TYPE_HELP,
        "pointer" to PointerIcon.TYPE_HAND,
        "progress" to PointerIcon.TYPE_WAIT,
        "wait" to PointerIcon.TYPE_WAIT,
        "cell" to PointerIcon.TYPE_CELL,
        "crosshair" to PointerIcon.TYPE_CROSSHAIR,
        "text" to PointerIcon.TYPE_TEXT,
        "vertical_text" to PointerIcon.TYPE_VERTICAL_TEXT,
        "alias" to PointerIcon.TYPE_ALIAS,
        "copy" to PointerIcon.TYPE_COPY,
        "move" to PointerIcon.TYPE_ALL_SCROLL,
        "no_drop" to PointerIcon.TYPE_NO_DROP,
        "not_allowed" to PointerIcon.TYPE_NO_DROP,
        "grab" to PointerIcon.TYPE_GRAB,
        "grabbing" to PointerIcon.TYPE_GRABBING,
        "e_resize" to PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW,
        "n_resize" to PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW,
        "ne_resize" to PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW,
        "nw_resize" to PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW,
        "s_resize" to PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW,
        "se_resize" to PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW,
        "sw_resize" to PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW,
        "w_resize" to PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW,
        "ew_resize" to PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW,
        "ns_resize" to PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW,
        "nesw_resize" to PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW,
        "nwse_resize" to PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW,
        "col_resize" to PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW,
        "row_resize" to PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW,
        "all_scroll" to PointerIcon.TYPE_ALL_SCROLL,
        "zoom_in" to PointerIcon.TYPE_ZOOM_IN,
        "zoom_out" to PointerIcon.TYPE_ZOOM_OUT,
        "dnd_ask" to PointerIcon.TYPE_COPY,
        "all_resize" to PointerIcon.TYPE_ALL_SCROLL,
    ).map { (_, icon) -> icon }
