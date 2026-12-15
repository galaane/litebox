package ai.id.vasperalabs.litebox.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

/**
 * Type-safe [ViewModelProvider.Factory] helper using checked [Class.cast] with zero unchecked casts.
 *
 * Keeps [create] lazy inside the `by viewModels { viewModelFactory { ... } }` provider block so `:phoenix`
 * guards execute before any Activity accesses initialized DI dependencies.
 */
internal inline fun <reified VM : ViewModel> viewModelFactory(
    crossinline create: () -> VM,
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(VM::class.java)) {
            "Unsupported ViewModel class: ${modelClass.name}"
        }
        return requireNotNull(modelClass.cast(create()))
    }
}
