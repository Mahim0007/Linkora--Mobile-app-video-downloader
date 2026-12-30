package app.linkora.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import kotlin.math.abs

/**
 * Unique cartoon avatar, generated on-device from a seed (the account
 * email). Deterministic: the same seed always draws the same avatar,
 * on any phone, with no server or image download. The seed picks the
 * background gradient, skin tone, face shape, hair style + colour,
 * eyes, mouth, blush/freckles and an accessory, so 100 accounts get
 * 100 visibly different avatars (millions of combinations).
 *
 * A null/blank seed draws the generic guest avatar.
 */
@Composable
fun UserAvatar(seed: String?, modifier: Modifier = Modifier) {
    val spec = remember(seed) { AvatarSpec.fromSeed(seed) }
    Canvas(modifier) { drawAvatar(spec) }
}

private class AvatarSpec(
    val bgTop: Color, val bgBottom: Color, val deco: Color,
    val skin: Color, val hair: Color, val shirt: Color,
    val faceShape: Int, val hairStyle: Int, val eyes: Int,
    val mouth: Int, val accessory: Int,
    val blush: Boolean, val freckles: Boolean, val guest: Boolean,
) {
    companion object {
        private val backgrounds = listOf(
            0xFFFF9A8B to 0xFFFF6A88, 0xFFA18CD1 to 0xFFFBC2EB,
            0xFF84FAB0 to 0xFF8FD3F4, 0xFFFCCB90 to 0xFFD57EEB,
            0xFF667EEA to 0xFF764BA2, 0xFFFFD194 to 0xFFD1913C,
            0xFF89F7FE to 0xFF66A6FF, 0xFFF6D365 to 0xFFFDA085,
            0xFF43E97B to 0xFF38F9D7, 0xFFFA709A to 0xFFFEE140,
            0xFF30CFD0 to 0xFF330867, 0xFFFFB199 to 0xFFFF0844,
            0xFFBFF098 to 0xFF6FD6FF, 0xFFE0C3FC to 0xFF8EC5FC,
        )
        private val skins = listOf(
            0xFFFFDFC4, 0xFFF1C27D, 0xFFE0AC69, 0xFFC68642,
            0xFF8D5524, 0xFFFFDBAC, 0xFFF5C99B, 0xFFA9744F,
        )
        private val hairs = listOf(
            0xFF2B2118, 0xFF4A2F1B, 0xFF7A4A21, 0xFFB07D48,
            0xFFE8C07D, 0xFFC0392B, 0xFFF04438, 0xFF7D3C98,
            0xFF2471A3, 0xFF148F77, 0xFFE84393, 0xFF5D6D7E,
            0xFFF2F3F4, 0xFF1B1B2F,
        )
        private val shirts = listOf(
            0xFFF04438, 0xFF2471A3, 0xFF148F77, 0xFFF39C12,
            0xFF7D3C98, 0xFFE84393, 0xFF2E4053, 0xFF16A085,
            0xFFD35400, 0xFF6C3483, 0xFF1A5276, 0xFFB7950B,
        )

        fun fromSeed(seed: String?): AvatarSpec {
            val clean = seed?.trim()?.lowercase().orEmpty()
            if (clean.isEmpty()) {
                // Generic guest: calm graphite + red, no accessory.
                return AvatarSpec(
                    bgTop = Color(0xFF3A3A42), bgBottom = Color(0xFF17171A),
                    deco = Color(0xFFF04438), skin = Color(0xFFF1C27D),
                    hair = Color(0xFF2B2118), shirt = Color(0xFFF04438),
                    faceShape = 0, hairStyle = 0, eyes = 0, mouth = 0,
                    accessory = 0, blush = false, freckles = false,
                    guest = true,
                )
            }
            // FNV-1a hash + xorshift PRNG: stable across devices and
            // app versions (String.hashCode is stable too, but FNV
            // spreads short emails better).
            var h = -3750763034362895579L // FNV offset basis
            for (ch in clean) {
                h = h xor ch.code.toLong()
                h *= 1099511628211L // FNV prime
            }
            var state = if (h == 0L) 0x2545F4914F6CDD1DL else h
            fun next(bound: Int): Int {
                state = state xor (state shl 13)
                state = state xor (state ushr 7)
                state = state xor (state shl 17)
                return abs((state % bound).toInt())
            }
            val bg = backgrounds[next(backgrounds.size)]
            return AvatarSpec(
                bgTop = Color(bg.first), bgBottom = Color(bg.second),
                deco = Color.White.copy(alpha = 0.35f),
                skin = Color(skins[next(skins.size)]),
                hair = Color(hairs[next(hairs.size)]),
                shirt = Color(shirts[next(shirts.size)]),
                faceShape = next(3),
                hairStyle = next(8),
                eyes = next(4),
                mouth = next(5),
                accessory = next(8),
                blush = next(2) == 0,
                freckles = next(3) == 0,
                guest = false,
            )
        }
    }
}

