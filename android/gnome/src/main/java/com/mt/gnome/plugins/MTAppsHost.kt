package com.mt.gnome.plugins

import android.content.Context
import com.mt.gnome.window.MTWindowManager

/** Launches registered MT Apps as independent MT-Desk-managed view windows. */
class MTAppsHost(
    private val context: Context,
    private val windows: MTWindowManager,
    private val registry: MTAppRegistry
) {
    fun register(registration: MTAppRegistration) = registry.register(registration)
    fun unregister(id: String): Boolean = registry.unregister(id)
    fun descriptors(): List<MTAppDescriptor> = registry.list()

    fun launch(id: String): MTWindowManager.WindowHandle {
        val app = requireNotNull(registry.find(id)) { "MT App is not registered: $id" }
        val view = app.factory.create(context)
        return windows.open(
            MTWindowManager.WindowSpec(
                id = app.descriptor.id,
                title = app.descriptor.name
            ),
            view
        )
    }
}
