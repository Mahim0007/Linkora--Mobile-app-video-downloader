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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.Platform
import app.linkora.theme.LocalLinkoraColors

/**
 * First-launch guide (shown once, skippable): paste a link, choose quality
 * or MP3, find everything offline in the library. Pure Compose mock visuals
 * built from the existing tokens — no images, no new dependencies, so it
 * costs almost nothing on low-RAM phones.
 */
@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    val c = LocalLinkoraColors.current
    var page by remember { mutableStateOf(0) }
    val last = 2

    Column(
        Modifier.fillMaxSize().background(c.canvas)
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Wordmark()
            Spacer(Modifier.weight(1f))
            if (page < last) {
                Text(
                    "Skip", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .clickable { onFinish() }.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            // Top (not Center) so tall content never clips on small screens.
            verticalArrangement = Arrangement.Top,
        ) {
            Spacer(Modifier.height(24.dp))
            when (page) {
                0 -> PasteLinkVisual()
                1 -> ChooseFormatVisual()
                else -> OfflineLibraryVisual()
            }
            Spacer(Modifier.height(34.dp))
            Text(
                when (page) {
                    0 -> "Paste any link"
                    1 -> "Choose quality — or just the audio"
                    else -> "Your library, offline"
                },
                color = c.ink, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                when (page) {
                    0 -> "Copy a link from YouTube, Instagram, Facebook, X or Reddit " +
                        "and open Linkora — it spots the link and shows a preview " +
                        "right away. You can also paste or share a link manually. " +
                        "No account needed."
                    1 -> "Pick Full HD, 720p or a smaller size to save data — or grab " +
                        "only the sound as MP3. Queue as many as you like; Linkora " +
                        "downloads them one or two at a time so your phone never chokes."
                    else -> "Every video and song you save lives in your Library on " +
                        "this phone, with history and favorites. Play them offline " +
                        "any time — no internet, no account, nothing leaves your device."
                },
                color = c.secondaryInk, fontSize = 15.sp, lineHeight = 22.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(last + 1) { i ->
                Box(
                    Modifier.height(8.dp)
                        .width(if (i == page) 28.dp else 8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (i == page) c.accent else c.subtle)
                        .clickable { page = i },
                )
                if (i < last) Spacer(Modifier.width(8.dp))
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (page > 0) {
                Box(
                    Modifier.height(56.dp).clip(RoundedCornerShape(16.dp))
                        .border(1.5.dp, c.border, RoundedCornerShape(16.dp))
                        .clickable { page-- }
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Back", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                }
            }
            Box(
                Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.accent)
                    .clickable { if (page < last) page++ else onFinish() },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (page < last) "Next" else "Start downloading",
                        color = c.onAccent, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward, null,
                        tint = c.onAccent, modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun VisualCard(content: @Composable () -> Unit) {
    val c = LocalLinkoraColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(28.dp)).padding(22.dp),
    ) { content() }
}

@Composable
private fun VisualIcon(icon: ImageVector) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(c.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = c.accent, modifier = Modifier.size(32.dp))
    }
}

@Composable
private fun PasteLinkVisual() {
    val c = LocalLinkoraColors.current
    VisualCard {
        VisualIcon(Icons.Filled.ContentPaste)
        Spacer(Modifier.height(20.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Link, null, tint = c.accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                "youtube.com/watch?v=…", color = c.secondaryInk, fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.CheckCircle, null, tint = c.success,
                modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Platform.supported.take(3).forEach { PlatformBadge(it, compact = true) }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Platform.supported.drop(3).forEach { PlatformBadge(it, compact = true) }
            Text(
                "5 platforms", color = c.mutedInk, fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun ChooseFormatVisual() {
    val c = LocalLinkoraColors.current
    VisualCard {
        VisualIcon(Icons.Filled.Tune)
        Spacer(Modifier.height(20.dp))
        FormatMockRow(Icons.Filled.PlayArrow, "Full HD · 1080p MP4", "Best quality", true)
        Spacer(Modifier.height(10.dp))
        FormatMockRow(Icons.Filled.PlayArrow, "HD · 720p MP4", "Smaller file", false)
        Spacer(Modifier.height(10.dp))
        FormatMockRow(Icons.Filled.MusicNote, "MP3 · 320 kbps", "Audio only", false)
    }
}

@Composable
private fun FormatMockRow(icon: ImageVector, title: String, subtitle: String, selected: Boolean) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (selected) c.accentSoft else c.raised)
            .then(
                if (selected) Modifier.border(1.dp, c.accent, RoundedCornerShape(16.dp))
                else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (selected) c.accent else c.secondaryInk,
            modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
        if (selected) {
            Icon(Icons.Filled.CheckCircle, null, tint = c.accent,
                modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun OfflineLibraryVisual() {
    val c = LocalLinkoraColors.current
    VisualCard {
        VisualIcon(Icons.Filled.LibraryMusic)
        Spacer(Modifier.height(20.dp))
        LibraryMockRow(Icons.Filled.PlayArrow, "Saved video", "YouTube · 1080p", favorite = true)
        Spacer(Modifier.height(10.dp))
        LibraryMockRow(Icons.Filled.MusicNote, "Saved song", "MP3 · 320 kbps", favorite = false)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.History, null, tint = c.secondaryInk,
                modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "History & favorites stay on this phone",
                color = c.secondaryInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LibraryMockRow(
    icon: ImageVector, title: String, subtitle: String, favorite: Boolean,
) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(c.surface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = c.accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
        if (favorite) {
            Icon(Icons.Filled.Favorite, null, tint = c.accent,
                modifier = Modifier.size(20.dp))
        }
    }
}
