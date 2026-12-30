package app.linkora.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import app.linkora.BuildConfig
import app.linkora.data.Prefs
import app.linkora.net.AccountActivity
import app.linkora.net.ForgotResult
import app.linkora.net.MeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import app.linkora.data.formatBytes
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont
import app.linkora.theme.ThemeMode


/** Official-style multicolor Google "G", drawn in Canvas (no binary
 *  asset needed): red top, yellow left, green bottom, blue right + bar. */
@Composable
fun GoogleGLogo(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.21f
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        fun segment(color: Color, start: Float, sweep: Float) {
            drawArc(
                color = color, startAngle = start, sweepAngle = sweep,
                useCenter = false, topLeft = topLeft, size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Butt),
            )
        }
        segment(Color(0xFFEA4335), 205f, 105f)   // red, top
        segment(Color(0xFFFBBC05), 140f, 62f)    // yellow, left
        segment(Color(0xFF34A853), 55f, 82f)     // green, bottom
        segment(Color(0xFF4285F4), -52f, 104f)   // blue, right
        // Blue horizontal bar of the G.
        drawRect(
            color = Color(0xFF4285F4),
            topLeft = Offset(size.width * 0.52f, size.height / 2f - stroke / 2f),
            size = Size(size.width * 0.48f, stroke),
        )
    }
}

