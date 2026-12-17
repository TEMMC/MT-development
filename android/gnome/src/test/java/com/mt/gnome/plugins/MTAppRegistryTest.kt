package com.mt.gnome.plugins

import org.junit.Assert.*
import org.junit.Test

class MTAppRegistryTest {
    private fun app(id: String, name: String = id) = MTAppRegistration(
        MTAppDescriptor(id = id, name = name, version = "1.0"),
        MTAppFactory { android.view.View(it) }
    )

    @Test fun registersAndListsAppsByName() {
        val registry = MTAppRegistry()
        registry.register(app("mt.terminal", "MT Terminal"))
        registry.register(app("mt.files", "MT Files"))
        assertEquals(listOf("mt.files", "mt.terminal"), registry.list().map { it.id })
    }

    @Test fun rejectsDuplicateIds() {
        val registry = MTAppRegistry()
        registry.register(app("mt.files"))
        try {
            registry.register(app("mt.files"))
            fail("Duplicate registration must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun unregisterRemovesApp() {
        val registry = MTAppRegistry()
        registry.register(app("mt.files"))
        assertTrue(registry.unregister("mt.files"))
        assertFalse(registry.unregister("mt.files"))
        assertTrue(registry.list().isEmpty())
    }

    @Test fun rejectsUnsupportedApiVersion() {
        val registry = MTAppRegistry()
        val incompatible = MTAppRegistration(
            MTAppDescriptor("mt.future", "Future", "1.0", apiVersion = 99),
            MTAppFactory { android.view.View(it) }
        )
        try {
            registry.register(incompatible)
            fail("Unsupported API version must be rejected")
        } catch (_: IllegalArgumentException) { }
    }
}