private fun DrawScope.drawAvatar(s: AvatarSpec) {
    val u = size.minDimension / 100f
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    val circle = Path().apply {
        addOval(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
    }
    clipPath(circle) {
        // Background gradient + soft decorative bubbles.
        drawRect(Brush.linearGradient(listOf(s.bgTop, s.bgBottom)))
        drawCircle(s.deco, 16f * u, o(84f, 16f))
        drawCircle(s.deco.copy(alpha = 0.18f), 10f * u, o(12f, 30f))
        drawCircle(s.deco.copy(alpha = 0.22f), 6f * u, o(88f, 62f))
        drawCircle(s.deco.copy(alpha = 0.15f), 8f * u, o(16f, 82f))

        val faceW = when (s.faceShape) { 0 -> 56f; 1 -> 50f; else -> 58f }
        val faceH = when (s.faceShape) { 0 -> 58f; 1 -> 64f; else -> 54f }
        val faceTop = 24f
        val cx = 50f

        // Long hair behind the face.
        if (s.hairStyle == 2) {
            drawRoundRect(
                s.hair, topLeft = o(cx - faceW / 2 - 7f, 16f),
                size = Size((faceW + 14f) * u, 68f * u),
                cornerRadius = CornerRadius(24f * u, 24f * u),
            )
        }
        // Ponytail behind the shoulder.
        if (s.hairStyle == 7) {
            drawOval(
                s.hair, topLeft = o(cx + faceW / 2 - 4f, 30f),
                size = Size(16f * u, 42f * u),
            )
        }

        // Shirt / shoulders.
        drawOval(s.shirt, topLeft = o(14f, 82f), size = Size(72f * u, 40f * u))
        drawOval(
            Color.White.copy(alpha = 0.25f),
            topLeft = o(40f, 84f), size = Size(20f * u, 10f * u),
        )
        // Neck.
        drawRoundRect(
            s.skin, topLeft = o(44f, 72f), size = Size(12f * u, 14f * u),
            cornerRadius = CornerRadius(5f * u, 5f * u),
        )
        drawRect(
            Color.Black.copy(alpha = 0.08f),
            topLeft = o(44f, 72f), size = Size(12f * u, 6f * u),
        )

        // Ears.
        drawCircle(s.skin, 6f * u, o(cx - faceW / 2, faceTop + faceH * 0.55f))
        drawCircle(s.skin, 6f * u, o(cx + faceW / 2, faceTop + faceH * 0.55f))

        // Face.
        drawOval(
            s.skin, topLeft = o(cx - faceW / 2, faceTop),
            size = Size(faceW * u, faceH * u),
        )

        val eyeY = faceTop + faceH * 0.48f
        val eyeDx = faceW * 0.21f
        val ink = Color(0xFF26221F)

        // Freckles + blush.
        if (s.freckles) {
            val f = Color(0xFFB07D48).copy(alpha = 0.7f)
            listOf(-13f, -9f, -5f, 5f, 9f, 13f).forEachIndexed { i, dx ->
                drawCircle(f, 1.1f * u, o(cx + dx, eyeY + 9f + (i % 2) * 2f))
            }
        }
        if (s.blush) {
            val b = Color(0xFFFF8FA3).copy(alpha = 0.55f)
            drawOval(b, topLeft = o(cx - faceW * 0.42f, eyeY + 7f),
                size = Size(11f * u, 6f * u))
            drawOval(b, topLeft = o(cx + faceW * 0.42f - 11f, eyeY + 7f),
                size = Size(11f * u, 6f * u))
        }

        // Brows.
        val browY = eyeY - 8f
        drawLine(ink, o(cx - eyeDx - 5f, browY), o(cx - eyeDx + 5f, browY - 1f),
            strokeWidth = 2.2f * u, cap = StrokeCap.Round)
        drawLine(ink, o(cx + eyeDx - 5f, browY - 1f), o(cx + eyeDx + 5f, browY),
            strokeWidth = 2.2f * u, cap = StrokeCap.Round)

        // Eyes.
        fun eye(ex: Float, wink: Boolean, happy: Boolean) {
            when {
                happy -> drawArc(
                    ink, startAngle = 200f, sweepAngle = 140f, useCenter = false,
                    topLeft = o(ex - 5f, eyeY - 4f), size = Size(10f * u, 8f * u),
                    style = Stroke(2.4f * u, cap = StrokeCap.Round),
                )
                wink -> drawLine(
                    ink, o(ex - 5f, eyeY), o(ex + 5f, eyeY),
                    strokeWidth = 2.6f * u, cap = StrokeCap.Round,
                )
                else -> {
                    drawOval(Color.White, topLeft = o(ex - 5.5f, eyeY - 6f),
                        size = Size(11f * u, 12f * u))
                    drawCircle(ink, 3.4f * u, o(ex, eyeY))
                    drawCircle(Color.White, 1.3f * u, o(ex + 1.2f, eyeY - 1.4f))
                }
            }
        }
        when (s.eyes) {
            0 -> { eye(cx - eyeDx, false, false); eye(cx + eyeDx, false, false) }
            1 -> { eye(cx - eyeDx, false, true); eye(cx + eyeDx, false, true) }
            2 -> { eye(cx - eyeDx, false, false); eye(cx + eyeDx, true, false) }
            else -> { eye(cx - eyeDx, true, true); eye(cx + eyeDx, false, false) }
        }

        // Nose.
        drawArc(
            Color.Black.copy(alpha = 0.25f), startAngle = 20f, sweepAngle = 110f,
            useCenter = false, topLeft = o(cx - 3f, eyeY + 5f),
            size = Size(6f * u, 7f * u),
            style = Stroke(1.8f * u, cap = StrokeCap.Round),
        )

        // Mouth.
        val mouthY = faceTop + faceH * 0.74f
        when (s.mouth) {
            0 -> drawArc( // smile
                ink, 25f, 130f, false, topLeft = o(cx - 9f, mouthY - 8f),
                size = Size(18f * u, 14f * u),
                style = Stroke(2.8f * u, cap = StrokeCap.Round),
            )
            1 -> { // grin with teeth
                drawArc(
                    Color(0xFF8E3B2F), 10f, 160f, true,
                    topLeft = o(cx - 10f, mouthY - 9f),
                    size = Size(20f * u, 16f * u),
                )
                drawRect(Color.White, topLeft = o(cx - 8f, mouthY - 1f),
                    size = Size(16f * u, 4f * u))
            }
            2 -> { // open laugh + tongue
                drawOval(Color(0xFF8E3B2F), topLeft = o(cx - 8f, mouthY - 4f),
                    size = Size(16f * u, 13f * u))
                drawOval(Color(0xFFFF8FA3), topLeft = o(cx - 5f, mouthY + 3f),
                    size = Size(10f * u, 6f * u))
            }
            3 -> drawArc( // smirk
                ink, 40f, 90f, false, topLeft = o(cx - 4f, mouthY - 8f),
                size = Size(16f * u, 13f * u),
                style = Stroke(2.8f * u, cap = StrokeCap.Round),
            )
            else -> { // cat mouth
                drawArc(ink, 30f, 120f, false, topLeft = o(cx - 9f, mouthY - 7f),
                    size = Size(9f * u, 10f * u),
                    style = Stroke(2.4f * u, cap = StrokeCap.Round))
                drawArc(ink, 30f, 120f, false, topLeft = o(cx, mouthY - 7f),
                    size = Size(9f * u, 10f * u),
                    style = Stroke(2.4f * u, cap = StrokeCap.Round))
            }
        }

        // Hair on top of the face.
        drawHair(s, cx, faceW, faceTop, u)

        // Accessory last, over hair.
        drawAccessory(s, cx, eyeDx, eyeY, faceW, faceTop, u)
    }
}

private fun DrawScope.drawHair(
    s: AvatarSpec, cx: Float, faceW: Float, faceTop: Float, u: Float,
) {
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    when (s.hairStyle) {
        0 -> { // neat cap of hair
            drawArc(s.hair, 180f, 180f, true,
                topLeft = o(cx - faceW / 2 - 2f, faceTop - 8f),
                size = Size((faceW + 4f) * u, 34f * u))
            drawOval(s.hair, topLeft = o(cx - faceW / 2 - 2f, faceTop - 2f),
                size = Size((faceW + 4f) * u, 12f * u))
        }
        1 -> { // spiky
            val p = Path()
            val baseY = faceTop + 6f
            p.moveTo((cx - faceW / 2) * u, baseY * u)
            val spikes = 6
            for (i in 0 until spikes) {
                val x0 = cx - faceW / 2 + faceW * i / spikes
                val x1 = cx - faceW / 2 + faceW * (i + 0.5f) / spikes
                val x2 = cx - faceW / 2 + faceW * (i + 1) / spikes
                p.lineTo(x1 * u, (faceTop - 14f - (i % 2) * 4f) * u)
                p.lineTo(x2 * u, baseY * u)
                if (i == 0) p.lineTo(x0 * u, baseY * u)
            }
            p.close()
            drawPath(p, s.hair)
        }
        2 -> { // long: fringe over the back panel
            drawArc(s.hair, 180f, 180f, true,
                topLeft = o(cx - faceW / 2 - 3f, faceTop - 9f),
                size = Size((faceW + 6f) * u, 36f * u))
        }
        3 -> { // curly afro: ring of circles
            val r = faceW * 0.52f
            for (i in 0..10) {
                val angle = Math.PI * (1.0 - i / 10.0)
                val x = cx + (r * kotlin.math.cos(angle)).toFloat()
                val y = faceTop + 8f - (r * 0.72f * kotlin.math.sin(angle)).toFloat()
                drawCircle(s.hair, 9.5f * u, o(x, y))
            }
            drawCircle(s.hair, 10f * u, o(cx, faceTop - 6f))
        }
        4 -> { // bun
            drawCircle(s.hair, 11f * u, o(cx, faceTop - 12f))
            drawArc(s.hair, 180f, 180f, true,
                topLeft = o(cx - faceW / 2 - 2f, faceTop - 8f),
                size = Size((faceW + 4f) * u, 32f * u))
        }
        5 -> { // mohawk
            drawRoundRect(
                s.hair, topLeft = o(cx - 8f, faceTop - 20f),
                size = Size(16f * u, 34f * u),
                cornerRadius = CornerRadius(8f * u, 8f * u),
            )
        }
        6 -> { // side sweep
            val p = Path().apply {
                moveTo((cx - faceW / 2 - 2f) * u, (faceTop + 14f) * u)
                quadraticBezierTo(
                    (cx - faceW / 2) * u, (faceTop - 16f) * u,
                    cx * u, (faceTop - 13f) * u,
                )
                quadraticBezierTo(
                    (cx + faceW / 2 + 4f) * u, (faceTop - 10f) * u,
                    (cx + faceW / 2 + 2f) * u, (faceTop + 2f) * u,
                )
                quadraticBezierTo(
                    cx * u, (faceTop - 4f) * u,
                    (cx - faceW / 2 - 2f) * u, (faceTop + 14f) * u,
                )
                close()
            }
            drawPath(p, s.hair)
        }
        else -> { // ponytail top
            drawArc(s.hair, 180f, 180f, true,
                topLeft = o(cx - faceW / 2 - 2f, faceTop - 8f),
                size = Size((faceW + 4f) * u, 32f * u))
            drawCircle(Color(0xFFF04438), 4f * u,
                o(cx + faceW / 2 - 2f, faceTop + 2f))
        }
    }
}

private fun DrawScope.drawAccessory(
    s: AvatarSpec, cx: Float, eyeDx: Float, eyeY: Float,
    faceW: Float, faceTop: Float, u: Float,
) {
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    val ink = Color(0xFF26221F)
    when (s.accessory) {
        0 -> Unit // none
        1, 2 -> { // glasses: round / square
            val frame = if (s.accessory == 1) Color(0xFF2E4053)
                        else Color(0xFFF04438)
            listOf(cx - eyeDx, cx + eyeDx).forEach { ex ->
                if (s.accessory == 1) {
                    drawCircle(frame, 10f * u, o(ex, eyeY),
                        style = Stroke(2.6f * u))
                } else {
                    drawRoundRect(
                        frame, topLeft = o(ex - 10f, eyeY - 8f),
                        size = Size(20f * u, 16f * u),
                        cornerRadius = CornerRadius(4f * u, 4f * u),
                        style = Stroke(2.6f * u),
                    )
                }
            }
            drawLine(frame, o(cx - eyeDx + 10f, eyeY - 2f),
                o(cx + eyeDx - 10f, eyeY - 2f), strokeWidth = 2.6f * u)
        }
        3 -> { // sunglasses
            listOf(cx - eyeDx, cx + eyeDx).forEach { ex ->
                drawRoundRect(
                    ink, topLeft = o(ex - 11f, eyeY - 7f),
                    size = Size(22f * u, 15f * u),
                    cornerRadius = CornerRadius(6f * u, 6f * u),
                )
                drawLine(Color.White.copy(alpha = 0.5f),
                    o(ex - 6f, eyeY + 4f), o(ex + 1f, eyeY - 4f),
                    strokeWidth = 2.4f * u, cap = StrokeCap.Round)
            }
            drawLine(ink, o(cx - eyeDx + 11f, eyeY - 3f),
                o(cx + eyeDx - 11f, eyeY - 3f), strokeWidth = 3f * u)
        }
        4 -> { // headphones
            drawArc(
                s.shirt, 180f, 180f, false,
                topLeft = o(cx - faceW / 2 - 8f, faceTop - 14f),
                size = Size((faceW + 16f) * u, 58f * u),
                style = Stroke(6f * u, cap = StrokeCap.Round),
            )
            listOf(cx - faceW / 2 - 6f, cx + faceW / 2 + 6f).forEach { ex ->
                drawRoundRect(
                    s.shirt, topLeft = o(ex - 6f, eyeY - 4f),
                    size = Size(12f * u, 22f * u),
                    cornerRadius = CornerRadius(6f * u, 6f * u),
                )
                drawRoundRect(
                    Color.White.copy(alpha = 0.35f),
                    topLeft = o(ex - 3f, eyeY), size = Size(6f * u, 14f * u),
                    cornerRadius = CornerRadius(3f * u, 3f * u),
                )
            }
        }
        5 -> { // cap
            drawArc(
                s.shirt, 180f, 180f, true,
                topLeft = o(cx - faceW / 2 - 4f, faceTop - 16f),
                size = Size((faceW + 8f) * u, 38f * u),
            )
            drawOval(
                s.shirt, topLeft = o(cx - faceW / 2 - 10f, faceTop + 1f),
                size = Size((faceW + 20f) * u, 9f * u),
            )
            drawCircle(Color.White, 3.5f * u, o(cx, faceTop - 14f))
        }
        6 -> { // earrings
            val gold = Color(0xFFF7DC6F)
            listOf(cx - faceW / 2, cx + faceW / 2).forEach { ex ->
                drawCircle(gold, 3.4f * u, o(ex, eyeY + 13f),
                    style = Stroke(2.2f * u))
            }
        }
        else -> { // star hair clip
            val star = Path()
            val sx = cx + faceW * 0.34f
            val sy = faceTop + 2f
            for (i in 0 until 10) {
                val r = if (i % 2 == 0) 7f else 3f
                val a = Math.PI / 2 + i * Math.PI / 5
                val x = sx + (r * kotlin.math.cos(a)).toFloat()
                val y = sy - (r * kotlin.math.sin(a)).toFloat()
                if (i == 0) star.moveTo(x * u, y * u)
                else star.lineTo(x * u, y * u)
            }
            star.close()
            drawPath(star, Color(0xFFF7DC6F))
        }
    }
}