@Composable
fun AuthScreen(
    onBack: () -> Unit,
    onAuth: (create: Boolean, email: String, password: String) -> Unit,
    onGuest: () -> Unit,
    busy: Boolean,
    error: String?,
    onForgotPassword: suspend (String) -> Result<ForgotResult> = {
        Result.failure(IllegalStateException(
            "Password reset needs the Linkora server."))
    },
    onResetPassword: suspend (String, String) -> Result<Unit> = { _, _ ->
        Result.failure(IllegalStateException(
            "Password reset needs the Linkora server."))
    },
    /** BuildConfig.GOOGLE_CLIENT_ID; empty = Google sign-in not set up. */
    googleClientId: String = "",
    /** Exchange a Google ID token for a Linkora session; returns email. */
    onGoogleLogin: suspend (String) -> Result<String> = {
        Result.failure(IllegalStateException(
            "Google account verified, but the Linkora account server " +
            "isn't live yet. Guest downloading works fully."))
    },
    onGoogleSignedIn: (String) -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    var create by remember { mutableStateOf(false) }
    var showForgot by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var email by remember { mutableStateOf("") }
    var confirmEmail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }
    var googleBusy by remember { mutableStateOf(false) }
    var googleError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Create-account validation: emails must match (trimmed,
    // case-insensitive), passwords must match and be >= 10 chars.
    val emailsMatch = email.trim().equals(confirmEmail.trim(), ignoreCase = true)
    val passwordsMatch = password == confirmPassword
    val emailMismatch = create && confirmEmail.isNotEmpty() && !emailsMatch
    val passwordMismatch = create && confirmPassword.isNotEmpty() && !passwordsMatch
    val passwordTooShort = create && password.isNotEmpty() && password.length < 10
    val formValid = if (create) {
        email.trim().contains("@") && emailsMatch &&
            password.length >= 10 && passwordsMatch
    } else {
        email.trim().contains("@") && password.length >= 10
    }

    fun signInWithGoogle() {
        if (googleBusy || busy) return
        if (googleClientId.isBlank()) {
            // Honest state: no OAuth client ID baked into this build yet
            // (see README "Google sign-in"). Never fake a success.
            googleError = "Google sign-in isn't set up yet. " +
                "It needs a Google OAuth client ID — see the project README."
            return
        }
        googleError = null
        googleBusy = true
        scope.launch {
            try {
                val option = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(googleClientId)
                    .setAutoSelectEnabled(false)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(option)
                    .build()
                // Credential Manager needs an Activity context; unwrap
                // any ContextWrapper Compose may hand us.
                var activityContext: android.content.Context = context
                while (activityContext is android.content.ContextWrapper &&
                    activityContext !is android.app.Activity) {
                    activityContext = activityContext.baseContext
                }
                val response = CredentialManager.create(activityContext)
                    .getCredential(activityContext, request)
                val credential = response.credential
                if (credential.type !=
                    GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    googleError = "Google sign-in failed. Try again."
                    return@launch
                }
                val idToken = GoogleIdTokenCredential
                    .createFrom(credential.data).idToken
                onGoogleLogin(idToken)
                    .onSuccess { mail -> onGoogleSignedIn(mail) }
                    .onFailure {
                        googleError = it.message
                            ?: "Google sign-in failed. Try again."
                    }
            } catch (e: GetCredentialCancellationException) {
                googleError = "Google sign-in cancelled."
            } catch (e: NoCredentialException) {
                googleError = "No Google account found on this device. " +
                    "Add one in Android Settings, then try again."
            } catch (e: GoogleIdTokenParsingException) {
                googleError = "Google sign-in failed. Try again."
            } catch (e: GetCredentialException) {
                googleError = "Google sign-in isn't available on this " +
                    "device right now. Try email sign-in instead."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never crash on an unexpected Credential Manager /
                // Play services failure.
                googleError = "Google sign-in failed. Try again, or " +
                    "continue as guest."
            } finally {
                googleBusy = false
            }
        }
    }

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
            Text(
                if (create) "Create your account"
                else "Sign in to your account",
                color = c.ink, fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(8.dp))
            // Figma S02 promises sync; Linkora has no cloud sync, so
            // keep the same nouns with honest on-device wording.
            Text(
                "Saved links, history, and quality presets stay on " +
                    "this device. Your account manages signed-in " +
                    "devices and login activity.",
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
            if (create) {
                Spacer(Modifier.height(18.dp))
                Text("Confirm email", color = c.ink,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmEmail,
                    onValueChange = { confirmEmail = it }, singleLine = true,
                    placeholder = { Text("you@example.com") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email),
                    isError = emailMismatch,
                    supportingText = if (emailMismatch) {
                        { Text("Emails don't match", color = c.accent) }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Password", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                if (!create) Text("Forgot Password", color = c.accent, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { showForgot = true }
                        .padding(4.dp))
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
                isError = passwordTooShort,
                supportingText = if (passwordTooShort) {
                    { Text("Use at least 10 characters", color = c.accent) }
                } else null,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
            if (create) {
                Spacer(Modifier.height(18.dp))
                Text("Confirm password", color = c.ink,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it }, singleLine = true,
                    placeholder = { Text("••••••••••") },
                    visualTransformation = if (showConfirmPassword)
                        VisualTransformation.None
                    else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        Icon(
                            if (showConfirmPassword)
                                Icons.Filled.VisibilityOff
                            else Icons.Filled.Visibility,
                            contentDescription = "Show confirm password",
                            tint = c.secondaryInk,
                            modifier = Modifier.clickable {
                                showConfirmPassword = !showConfirmPassword
                            },
                        )
                    },
                    isError = passwordMismatch,
                    supportingText = if (passwordMismatch) {
                        { Text("Passwords don't match", color = c.accent) }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                )
            }
            if (notice != null) {
                Spacer(Modifier.height(12.dp))
                Text(notice!!, color = c.success, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold)
            }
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
                    enabled = formValid && !googleBusy,
                ) { onAuth(create, email.trim(), password) }
            }
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).height(1.dp).background(c.border))
                Text("  or continue with  ", color = c.mutedInk, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold)
                Box(Modifier.weight(1f).height(1.dp).background(c.border))
            }
            Spacer(Modifier.height(20.dp))
            // Google sign-in via Credential Manager, exchanged with the
            // server at /api/auth/google. Needs BuildConfig.GOOGLE_CLIENT_ID
            // (OAuth web client ID, see README); without it the tap
            // explains the missing setup instead of faking success.
            // Full-width white Google button with the real multicolor
            // "G" logo (Google branding). No Apple button: Linkora has
            // no Apple auth and Kaiser asked for it to be removed.
            Box(
                Modifier.fillMaxWidth().height(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFDADCE0), RoundedCornerShape(16.dp))
                    .clickable(enabled = !googleBusy && !busy) {
                        signInWithGoogle()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (googleBusy) {
                    CircularProgressIndicator(
                        color = Color(0xFF4285F4),
                        modifier = Modifier.size(24.dp))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GoogleGLogo(Modifier.size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Continue with Google",
                            color = Color(0xFF1F1F1F),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.5.sp)
                    }
                }
            }
            if (googleError != null) {
                Spacer(Modifier.height(12.dp))
                Text(googleError!!, color = c.accent, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold)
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

    if (showForgot) {
        ForgotPasswordDialog(
            initialEmail = email,
            onForgotPassword = onForgotPassword,
            onResetPassword = onResetPassword,
            onDismiss = { showForgot = false },
            onDone = {
                showForgot = false
                create = false
                password = ""
                notice = "Password reset. Sign in with your new password."
            },
        )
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
    onOpenStorage: () -> Unit = {},
    onOpenInfo: (InfoPage) -> Unit = {},
    emailVerified: Boolean? = null,
    onRefreshMe: (suspend () -> MeInfo?)? = null,
    onResendVerification: (suspend ((String) -> Unit) -> Result<Boolean>)? = null,
    onVerifyEmail: (suspend (String) -> Result<Unit>)? = null,
    onChangePassword: (suspend (String, String) -> Result<Unit>)? = null,
    onDeleteAccount: (suspend (String) -> Result<Unit>)? = null,
    onAccountDeleted: () -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var verified by remember(email, emailVerified) {
        mutableStateOf(emailVerified)
    }
    var verifyMessage by remember { mutableStateOf<String?>(null) }
    var verifyToken by remember { mutableStateOf("") }
    var showVerify by remember { mutableStateOf(false) }
    var showChangePassword by remember { mutableStateOf(false) }
    var showDeleteAccount by remember { mutableStateOf(false) }
    var accountMessage by remember { mutableStateOf<String?>(null) }
    var resending by remember { mutableStateOf(false) }
    var showGuestSwitch by remember { mutableStateOf(false) }
    val profileContext = LocalContext.current
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(email) {
        cacheBytes = withContext(Dispatchers.IO) {
            fun dirSize(f: File?): Long = when {
                f == null || !f.exists() -> 0L
                f.isFile -> f.length()
                else -> f.listFiles()?.sumOf { dirSize(it) } ?: 0L
            }
            dirSize(profileContext.cacheDir) +
                dirSize(profileContext.externalCacheDir)
        }
    }

    // Older sessions may not know the verified flag yet: ask the server
    // before deciding whether to show the banner.
    LaunchedEffect(email) {
        if (email != null && verified == null && onRefreshMe != null) {
            runCatching { onRefreshMe() }.getOrNull()?.let {
                verified = it.emailVerified
            }
        }
    }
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
                    // Figma S04 promises sync on sign-in; there is
                    // none, so say what an account actually adds.
                    Text(
                        "Downloads stay on this phone. Sign in for " +
                            "device and login-activity management — " +
                            "history, saved presets, and link queues " +
                            "stay on this device either way.",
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
                            profileInitials(email), color = c.ink,
                            fontWeight = FontWeight.ExtraBold, fontSize = 20.sp,
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(profileDisplayName(email), color = c.ink,
                            fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(email, color = c.secondaryInk, fontSize = 13.5.sp)
                        Text("History & files stay on this phone",
                            color = c.secondaryInk, fontSize = 12.5.sp,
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
        if (email != null && verified == false) {
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                        .background(c.accentSoft)
                        .border(1.dp, c.accent.copy(alpha = 0.5f),
                            RoundedCornerShape(22.dp)).padding(18.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Email, null, tint = c.accent,
                            modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Verify your email", color = c.ink,
                            fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "We sent a verification code to $email. " +
                            "Verifying protects account recovery.",
                        color = c.secondaryInk, fontSize = 13.5.sp,
                    )
                    if (verifyMessage != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(verifyMessage!!, color = c.ink, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.weight(1f).height(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.accent)
                                .clickable(enabled = !resending &&
                                    onResendVerification != null) {
                                    resending = true; verifyMessage = null
                                    scope.launch {
                                        onResendVerification!! { devToken ->
                                            // Non-production server only.
                                            verifyToken = devToken
                                        }.onSuccess { nowVerified ->
                                            verified = nowVerified
                                            verifyMessage = if (nowVerified)
                                                "Your email is verified."
                                            else "Code sent. Check your email, " +
                                                "then tap Enter code."
                                        }.onFailure {
                                            verifyMessage = it.message
                                        }
                                        resending = false
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(if (resending) "Sending…" else "Resend code",
                                color = c.onAccent, fontWeight = FontWeight.Bold,
                                fontSize = 14.sp)
                        }
                        Box(
                            Modifier.weight(1f).height(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.surface)
                                .border(1.dp, c.border,
                                    RoundedCornerShape(14.dp))
                                .clickable(enabled = onVerifyEmail != null) {
                                    showVerify = true
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Enter code", color = c.ink,
                                fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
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
                if (email != null) {
                    MenuRow(Icons.Filled.History, "Download history",
                        "$savedCount videos & audio tracks") { onHistory() }
                    MenuRow(Icons.Filled.Storage, "Storage & cache",
                        when {
                            cacheBytes == null -> "Calculating temporary cache…"
                            cacheBytes == 0L -> "0 MB temporary cache"
                            else -> "${formatBytes(cacheBytes!!)} temporary cache"
                        }) { onOpenStorage() }
                    MenuRow(Icons.Filled.PersonOutline, "Switch to guest mode",
                        "Use Linkora without an account on this phone") {
                        showGuestSwitch = true
                    }
                } else {
                    MenuRow(Icons.Filled.Storage, "On-device storage",
                        "$savedCount files · " +
                            (if (storageBytes > 0) formatBytes(storageBytes)
                             else "0 MB") + " saved locally") { onOpenStorage() }
                    MenuRow(Icons.Filled.Language, "Supported platforms",
                        "YouTube, Instagram, Facebook, X, Reddit") {
                        onOpenInfo(InfoPage.ABOUT)
                    }
                }
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(vertical = 6.dp),
            ) {
                InfoPage.entries.forEach { page ->
                    MenuRow(infoPageIcon(page), page.title, page.subtitle) {
                        onOpenInfo(page)
                    }
                }
            }
        }
        if (email != null && loadActivity != null) {
            item {
                DevicesAndActivity(loadActivity, onRevokeSession)
            }
        }
        if (email != null &&
            (onChangePassword != null || onDeleteAccount != null)
        ) {
            item {
                if (accountMessage != null) {
                    Text(accountMessage!!, color = c.success, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                }
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                        .background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(22.dp))
                        .padding(vertical = 6.dp),
                ) {
                    if (onChangePassword != null) {
                        MenuRow(Icons.Filled.Lock, "Change password",
                            "Other devices will be logged out") {
                            showChangePassword = true
                        }
                    }
                    if (onDeleteAccount != null) {
                        MenuRow(Icons.Filled.Delete, "Delete account",
                            "Permanent · downloads on this phone stay") {
                            showDeleteAccount = true
                        }
                    }
                }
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

    if (showGuestSwitch) {
        AlertDialog(
            onDismissRequest = { showGuestSwitch = false },
            title = { Text("Switch to guest mode?") },
            text = {
                Text(
                    "You will be signed out on this phone. Downloads " +
                        "and history stay here, and you can sign in " +
                        "again any time.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showGuestSwitch = false
                    onSignOut()
                }) { Text("Switch to guest") }
            },
            dismissButton = {
                TextButton(onClick = { showGuestSwitch = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    if (showVerify && onVerifyEmail != null) {
        VerifyEmailDialog(
            initialToken = verifyToken,
            onVerifyEmail = onVerifyEmail,
            onDismiss = { showVerify = false },
            onDone = {
                showVerify = false
                verified = true
                verifyMessage = null
                accountMessage = "Email verified. Thank you!"
            },
        )
    }
    if (showChangePassword && onChangePassword != null) {
        ChangePasswordDialog(
            onChangePassword = onChangePassword,
            onDismiss = { showChangePassword = false },
            onDone = {
                showChangePassword = false
                accountMessage =
                    "Password changed. Other devices were logged out."
            },
        )
    }
    if (showDeleteAccount && onDeleteAccount != null) {
        DeleteAccountDialog(
            onDeleteAccount = onDeleteAccount,
            onDismiss = { showDeleteAccount = false },
            onDeleted = {
                showDeleteAccount = false
                onAccountDeleted()
            },
        )
    }
}

/** "sheikh.mahim@x" -> "Sheikh Mahim"; falls back to the raw local part. */
private fun profileDisplayName(email: String): String {
    val local = email.substringBefore("@")
    val words = local.split('.', '_', '-').filter { it.isNotBlank() }
    if (words.isEmpty()) return local
    return words.joinToString(" ") { w ->
        w.replaceFirstChar { it.uppercase() }
    }
}

/** Avatar initials: first letters of the first two name words. */
private fun profileInitials(email: String): String {
    val words = email.substringBefore("@")
        .split('.', '_', '-').filter { it.isNotBlank() }
    return when {
        words.size >= 2 -> (words[0].take(1) + words[1].take(1)).uppercase()
        words.size == 1 -> words[0].take(2).uppercase()
        else -> "?"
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
    onOpenStorage: () -> Unit = {},
    onOpenInfo: (InfoPage) -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    var showFolderPath by remember { mutableStateOf(false) }
    var clipboard by remember { mutableStateOf(prefs.clipboardDetect) }
    var notify by remember { mutableStateOf(prefs.notifyComplete) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var queueAlerts by remember { mutableStateOf(prefs.queueAlerts) }
    var quality by remember { mutableStateOf(prefs.defaultQuality) }
    var audio by remember { mutableStateOf(prefs.defaultAudio) }
    var server by remember { mutableStateOf(prefs.serverUrl) }

    LazyColumn(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                        .background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(14.dp))
                        .clickable { onBack() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.ink,
                        modifier = Modifier.size(22.dp))
                }
                Text("Settings", color = c.ink, fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center))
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
                CycleRow("Download folder", "On-device save path",
                    "/Downloads/Linkora") { showFolderPath = true }
                MenuRow(Icons.Filled.Storage, "Storage & cache",
                    "Downloads size, clear cache or history") { onOpenStorage() }
            }
        }
        item {
            Text("Appearance", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp))
                    .padding(16.dp),
            ) {
            Text("App theme", color = c.ink, fontWeight = FontWeight.SemiBold,
                fontSize = 15.5.sp)
            Spacer(Modifier.height(12.dp))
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
                SwitchRow("Background queue alerts",
                    "Show progress bar in system shade", queueAlerts) {
                    queueAlerts = it; prefs.queueAlerts = it
                }
                SwitchRow("Wi-Fi only downloads", "Pause large files on cellular data", wifiOnly) {
                    wifiOnly = it; prefs.wifiOnly = it
                }
            }
        }
        item {
            Text("About & legal", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(vertical = 6.dp),
            ) {
                InfoPage.entries.forEach { page ->
                    MenuRow(infoPageIcon(page), page.title, page.subtitle) {
                        onOpenInfo(page)
                    }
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
                placeholder = { Text("https://api.linkora.example (empty = on-device mode)") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Linkora v${BuildConfig.VERSION_NAME} · Studio Edition · " +
                    "History and files stay on this phone.",
                color = c.mutedInk, fontSize = 12.5.sp,
            )
            Spacer(Modifier.height(28.dp))
        }
    }

    if (showFolderPath) {
        AlertDialog(
            onDismissRequest = { showFolderPath = false },
            title = { Text("Download folder") },
            text = {
                Column {
                    Text(
                        downloadFolderPath(context),
                        color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Downloads are saved in Linkora's private app folder " +
                            "on this phone and listed in the Library, where " +
                            "you can play or share them. Uninstalling Linkora " +
                            "removes this folder and its files.",
                        color = c.secondaryInk, fontSize = 13.5.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showFolderPath = false }) { Text("Done") }
            },
        )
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
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = c.success,
                checkedBorderColor = c.success,
            ),
        )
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
        Text(value, color = c.secondaryInk, fontWeight = FontWeight.Bold, fontSize = 13.sp, fontFamily = MonoFont)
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

@Composable
private fun PasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var show by remember { mutableStateOf(false) }
    Text(label, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = value, onValueChange = onValueChange, singleLine = true,
        placeholder = { Text("••••••••••") },
        visualTransformation = if (show) VisualTransformation.None
                               else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            Icon(
                if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                contentDescription = "Show password", tint = c.secondaryInk,
                modifier = Modifier.clickable { show = !show },
            )
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    )
}

/**
 * Forgot-password flow: email → generic "code sent if an account
 * exists" → reset code + new password → back to sign in. The server
 * never confirms whether the email has an account, and neither do we.
 * A dev token (non-production server only) prefills the code field so
 * the flow can be tested before SMTP is configured.
 */
@Composable
private fun ForgotPasswordDialog(
    initialEmail: String,
    onForgotPassword: suspend (String) -> Result<app.linkora.net.ForgotResult>,
    onResetPassword: suspend (String, String) -> Result<Unit>,
    onDismiss: () -> Unit,
    onDone: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var email by remember { mutableStateOf(initialEmail) }
    var sentMessage by remember { mutableStateOf<String?>(null) }
    var devToken by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val sent = sentMessage != null
    val canSubmit = if (!sent) {
        email.contains("@")
    } else {
        token.isNotBlank() && newPassword.length >= 10 &&
            newPassword == confirmPassword
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Reset your password") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!sent) {
                    Text(
                        "Enter your account email. If an account exists, " +
                            "we'll email you a reset code.",
                        color = c.secondaryInk, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("Email", color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = email, onValueChange = { email = it },
                        singleLine = true,
                        placeholder = { Text("you@example.com") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                } else {
                    Text(sentMessage!!, color = c.secondaryInk, fontSize = 14.sp)
                    if (devToken != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Dev server: code prefilled (in production it " +
                                "arrives by email only).",
                            color = c.mutedInk, fontSize = 12.5.sp,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("Reset code", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = token, onValueChange = { token = it },
                        singleLine = true,
                        placeholder = { Text("Paste the code from your email") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    PasswordField("New password (at least 10 characters)",
                        newPassword) { newPassword = it }
                    Spacer(Modifier.height(14.dp))
                    PasswordField("Confirm new password", confirmPassword) {
                        confirmPassword = it
                    }
                    if (confirmPassword.isNotEmpty() &&
                        newPassword != confirmPassword
                    ) {
                        Spacer(Modifier.height(8.dp))
                        Text("Passwords don't match yet.", color = c.accent,
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (error != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(error!!, color = c.accent, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                if (busy) {
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(color = c.accent,
                        modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit && !busy,
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        if (!sent) {
                            onForgotPassword(email.trim())
                                .onSuccess { result ->
                                    sentMessage = result.message
                                    devToken = result.devToken
                                    result.devToken?.let { token = it }
                                }
                                .onFailure { error = it.message }
                        } else {
                            onResetPassword(token.trim(), newPassword)
                                .onSuccess { onDone() }
                                .onFailure { error = it.message }
                        }
                        busy = false
                    }
                },
            ) { Text(if (sent) "Reset password" else "Send reset code") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun ChangePasswordDialog(
    onChangePassword: suspend (String, String) -> Result<Unit>,
    onDismiss: () -> Unit,
    onDone: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val canSubmit = current.isNotEmpty() && newPassword.length >= 10 &&
        newPassword == confirmPassword && newPassword != current

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Change password") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Other signed-in devices will be logged out. " +
                        "This phone stays signed in.",
                    color = c.secondaryInk, fontSize = 14.sp,
                )
                Spacer(Modifier.height(16.dp))
                PasswordField("Current password", current) { current = it }
                Spacer(Modifier.height(14.dp))
                PasswordField("New password (at least 10 characters)",
                    newPassword) { newPassword = it }
                Spacer(Modifier.height(14.dp))
                PasswordField("Confirm new password", confirmPassword) {
                    confirmPassword = it
                }
                if (confirmPassword.isNotEmpty() &&
                    newPassword != confirmPassword
                ) {
                    Spacer(Modifier.height(8.dp))
                    Text("Passwords don't match yet.", color = c.accent,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                if (error != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(error!!, color = c.accent, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                if (busy) {
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(color = c.accent,
                        modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit && !busy,
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        onChangePassword(current, newPassword)
                            .onSuccess { onDone() }
                            .onFailure { error = it.message }
                        busy = false
                    }
                },
            ) { Text("Change password") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun DeleteAccountDialog(
    onDeleteAccount: suspend (String) -> Result<Unit>,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Delete your account?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "This permanently deletes your Linkora account and " +
                        "signs out every device. It cannot be undone.\n\n" +
                        "Downloads and history on this phone are not " +
                        "deleted — they stay in your Library and keep " +
                        "working as guest.",
                    color = c.secondaryInk, fontSize = 14.sp,
                )
                Spacer(Modifier.height(16.dp))
                PasswordField("Enter your password to confirm", password) {
                    password = it
                }
                if (error != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(error!!, color = c.accent, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                if (busy) {
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(color = c.accent,
                        modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = password.isNotEmpty() && !busy,
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        onDeleteAccount(password)
                            .onSuccess { onDeleted() }
                            .onFailure { error = it.message }
                        busy = false
                    }
                },
            ) { Text("Delete account", color = c.accent) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun VerifyEmailDialog(
    initialToken: String,
    onVerifyEmail: suspend (String) -> Result<Unit>,
    onDismiss: () -> Unit,
    onDone: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var token by remember(initialToken) { mutableStateOf(initialToken) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Verify your email") },
        text = {
            Column {
                Text(
                    "Paste the verification code from your email.",
                    color = c.secondaryInk, fontSize = 14.sp,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = token, onValueChange = { token = it },
                    singleLine = true,
                    placeholder = { Text("Verification code") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                )
                if (error != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(error!!, color = c.accent, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                if (busy) {
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(color = c.accent,
                        modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = token.isNotBlank() && !busy,
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        onVerifyEmail(token.trim())
                            .onSuccess { onDone() }
                            .onFailure { error = it.message }
                        busy = false
                    }
                },
            ) { Text("Verify") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}
