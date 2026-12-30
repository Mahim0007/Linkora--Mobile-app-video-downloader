package app.linkora.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.Prefs
import app.linkora.net.AccountActivity
import kotlinx.coroutines.launch
import app.linkora.data.formatBytes
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.ThemeMode

@Composable
fun AuthScreen(
    onBack: () -> Unit,
    onAuth: (create: Boolean, email: String, password: String) -> Unit,
    onGuest: () -> Unit,
    busy: Boolean,
    error: String?,
) {
    val c = LocalLinkoraColors.current
    var create by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 22.dp),
    ) {
        item {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.ink,
                    modifier = Modifier.size(26.dp).clickable { onBack() })
                Spacer(Modifier.width(14.dp))
                Wordmark()
            }
            Spacer(Modifier.height(30.dp))
            Text("Sign in to your account", color = c.ink, fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(8.dp))
            Text("Sync saved links, history, and quality presets across devices.",
                color = c.secondaryInk, fontSize = 14.5.sp)
            Spacer(Modifier.height(24.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
                    .padding(5.dp),
            ) {
                listOf(false to "Sign in", true to "Create account").forEach { (isCreate, label) ->
                    val sel = create == isCreate
                    Box(
                        Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (sel) c.surface else Color.Transparent)
                            .clickable { create = isCreate },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontWeight = FontWeight.Bold, fontSize = 14.5.sp,
                            color = if (sel) c.ink else c.secondaryInk)
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            Text("Email", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = email, onValueChange = { email = it }, singleLine = true,
                placeholder = { Text("you@example.com") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Password", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                if (!create) Text("Forgot password?", color = c.accent, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = password, onValueChange = { password = it }, singleLine = true,
                placeholder = { Text("••••••••••") },
                visualTransformation = if (showPassword) VisualTransformation.None
                                       else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    Icon(
                        if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = "Show password", tint = c.secondaryInk,
                        modifier = Modifier.clickable { showPassword = !showPassword },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
            if (error != null) {
                Spacer(Modifier.height(12.dp))
                Text(error, color = c.accent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(22.dp))
            if (busy) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = c.accent)
                }
            } else {
                PrimaryButton(
                    text = if (create) "Create account" else "Sign in",
                    enabled = email.contains("@") && password.length >= 10,
                ) { onAuth(create, email.trim(), password) }
            }
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp))
                    .border(1.5.dp, c.border, RoundedCornerShape(16.dp))
                    .clickable { onGuest() },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Person, null, tint = c.ink, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Continue as guest", color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "No account required to download. History stays on this device.",
                color = c.mutedInk, fontSize = 13.sp,
            )
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
fun ProfileScreen(
    email: String?,
    savedCount: Int,
    storageBytes: Long,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onSettings: () -> Unit,
    onHistory: () -> Unit,
    onToggleTheme: () -> Unit,
    loadActivity: (suspend () -> AccountActivity?)? = null,
    onRevokeSession: (suspend (String) -> Boolean)? = null,
) {
    val c = LocalLinkoraColors.current
    LazyColumn(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.ink,
                    modifier = Modifier.size(26.dp).clickable { onBack() })
                Spacer(Modifier.width(14.dp))
                Text("Profile", color = c.ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Icon(
                    if (c.isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                    "Theme", tint = c.ink,
                    modifier = Modifier.size(24.dp).clickable { onToggleTheme() },
                )
            }
            Spacer(Modifier.height(10.dp))
        }
        if (email == null) {
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(76.dp).clip(CircleShape).background(c.raised),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Person, null, tint = c.secondaryInk,
                            modifier = Modifier.size(38.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("Browsing as guest", color = c.ink, fontWeight = FontWeight.ExtraBold,
                        fontSize = 20.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Downloads stay on this phone. Sign in to sync history, " +
                            "saved presets, and link queues.",
                        color = c.secondaryInk, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(20.dp))
                    Box(
                        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp))
                            .background(c.ink).clickable { onSignIn() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Sign in or create account", color = c.canvas,
                            fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                    }
                }
            }
        } else {
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(62.dp).clip(CircleShape).background(c.raised),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            email.take(2).uppercase(), color = c.ink,
                            fontWeight = FontWeight.ExtraBold, fontSize = 20.sp,
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(email.substringBefore("@"), color = c.ink,
                            fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(email, color = c.secondaryInk, fontSize = 13.5.sp)
                        Text("Synced across devices", color = c.success, fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ProfileStat(Modifier.weight(1f), savedCount.toString(), "Saved files")
                    ProfileStat(Modifier.weight(1f), formatBytes(storageBytes), "Storage used")
                    ProfileStat(Modifier.weight(1f), "5", "Platforms")
                }
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(vertical = 6.dp),
            ) {
                MenuRow(Icons.Filled.Tune, "App settings", "Clipboard, quality, folder & theme") {
                    onSettings()
                }
                MenuRow(Icons.Filled.History, "Download history",
                    "$savedCount videos & audio tracks") { onHistory() }
                MenuRow(Icons.Filled.Storage, "Storage & cache",
                    "${formatBytes(storageBytes)} saved on device") { onHistory() }
            }
        }
        if (email != null && loadActivity != null) {
            item {
                DevicesAndActivity(loadActivity, onRevokeSession)
            }
        }
        if (email != null) {
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                        .background(c.accentSoft).clickable { onSignOut() }
                        .padding(vertical = 17.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, null, tint = c.accent)
                    Spacer(Modifier.width(10.dp))
                    Text("Log out", color = c.accent, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp)
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun ProfileStat(modifier: Modifier, value: String, label: String) {
    val c = LocalLinkoraColors.current
    Column(
        modifier.clip(RoundedCornerShape(18.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(18.dp)).padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = c.ink, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
        Text(label, color = c.secondaryInk, fontSize = 11.5.sp)
    }
}

@Composable
private fun MenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String, subtitle: String, onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.secondaryInk, modifier = Modifier.size(23.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = c.mutedInk)
    }
}

