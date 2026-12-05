package app.espresso.mixer

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal enum class LauncherIcon(val title: String, val alias: String, val artwork: Int? = null) {
    Original("Original", "EspressoLauncher"),
    Rose("Rosa", "EspressoRoseLauncher"),
    Dynamic("Dinámico", "EspressoDynamicLauncher"),
    GtaVi("GTA VI", "EspressoGtaViLauncher", R.drawable.espresso_icon_gta_vi),
    Paradise("Paradise", "EspressoParadiseLauncher", R.drawable.espresso_icon_paradise),
    LustForLife("Lust For Life", "EspressoLustForLifeLauncher", R.drawable.espresso_icon_lust_for_life)
}

internal class Appearance(private val context: Context) {
    private val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    var dynamicColor by mutableStateOf(prefs.getBoolean("dynamicColor", true))
        private set
    var oled by mutableStateOf(prefs.getBoolean("oled", false))
        private set
    var highRefresh by mutableStateOf(prefs.getBoolean("highRefresh", false))
        private set
    var launcherIcon by mutableStateOf(LauncherIcon.entries.firstOrNull {
        context.packageManager.getComponentEnabledSetting(component(it)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } ?: LauncherIcon.Original)
        private set

    fun useDynamicColor(value: Boolean) {
        dynamicColor = value
        prefs.edit().putBoolean("dynamicColor", value).apply()
    }

    fun useOled(value: Boolean) {
        oled = value
        prefs.edit().putBoolean("oled", value).apply()
    }

    fun useHighRefresh(value: Boolean) {
        highRefresh = value
        prefs.edit().putBoolean("highRefresh", value).apply()
    }

    private fun component(icon: LauncherIcon) = ComponentName(context, "${context.packageName}.${icon.alias}")

    fun selectIcon(icon: LauncherIcon) {
        if (launcherIcon == icon) return
        val pm = context.packageManager
        val enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val flags = PackageManager.DONT_KILL_APP
        if (Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(LauncherIcon.entries.map {
                PackageManager.ComponentEnabledSetting(component(it), if (it == icon) enable else disable, flags)
            })
        } else {
            pm.setComponentEnabledSetting(component(icon), enable, flags)
            pm.setComponentEnabledSetting(component(launcherIcon), disable, flags)
        }
        launcherIcon = icon
    }
}

@Suppress("DEPRECATION")
internal fun Activity.modeAt90Hz(): Int {
    val screen = (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay) ?: return 0
    val current = screen.mode
    return screen.supportedModes
        .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
        .minByOrNull { abs(it.refreshRate - 90f) }
        ?.takeIf { abs(it.refreshRate - 90f) < 1f }?.modeId ?: 0
}

@Composable
internal fun AppearanceScreen(appearance: Appearance, supports90Hz: Boolean, openIcons: () -> Unit,
    back: () -> Unit, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalIconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
        Text("Apariencia", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        AppearanceSwitch(Icons.Rounded.Palette, "Material You dinámico",
            if (Build.VERSION.SDK_INT >= 31) "Usa la paleta de colores del teléfono."
            else "Disponible desde Android 12.", appearance.dynamicColor && Build.VERSION.SDK_INT >= 31,
            appearance::useDynamicColor, enabled = Build.VERSION.SDK_INT >= 31)
        AppearanceSwitch(Icons.Rounded.DarkMode, "Negro puro (OLED)",
            "Usa fondo negro cuando el teléfono esté en modo oscuro.", appearance.oled, appearance::useOled)
        AppearanceSwitch(Icons.Rounded.Speed, "Preferir 90 Hz",
            if (supports90Hz) "Solicita 90 Hz mientras usas Espresso."
            else "La pantalla actual no ofrece 90 Hz a esta resolución.",
            appearance.highRefresh && supports90Hz, appearance::useHighRefresh, enabled = supports90Hz)
        Surface(onClick = openIcons, shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainer) {
            ListItem(headlineContent = { Text("Icono de la aplicación") },
                supportingContent = { Text(appearance.launcherIcon.title) },
                leadingContent = { LauncherIconPreview(appearance.launcherIcon, Modifier.size(44.dp)) },
                trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent))
        }
    }
}

@Composable
private fun AppearanceSwitch(icon: ImageVector, label: String, description: String, checked: Boolean,
    change: (Boolean) -> Unit, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(22.dp), color = if (checked) colors.secondaryContainer else colors.surfaceContainer) {
        ListItem(modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
            headlineContent = { Text(label) }, supportingContent = { Text(description) },
            leadingContent = { Icon(icon, null) },
            trailingContent = { Switch(checked, onCheckedChange = null, enabled = enabled, thumbContent = {
                if (checked) Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize))
            }) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent))
    }
}

@Composable
internal fun LauncherIconsScreen(appearance: Appearance, back: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    var error by remember { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        FilledTonalIconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
        Text("Icono de la aplicación", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(34.dp), color = colors.secondaryContainer) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LauncherIconPreview(appearance.launcherIcon, Modifier.size(112.dp))
                Text(appearance.launcherIcon.title, style = MaterialTheme.typography.titleLarge)
                Text("Icono actual", style = MaterialTheme.typography.labelLarge)
            }
        }
        Text("Iconos disponibles", style = MaterialTheme.typography.titleLarge)
        for (icons in LauncherIcon.entries.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (icon in icons) {
                    val selected = appearance.launcherIcon == icon
                    Surface(onClick = {
                        error = try {
                            appearance.selectIcon(icon)
                            false
                        } catch (_: IllegalArgumentException) { true }
                        catch (_: SecurityException) { true }
                    }, selected = selected, modifier = Modifier.weight(1f), shape = RoundedCornerShape(22.dp),
                        color = if (selected) colors.primaryContainer else colors.surfaceContainer) {
                        Column(Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LauncherIconPreview(icon, Modifier.fillMaxWidth(.78f).aspectRatio(1f))
                            Text(icon.title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        Text("Dinámico usa los colores de tu teléfono en lanzadores compatibles con iconos temáticos.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (error) Text("Android no pudo cambiar el icono.", color = colors.error)
    }
}

@Composable
private fun LauncherIconPreview(icon: LauncherIcon, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val background = when (icon) {
        LauncherIcon.Original -> Color(0xFF1D141B)
        LauncherIcon.Rose -> Color(0xFF65354E)
        LauncherIcon.Dynamic -> colors.primaryContainer
        else -> Color.Transparent
    }
    Surface(modifier, shape = RoundedCornerShape(27), color = background) {
        Box(contentAlignment = Alignment.Center) {
            if (icon.artwork != null) {
                Image(painterResource(icon.artwork), null, Modifier.fillMaxSize())
            } else if (icon == LauncherIcon.Dynamic) {
                Image(painterResource(R.drawable.ic_espresso_themed), null, Modifier.fillMaxSize(),
                    colorFilter = ColorFilter.tint(colors.onPrimaryContainer))
            } else Image(painterResource(R.mipmap.ic_espresso_foreground), null, Modifier.fillMaxSize())
        }
    }
}
