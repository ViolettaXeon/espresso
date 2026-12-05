package app.espresso.mixer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
internal fun AccountMenu(version: String, dismiss: () -> Unit, openSettings: () -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = RoundedCornerShape(30.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 550.dp).verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    AccountMenuItem("Iniciar sesión", Icons.Rounded.AccountCircle,
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 6.dp),
                        featured = true)
                    AccountMenuItem("Iniciar sesión con token", Icons.Rounded.Key,
                        RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp))
                }
                AccountMenuItem("Estadísticas", Icons.Rounded.QueryStats, RoundedCornerShape(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    AccountMenuItem("Integraciones", Icons.Rounded.Extension,
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
                    AccountMenuItem("Ajustes", Icons.Rounded.Settings,
                        RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp),
                        onClick = openSettings)
                }
                Text("Espresso · $version", Modifier.align(Alignment.CenterHorizontally).padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AccountMenuItem(label: String, icon: ImageVector, shape: RoundedCornerShape,
    featured: Boolean = false, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val enabled = onClick != null
    val content = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .58f)
    Surface(shape = shape, color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { onClick?.invoke() }
            .heightIn(min = if (featured) 84.dp else 56.dp).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (featured) {
                Surface(shape = CircleShape, color = colors.primaryContainer) {
                    Icon(icon, null, Modifier.padding(9.dp).size(27.dp), tint = colors.onPrimaryContainer)
                }
            } else {
                Icon(icon, null, Modifier.size(24.dp), tint = if (enabled) colors.primary else content)
            }
            Text(label, color = content, fontWeight = FontWeight.SemiBold,
                style = if (featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
        }
    }
}
