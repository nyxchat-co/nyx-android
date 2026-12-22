package androidx.hilt.navigation.compose

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.nyx.nyxchat.di.LocalAssistedFactories
import com.nyx.nyxchat.di.LocalViewModelFactory

@Composable
inline fun <reified VM : ViewModel> hiltViewModel(
    viewModelStoreOwner: ViewModelStoreOwner =
        checkNotNull(LocalViewModelStoreOwner.current) { "No ViewModelStoreOwner was provided" },
    key: String? = null,
): VM = viewModel(viewModelStoreOwner, key, factory = LocalViewModelFactory.current)

@Composable
inline fun <reified VM : ViewModel, reified VMF : Any> hiltViewModel(
    viewModelStoreOwner: ViewModelStoreOwner =
        checkNotNull(LocalViewModelStoreOwner.current) { "No ViewModelStoreOwner was provided" },
    key: String? = null,
    noinline creationCallback: (VMF) -> VM,
): VM {
    val factories = LocalAssistedFactories.current
    return viewModel(
        viewModelStoreOwner,
        key,
        factory = viewModelFactory {
            initializer { creationCallback(VMF::class.java.cast(factories.getValue(VMF::class.java).get())!!) }
        },
    )
}