@Composable
fun SettingsScreen(
    prefs: Prefs,
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    var clipboard by remember { mutableStateOf(prefs.clipboardDetect) }
    var notify by remember { mutableStateOf(prefs.notifyComplete) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var quality by remember { mutableStateOf(prefs.defaultQuality) }
    var audio by remember { mutableStateOf(prefs.defaultAudio) }
    var server by remember { mutableStateOf(prefs.serverUrl) }

    LazyColumn(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.ink,
                    modifier = Modifier.size(26.dp).clickable { onBack() })
                Spacer(Modifier.width(14.dp))
                Text("Settings", color = c.ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            Text("Downloads & clipboard", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(vertical = 4.dp),
            ) {
                SwitchRow("Clipboard auto-detect",
                    "Show preview card when a link is copied", clipboard) {
                    clipboard = it; prefs.clipboardDetect = it
                }
                CycleRow("Default video quality", "Preferred resolution on quick save", quality) {
                    quality = when (quality) {
                        "1080p MP4" -> "720p MP4"; "720p MP4" -> "360p MP4"
                        "360p MP4" -> "4K MP4"; else -> "1080p MP4"
                    }
                    prefs.defaultQuality = quality
                }
                CycleRow("Default audio format", "Used for audio-only extraction", audio) {
                    audio = when (audio) {
                        "MP3 320k" -> "MP3 128k"; "MP3 128k" -> "M4A 256k"; else -> "MP3 320k"
                    }
                    prefs.defaultAudio = audio
                }
                CycleRow("Download folder", "On-device save path", "/Downloads/Linkora") {}
            }
        }
        item {
            Text("Appearance", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
                    .padding(5.dp),
            ) {
                ThemeMode.entries.forEach { mode ->
                    val sel = themeMode == mode
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (sel) c.surface else Color.Transparent)
                            .clickable { onThemeChange(mode) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            mode.name.lowercase().replaceFirstChar { it.uppercase() },
                            fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            color = if (sel) c.ink else c.secondaryInk,
                        )
                    }
                }
            }
        }
        item {
            Text("Notifications", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(vertical = 4.dp),
            ) {
                SwitchRow("Download complete", "Notify when video or audio finishes", notify) {
                    notify = it; prefs.notifyComplete = it
                }
                SwitchRow("Wi-Fi only downloads", "Pause large files on cellular data", wifiOnly) {
                    wifiOnly = it; prefs.wifiOnly = it
                }
            }
        }
        item {
            Text("Server", color = c.secondaryInk, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = server,
                onValueChange = { server = it; prefs.serverUrl = it },
                singleLine = true,
                placeholder = { Text("https://api.linkora.example (empty = demo mode)") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Linkora v1.0 · Studio Edition · History and files stay on this phone.",
                color = c.mutedInk, fontSize = 12.5.sp,
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean,
                      onChange: (Boolean) -> Unit) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CycleRow(title: String, subtitle: String, value: String, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
        Text(value, color = c.secondaryInk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

/** Signed-in devices + recent login activity, fetched from the server.
 *  Demo mode / offline / no server -> a calm empty state, never an error. */
@Composable
private fun DevicesAndActivity(
    loadActivity: suspend () -> AccountActivity?,
    onRevokeSession: (suspend (String) -> Boolean)?,
) {
    val c = LocalLinkoraColors.current
    var activity by remember { mutableStateOf<AccountActivity?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var revoking by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(refreshKey) {
        activity = runCatching { loadActivity() }.getOrNull()
        loaded = true
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(18.dp),
    ) {
        Text("Devices & login activity", color = c.ink,
            fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(4.dp))
        Text("You stay signed in on this phone until you log out.",
            color = c.secondaryInk, fontSize = 12.5.sp)
        Spacer(Modifier.height(12.dp))
        when {
            !loaded -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = c.accent,
                    modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Loading devices…", color = c.secondaryInk, fontSize = 13.5.sp)
            }
            activity == null || (activity!!.sessions.isEmpty() &&
                activity!!.events.isEmpty()) ->
                Text(
                    "Device activity will appear here once the Linkora " +
                        "server is connected.",
                    color = c.mutedInk, fontSize = 13.5.sp,
                )
            else -> {
                val data = activity!!
                if (data.sessions.isNotEmpty()) {
                    Text("Signed-in devices (${data.sessions.size})",
                        color = c.secondaryInk, fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp)
                    Spacer(Modifier.height(8.dp))
                    data.sessions.forEach { session ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(session.deviceName, color = c.ink,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.5.sp)
                                    if (session.current) {
                                        Spacer(Modifier.width(8.dp))
                                        Text("This device", color = c.success,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.5.sp)
                                    }
                                }
                                Text(
                                    listOf(
                                        session.ip,
                                        "last active " +
                                            formatActivityTime(session.lastUsedAtSec),
                                    ).filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    color = c.mutedInk, fontSize = 12.sp,
                                )
                            }
                            if (!session.current && onRevokeSession != null) {
                                Text(
                                    if (revoking == session.sessionId)
                                        "Logging out…" else "Log out",
                                    color = c.accent, fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.clickable(
                                        enabled = revoking == null,
                                    ) {
                                        revoking = session.sessionId
                                        scope.launch {
                                            runCatching {
                                                onRevokeSession(session.sessionId)
                                            }
                                            revoking = null
                                            refreshKey++
                                        }
                                    }.padding(6.dp),
                                )
                            }
                        }
                    }
                }
                if (data.events.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("Recent logins", color = c.secondaryInk,
                        fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    Spacer(Modifier.height(8.dp))
                    data.events.take(8).forEach { event ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(loginEventLabel(event.event), color = c.ink,
                                fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                            Text(
                                listOf(event.deviceName, event.ip,
                                    formatActivityTime(event.createdAtSec))
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                color = c.mutedInk, fontSize = 11.5.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun loginEventLabel(event: String): String = when (event) {
    "login" -> "Signed in"
    "register" -> "Account created"
    "login_failed" -> "Failed sign-in"
    "logout" -> "Signed out"
    "refresh_reuse" -> "Session blocked (token reuse)"
    else -> event
}

private fun formatActivityTime(epochSec: Long): String {
    if (epochSec <= 0) return ""
    return java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.US)
        .format(java.util.Date(epochSec * 1000))
}
