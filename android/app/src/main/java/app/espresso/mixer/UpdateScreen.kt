@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.espresso.mixer

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable
internal fun UpdateInstaller(updates: AndroidUpdates, notify: (String) -> Unit) {
    val context = LocalContext.current
    val currentNotify = rememberUpdatedState(notify)
    val packageInstaller = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) updates.installerUnavailable("La instalación no se completó.")
    }
    val openInstaller: () -> Unit = install@{
        val apk = updates.pendingApk ?: return@install
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
            @Suppress("DEPRECATION")
            val install = Intent(Intent.ACTION_INSTALL_PACKAGE, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
            packageInstaller.launch(install)
            updates.installerOpened()
        } catch (_: ActivityNotFoundException) {
            updates.installerUnavailable("Android no tiene un instalador de paquetes disponible.")
            currentNotify.value("No se pudo abrir el instalador de Android.")
        } catch (_: SecurityException) {
            updates.installerUnavailable("Android bloqueó la apertura del instalador.")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        updates.permissionFlowFinished()
        if (context.packageManager.canRequestPackageInstalls()) openInstaller()
        else updates.installerUnavailable("Android requiere permiso para instalar actualizaciones desde Espresso.")
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val pending = updates.pendingApk
    LaunchedEffect(pending, resumed) {
        if (pending == null || !resumed) return@LaunchedEffect
        if (context.packageManager.canRequestPackageInstalls()) {
            openInstaller()
        } else if (updates.requestInstallPermission()) {
            try {
                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", context.packageName, null)))
            } catch (_: ActivityNotFoundException) {
                updates.permissionFlowFinished()
                updates.installerUnavailable("No se pudo abrir el ajuste de instalación de Android.")
            }
        }
    }
}

@Composable
internal fun SettingsScreen(openUpdates: () -> Unit, openCanvas: () -> Unit, openPermissions: () -> Unit, openAppearance: () -> Unit, back: () -> Unit, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BackButton(back)
        Text("Configuración", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black)
        Surface(onClick = openAppearance, color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(26.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text("Apariencia", style = MaterialTheme.typography.titleMedium)
                Text("Tema, icono y frecuencia de pantalla", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Surface(onClick = openUpdates, color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(26.dp)) {
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(Icons.Rounded.Update, null)
                Column {
                    Text("Actualizaciones", style = MaterialTheme.typography.titleMedium)
                    Text("Versión, registro de cambios y descargas", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Surface(onClick = openCanvas, color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(26.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text("Canvas", style = MaterialTheme.typography.titleMedium)
                Text("Portadas animadas, Wi-Fi y caché", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Surface(onClick = openPermissions, color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(26.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text("Permisos", style = MaterialTheme.typography.titleMedium)
                Text("Notificaciones, archivos y actualizaciones", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun UpdatesScreen(updates: AndroidUpdates, back: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        BackButton(back)
        Text("Actualizaciones", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black)
        Text("Versiones de Android y notas de la versión", color = MaterialTheme.colorScheme.onSurfaceVariant)

        Surface(shape = RoundedCornerShape(30.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(Icons.Rounded.Update, null, Modifier.padding(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Versión actual", style = MaterialTheme.typography.labelLarge)
                        Text(updates.version, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        updates.latestTag?.let { Text("Publicación: $it", style = MaterialTheme.typography.bodySmall) }
                    }
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text("Midnightly", Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                HorizontalDivider()
                FilledTonalButton(onClick = {
                    val url = updates.notesUrl ?: "https://github.com/ViolettaXeon/espresso/releases"
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: ActivityNotFoundException) {
                        updates.installerUnavailable("No hay un navegador disponible para el registro de cambios.")
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.History, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Ver registro de cambios")
                }
                OutlinedButton(onClick = {
                    updates.check()
                }, enabled = !updates.active && updates.pendingApk == null,
                    modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Update, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Buscar actualizaciones")
                }
            }
        }

        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(updates.status, style = MaterialTheme.typography.bodyMedium)
                if (updates.active) UpdateProgress(updates.progress)
                updates.lastCheck?.let {
                    Text("Última búsqueda · ${DateFormat.getDateTimeInstance().format(Date.from(it))}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun BackButton(back: () -> Unit) {
    IconButton(onClick = back) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver")
    }
}

@Composable
internal fun UpdateProgress(progress: Float?) {
    val stroke = with(LocalDensity.current) { Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round) }
    val indicator = Modifier.fillMaxWidth().height(18.dp)
    if (progress == null) {
        LinearWavyProgressIndicator(indicator, stroke = stroke, trackStroke = stroke)
    } else {
        LinearWavyProgressIndicator(progress = { progress }, modifier = indicator, stroke = stroke, trackStroke = stroke)
        Text("${(progress * 100).roundToInt()} %", style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateOffer(updates: AndroidUpdates, release: AndroidRelease) {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        updates.downloadOffer()
    }
    ModalBottomSheet(onDismissRequest = updates::ignoreOffer, sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true
    )) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.84f).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Nueva actualización disponible", style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold)
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(release.tag, Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (line in release.notes.ifBlank { "Hay una nueva compilación de Espresso." }.lines()) {
                    if (line.isBlank()) continue
                    val heading = line.startsWith("#")
                    val text = line.trimStart('#').trim()
                        .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1").replace("**", "")
                    Text(text, style = if (heading) MaterialTheme.typography.titleLarge
                        else MaterialTheme.typography.bodyMedium)
                }
            }
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                else updates.downloadOffer()
            }, modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
            TextButton(onClick = updates::ignoreOffer, modifier = Modifier.fillMaxWidth()) { Text("Ignorar") }
        }
    }
}
