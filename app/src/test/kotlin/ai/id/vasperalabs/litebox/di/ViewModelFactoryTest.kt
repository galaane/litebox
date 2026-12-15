package ai.id.vasperalabs.litebox.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ViewModelFactoryTest {
    private class SampleViewModel(val label: String) : ViewModel()
    private class OtherViewModel : ViewModel()

    @Test
    fun viewModelFactory_returnsTypedInstanceLazilyAndRejectsUnsupportedClass() {
        var invocations = 0
        val factory = viewModelFactory {
            invocations++
            SampleViewModel(label = "lazy-$invocations")
        }

        // Constructing the factory must NOT invoke the creator lambda eagerly (:phoenix guard invariant).
        assertEquals(0, invocations)

        val store = ViewModelStore()
        try {
            val provider = ViewModelProvider(store, factory)
            val first = provider[SampleViewModel::class.java]
            val second = provider[SampleViewModel::class.java]

            assertEquals(1, invocations)
            assertSame(first, second)
            assertEquals("lazy-1", first.label)
        } finally {
            store.clear()
        }

        val error = assertThrows(IllegalArgumentException::class.java) {
            factory.create(OtherViewModel::class.java)
        }
        assertEquals("Unsupported ViewModel class: ${OtherViewModel::class.java.name}", error.message)
    }
}
