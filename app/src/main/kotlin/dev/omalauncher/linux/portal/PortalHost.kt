package dev.omalauncher.linux.portal

import java.io.File

data class Appearance(
    val dark: Boolean,
    val accent: Triple<Double, Double, Double>,
)

data class PickRequest(
    val title: String,
    val kind: Kind,
    val multiple: Boolean = false,
    val folder: String? = null,
    val name: String = "",
) {
    enum class Kind { FILES, FOLDER, SAVE }
}

interface PortalHost {
    fun appearance(): Appearance

    fun openUrl(url: String): Boolean

    fun openFile(file: File): Boolean

    fun openFolder(folder: File): Boolean

    fun notify(
        replacing: Int?,
        title: String,
        text: String?,
    ): Int?

    fun cancelNotification(id: Int)

    fun keepScreenOn(on: Boolean)

    suspend fun pick(request: PickRequest): List<String>
}
