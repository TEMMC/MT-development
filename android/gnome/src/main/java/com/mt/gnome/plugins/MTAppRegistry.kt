package com.mt.gnome.plugins

/**
 * Public, versioned extension contract for MT Apps.
 *
 * Plugins register metadata and a factory; they never receive direct access to
 * another plugin's window. The desktop owns window placement, focus and input.
 */
data class MTAppDescriptor(
    val id: String,
    val name: String,
    val version: String,
    val description: String = "",
    val icon: String = "puzzle",
    val apiVersion: Int = MTAppRegistry.API_VERSION,
    val enabledByDefault: Boolean = true
) {
    init {
        require(id.matches(Regex("[a-z0-9][a-z0-9._-]{1,63}"))) { "Invalid MT App id: $id" }
        require(name.isNotBlank()) { "MT App name cannot be blank" }
        require(version.isNotBlank()) { "MT App version cannot be blank" }
    }
}

fun interface MTAppFactory {
    /** Returns a View owned by the MT-Desk window manager. */
    fun create(context: android.content.Context): android.view.View
}

data class MTAppRegistration(
    val descriptor: MTAppDescriptor,
    val factory: MTAppFactory
)

class MTAppRegistry {
    companion object { const val API_VERSION = 1 }

    private val registrations = linkedMapOf<String, MTAppRegistration>()

    @Synchronized
    fun register(registration: MTAppRegistration) {
        val descriptor = registration.descriptor
        require(descriptor.apiVersion == API_VERSION) {
            "MT App ${descriptor.id} requires API ${descriptor.apiVersion}; host supports $API_VERSION"
        }
        require(!registrations.containsKey(descriptor.id)) {
            "MT App already registered: ${descriptor.id}"
        }
        registrations[descriptor.id] = registration
    }

    @Synchronized
    fun unregister(id: String): Boolean = registrations.remove(id) != null

    @Synchronized
    fun find(id: String): MTAppRegistration? = registrations[id]

    @Synchronized
    fun list(): List<MTAppDescriptor> = registrations.values
        .map { it.descriptor }
        .sortedBy { it.name.lowercase() }

    @Synchronized
    fun clear() = registrations.clear()
}
