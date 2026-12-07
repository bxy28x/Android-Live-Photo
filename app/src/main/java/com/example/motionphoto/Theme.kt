package com.example.motionphoto

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Bg = Color(0xFF0A0A0F)
val Surface1 = Color(0xFF15151C)
val Surface2 = Color(0xFF1E1E28)
val Accent = Color(0xFFFFD60A)
val Rec = Color(0xFFFF3B30)
val TextHi = Color(0xFFF5F5F7)
val TextLo = Color(0xFF9A9AA8)

@Composable
fun MotionCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color.Black,
            background = Bg,
            onBackground = TextHi,
            surface = Surface1,
            onSurface = TextHi,
            secondaryContainer = Color(0xFF3A3318),
            onSecondaryContainer = Accent
        ),
        content = content
    )
}

fun openGallery(ctx: Context, uri: Uri?, isVideo: Boolean) {
    try {
        val i = if (uri != null) {
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, if (isVideo) "video/*" else "image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        }
        ctx.startActivity(i)
    } catch (e: Exception) {
        Toast.makeText(ctx, "Galeri açılamadı", Toast.LENGTH_SHORT).show()
    }
}
