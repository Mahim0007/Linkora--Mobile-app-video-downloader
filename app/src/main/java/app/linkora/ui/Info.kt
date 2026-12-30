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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.BuildConfig
import app.linkora.theme.LocalLinkoraColors

/** Static info pages: Privacy Policy, Terms, About, Help / FAQ. */
enum class InfoPage(val title: String, val subtitle: String) {
    PRIVACY("Privacy Policy", "What stays on your phone, what the server sees"),
    TERMS("Terms of Use", "The rules for using Linkora"),
    ABOUT("About Linkora", "Version, platforms and contact"),
    HELP("Help & FAQ", "How downloading, guest mode and storage work"),
}

fun infoPageIcon(page: InfoPage): ImageVector = when (page) {
    InfoPage.PRIVACY -> Icons.Filled.Lock
    InfoPage.TERMS -> Icons.Filled.Description
    InfoPage.ABOUT -> Icons.Filled.Info
    InfoPage.HELP -> Icons.Filled.Help
}

// Placeholder until a real support mailbox exists — replace before release.
private const val CONTACT_EMAIL = "support@linkora.example"

@Composable
fun InfoScreen(
    page: InfoPage,
    onBack: () -> Unit,
    onOpenPage: (InfoPage) -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    val sections = when (page) {
        InfoPage.PRIVACY -> privacySections()
        InfoPage.TERMS -> termsSections()
        InfoPage.ABOUT -> aboutSections()
        InfoPage.HELP -> helpSections()
    }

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
                Column {
                    Text(page.title, color = c.ink, fontSize = 21.sp,
                        fontWeight = FontWeight.Bold)
                    Text(page.subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        if (page == InfoPage.ABOUT) {
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                        .background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(24.dp))
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LogoMark(72)
                    Spacer(Modifier.height(14.dp))
                    Text("Linkora", color = c.ink, fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Version ${BuildConfig.VERSION_NAME} · Studio Edition",
                        color = c.secondaryInk, fontSize = 13.5.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Save video & audio from YouTube, Instagram, Facebook, " +
                            "X and Reddit — built to stay fast and small on " +
                            "low-end phones.",
                        color = c.secondaryInk, fontSize = 14.sp,
                    )
                }
            }
        }
        items(sections) { (heading, body) ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(20.dp))
                    .padding(18.dp),
            ) {
                Text(heading, color = c.ink, fontWeight = FontWeight.Bold,
                    fontSize = 15.5.sp)
                Spacer(Modifier.height(6.dp))
                Text(body, color = c.secondaryInk, fontSize = 14.sp, lineHeight = 21.sp)
            }
        }
        item {
            Text("More", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                    .background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp))
                    .padding(vertical = 6.dp),
            ) {
                InfoPage.entries.filter { it != page }.forEach { other ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenPage(other) }
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(infoPageIcon(other), null, tint = c.secondaryInk,
                            modifier = Modifier.size(23.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(other.title, color = c.ink,
                                fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
                            Text(other.subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
                        }
                        Icon(Icons.Filled.ChevronRight, null, tint = c.mutedInk)
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

private fun privacySections(): List<Pair<String, String>> = listOf(
    "The short version" to
        "Your downloads, history, favorites and settings live on this phone. " +
            "An account is optional. When you download, the link you paste is " +
            "sent to the Linkora server so it can fetch the file for you — " +
            "that is the only way the download can work. Linkora has no ads " +
            "and no third-party analytics or trackers in the app.",
    "What stays on your phone" to
        "Downloaded video and audio files, your download history and " +
            "favorites, app settings (theme, quality, Wi-Fi-only, clipboard " +
            "detection), and thumbnail cache are stored only on this device. " +
            "History is not synced to other devices. If you uninstall the " +
            "app, these files and history are removed with it. You can clear " +
            "cache, history or all downloads any time in Profile → " +
            "Storage & cache.",
    "Clipboard detection" to
        "When Linkora opens, it checks your clipboard on the phone for a " +
            "supported link so it can show a preview. The clipboard is read " +
            "locally; nothing is sent anywhere unless you choose to resolve " +
            "or download that link. You can turn this off in Settings → " +
            "Clipboard auto-detect.",
    "What the server sees when you download" to
        "To process a download, the app sends the link and the format you " +
            "chose to the Linkora server, together with a random device ID " +
            "generated by the app. Like any internet service, the server " +
            "also sees your IP address and basic request information. This " +
            "is used to fetch and deliver your file, keep the queue fair, " +
            "and prevent abuse (rate limits). Downloaded files are delivered " +
            "to your phone; they are not kept as your personal library on " +
            "the server.",
    "Accounts and login records" to
        "If you create an account, the server stores your email address " +
            "and a securely hashed password (never the password itself). " +
            "For account security, the server records login activity: the " +
            "time, IP address, device name (for example your phone model) " +
            "and whether sign-in succeeded or failed, plus your currently " +
            "signed-in devices/sessions. You can see this activity yourself " +
            "in Profile → Devices & login activity and sign out other " +
            "devices there. The service administrator can also view login " +
            "records (including IP address and device) to investigate abuse " +
            "and keep accounts safe. Session tokens on your phone are " +
            "encrypted with the Android Keystore.",
    "Guest mode" to
        "You can download without an account. In guest mode there is no " +
            "email or password, but downloads still go through the server, " +
            "so the server still sees the link, your IP address and the " +
            "app's random device ID for that request, as described above.",
    "What we do not do" to
        "We do not sell your data. We do not show ads in the app. We do " +
            "not upload your photo library, contacts, or files already on " +
            "your phone. Your on-device history is not sent to the server.",
    "Your choices" to
        "Use guest mode if you do not want an account. Turn off clipboard " +
            "detection in Settings. Clear cache, history or downloads in " +
            "Storage & cache. Sign out other devices from your Profile. To " +
            "ask about your account data or request its deletion, contact " +
            "us at $CONTACT_EMAIL.",
    "Children and age" to
        "Linkora does not add its own age gate, but the rules of the " +
            "platforms you download from (YouTube, Instagram, Facebook, X, " +
            "Reddit) and the laws of your country still apply to you. " +
            "Parents and guardians should supervise younger users.",
    "Changes and contact" to
        "If this policy changes in an important way, the updated version " +
            "will appear here in the app. Questions about privacy: " +
            "$CONTACT_EMAIL (placeholder address — to be replaced before " +
            "public release).",
)

private fun termsSections(): List<Pair<String, String>> = listOf(
    "Using Linkora" to
        "Linkora is a tool that saves video or audio from a link you " +
            "provide, for your personal use. By using the app you agree to " +
            "these terms. If you do not agree, please do not use Linkora.",
    "Your responsibility for content" to
        "Only download content you own, created yourself, have permission " +
            "to save, or that is otherwise lawful for you to download. You " +
            "are responsible for what you download and how you use it. " +
            "Linkora does not host or own the content behind the links you " +
            "paste, and downloading something does not give you copyright " +
            "or other rights in it. Do not re-upload, sell, or redistribute " +
            "other people's work without their permission.",
    "Platform rules still apply" to
        "YouTube, Instagram, Facebook, X and Reddit each have their own " +
            "terms of service. Using Linkora does not change those rules, " +
            "and you are responsible for following them, including any age " +
            "restrictions on those platforms. Linkora has no app-level age " +
            "gate, but that does not remove platform or legal age rules.",
    "What is not allowed" to
        "Do not use Linkora to access private, paid, DRM-protected or " +
            "otherwise restricted content you are not entitled to; to " +
            "infringe copyright; to harass or harm others; to break the " +
            "law; or to abuse the service (for example flooding the queue, " +
            "automated mass downloading, or trying to bypass rate limits " +
            "or security). We may limit, suspend or block accounts or " +
            "devices that abuse the service.",
    "Accounts" to
        "An account is optional; guest downloading is available. If you " +
            "create an account, keep your password safe — you are " +
            "responsible for activity under your account. Login activity " +
            "(time, IP address, device) is recorded for security and is " +
            "visible to you in your Profile and to the administrator, as " +
            "explained in the Privacy Policy.",
    "Availability" to
        "Linkora is provided \"as is\". Downloads depend on the Linkora " +
            "server and on third-party platforms, which can change or block " +
            "requests at any time, so some links may fail and the service " +
            "may be unavailable, limited or changed without notice. Private, " +
            "deleted, region-locked or login-walled content may not download.",
    "Your files" to
        "Downloaded files and history are stored on your phone and are " +
            "your responsibility to back up. Uninstalling the app removes " +
            "them. We are not liable for lost files, data charges from your " +
            "mobile carrier, or storage used on your device — use Wi-Fi-only " +
            "mode in Settings if data cost is a concern.",
    "Contact" to
        "Questions about these terms: $CONTACT_EMAIL (placeholder " +
            "address — to be replaced before public release).",
)

private fun aboutSections(): List<Pair<String, String>> = listOf(
    "What Linkora does" to
        "Paste or share a link from YouTube, Instagram, Facebook, X or " +
            "Reddit, choose a video quality or MP3 audio, and save it to " +
            "your phone for offline playback. Copy a link and open the app " +
            "and Linkora shows a preview automatically (you can turn this " +
            "off in Settings).",
    "Built for low-end phones" to
        "Linkora is designed to stay small and smooth on phones with as " +
            "little as 2 GB of RAM: downloads stream to disk instead of " +
            "loading into memory, the queue runs one or two transfers at a " +
            "time, and history lives in a small on-device database. Queue " +
            "20–30 downloads and the app keeps working.",
    "Guest or account — your choice" to
        "No account is required to download. An optional account adds " +
            "device and login-activity management. Either way, your " +
            "history and files stay on this phone; they are not synced " +
            "across devices.",
    "Updates" to
        "Linkora checks for a newer version when it opens and can update " +
            "in place — your history and downloaded files are kept.",
    "Contact" to
        "Feedback and support: $CONTACT_EMAIL (placeholder address — to " +
            "be replaced before public release).",
)

private fun helpSections(): List<Pair<String, String>> = listOf(
    "How do I download something?" to
        "Copy a link from YouTube, Instagram, Facebook, X or Reddit, then " +
            "open Linkora — a preview appears automatically. Or paste the " +
            "link on the Grab tab, or share it to Linkora from the other " +
            "app. Choose a quality (or MP3 for audio only) and tap " +
            "download. Progress shows in your Library and in a notification.",
    "Do I need an account?" to
        "No. Guest mode can download everything. An account is optional " +
            "and mainly lets you see signed-in devices and login activity " +
            "and sign out other devices. Your history and files stay on " +
            "this phone either way — they are not synced across devices.",
    "Where are my files?" to
        "In the Library tab, and on disk in Linkora's app folder (the " +
            "exact path is shown in Settings → Download folder). Files " +
            "play offline inside Linkora, and you can share them from the " +
            "file options. Uninstalling the app removes its folder, so " +
            "share or copy anything you want to keep elsewhere.",
    "How do I save only the audio (MP3)?" to
        "After pasting a link, choose an audio option such as MP3 320k " +
            "instead of a video quality. You can also set your preferred " +
            "audio format in Settings → Default audio format.",
    "Can I queue many downloads?" to
        "Yes — queue as many as you like. Linkora downloads one or two " +
            "at a time (one on low-RAM phones) so the app stays smooth, " +
            "and the rest wait in line. You can pause, resume or cancel " +
            "from the Library, and unfinished downloads resume when you " +
            "reopen the app.",
    "Why did a download fail?" to
        "Common reasons: the video is private, deleted, age-restricted, " +
            "region-locked or behind a login; the link is wrong; your " +
            "connection dropped; the server is busy; or your phone ran out " +
            "of storage. Check the link opens in its own app, free some " +
            "space (Profile → Storage & cache), then tap retry in the " +
            "Library.",
    "How do I stop clipboard popups?" to
        "Turn off Settings → Clipboard auto-detect. You can still paste " +
            "links manually or share them to Linkora.",
    "How do I save mobile data?" to
        "Turn on Settings → Wi-Fi only downloads, and choose smaller " +
            "qualities (360p/720p or MP3) when you are on cellular data. " +
            "Your default quality can be set in Settings.",
    "How do favorites, sorting and multi-select work?" to
        "Tap the heart on a saved file (or use its options menu) to mark " +
            "a favorite, then use the Favorites filter. Sort by newest, " +
            "oldest, size or name above the list. Long-press a file — or " +
            "tap Select — to pick several files and delete them together.",
    "How do I free up space?" to
        "Profile → Storage & cache shows how much your downloads and " +
            "cache use. Clearing cache is always safe. Clearing history " +
            "removes the list entries but keeps the files; deleting all " +
            "downloads removes the files too.",
    "Still stuck?" to
        "Contact us at $CONTACT_EMAIL (placeholder address — to be " +
            "replaced before public release) and tell us the platform, " +
            "what the link was for, and any error message you saw.",
)
