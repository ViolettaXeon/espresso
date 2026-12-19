package app.espresso.mixer

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
internal fun mixLibrary(): Library {
    val context = LocalContext.current
    val owner = remember(context) { context.activityViewModelOwner() }
        ?: checkNotNull(LocalViewModelStoreOwner.current)
    return viewModel(viewModelStoreOwner = owner, key = "espresso-mix-library")
}

private tailrec fun Context.activityViewModelOwner(): ViewModelStoreOwner? = when (this) {
    is ViewModelStoreOwner -> this
    is ContextWrapper -> baseContext.activityViewModelOwner()
    else -> null
}
