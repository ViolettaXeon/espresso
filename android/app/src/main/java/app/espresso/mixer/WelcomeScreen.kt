@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.espresso.mixer

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun WelcomeScreen(onFinish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = step > 0) { step-- }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
                Column(Modifier.fillMaxWidth().background(colors.primaryContainer).padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (step > 0) IconButton(onClick = { step-- }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver")
                        }
                        LinearWavyProgressIndicator(progress = { (step + 1) / 3f }, modifier = Modifier.weight(1f))
                        Text("${step + 1}/3", color = colors.onPrimaryContainer)
                    }
                    Box(Modifier.fillMaxWidth().height(112.dp), contentAlignment = Alignment.Center) {
                        if (step == 0) Image(painterResource(R.drawable.espresso_wordmark), "Espresso",
                            Modifier.width(172.dp).height(106.dp))
                        else {
                            Canvas(Modifier.size(90.dp)) {
                                val radius = size.minDimension / 2
                                drawCircle(colors.primary.copy(alpha = .22f), radius * .95f, style = Stroke(2.dp.toPx()))
                                drawCircle(colors.primary.copy(alpha = .30f), radius * .78f, style = Stroke(2.dp.toPx()))
                                drawCircle(colors.primary, radius * .58f)
                            }
                            Icon(if (step == 1) Icons.Rounded.Security else Icons.Rounded.Check,
                                null, Modifier.size(28.dp), tint = colors.onPrimary)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                key(step) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (step) {
                            0 -> {
                                WelcomeTitle("Bienvenido a Espresso")
                                Text("Escucha música de YouTube Music o agrega tus propios archivos. Antes de empezar, puedes revisar qué acceso usa Espresso y para qué.")
                            }
                            1 -> {
                                WelcomeTitle("Revisa los permisos")
                                Text("Puedes continuar y conceder acceso más adelante, cuando uses cada función.")
                                PermissionDetails()
                            }
                            else -> {
                                WelcomeTitle("Todo listo")
                                Text("Puedes volver a revisar los permisos desde Configuración en cualquier momento.")
                            }
                        }
                    }
                }
                Button(onClick = { if (step == 2) onFinish() else step++ },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).heightIn(min = 48.dp)) {
                    Text(when (step) { 0 -> "Empezar"; 1 -> "Continuar"; else -> "Empezar a escuchar" })
                }
            }
        }
    }
}

@Composable
internal fun PermissionsScreen(back: () -> Unit, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
        WelcomeTitle("Permisos de Espresso")
        PermissionDetails()
    }
}

@Composable
private fun WelcomeTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
}

@Composable
private fun PermissionDetails() {
    val context = LocalContext.current
    val manager = context.getSystemService(NotificationManager::class.java)
    var notifications by remember { mutableStateOf(manager?.areNotificationsEnabled() == true) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var settingsError by remember { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        notifications = manager?.areNotificationsEnabled() == true
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = manager?.areNotificationsEnabled() == true
    }
    val allowNotifications: () -> Unit = {
        val activity = context as? Activity
        if (Build.VERSION.SDK_INT >= 33 && (!attempted ||
                activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true)) {
            attempted = true
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            try {
                settings.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            } catch (_: ActivityNotFoundException) { settingsError = true }
        }
    }

    Text("Acceso opcional", style = MaterialTheme.typography.titleMedium)
    PermissionCard(Icons.Rounded.Notifications, "Notificaciones",
        "Muestran el progreso y avisan cuando una actualización está lista.",
        if (notifications) "Permitidas" else "Desactivadas",
        if (notifications) null else allowNotifications)
    PermissionCard(Icons.Rounded.Update, "Instalación de actualizaciones",
        "Android puede pedir autorización para abrir un APK descargado por Espresso. Puedes concederla al actualizar.",
        if (context.packageManager.canRequestPackageInstalls()) "Permitida" else "Se solicita al actualizar")
    if (settingsError) Text("Abre los ajustes de Android para cambiar las notificaciones.")

    Text("Acceso para las funciones básicas", style = MaterialTheme.typography.titleMedium)
    PermissionCard(Icons.Rounded.FolderOpen, "Archivos de audio",
        "Al importar música, Android te deja elegir los archivos que Espresso puede abrir.",
        "Solo los archivos que selecciones")
    PermissionCard(Icons.Rounded.Wifi, "Conexión a Internet",
        "Se usa para YouTube Music, Canvas y la búsqueda de actualizaciones. El estado de red permite respetar el modo solo Wi-Fi.",
        "Incluido con la instalación")
}

@Composable
private fun PermissionCard(icon: ImageVector, title: String, description: String, status: String,
    action: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodyMedium)
                Text(status, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                if (action != null) TextButton(onClick = action) { Text("Permitir notificaciones") }
            }
        }
    }
}
