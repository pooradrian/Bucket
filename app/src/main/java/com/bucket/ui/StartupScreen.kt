package com.bucket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.Startup
import com.bucket.ui.theme.Bucket

@Composable
fun StartupScreen(state: Startup) {
    val c = Bucket.colors
    Box(Modifier.fillMaxSize().background(c.bgPrimary).safeDrawingPadding().padding(32.dp), contentAlignment = Alignment.Center) {
        when (state) {
            is Startup.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Bucket couldn't open your data", color = c.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(state.message, color = c.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
                Text(
                    "Nothing was changed. Your 1.x data is still on the device; reinstalling Bucket 1.x will read it.",
                    color = c.textMuted,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
            else -> CircularProgressIndicator(color = c.textMuted, strokeWidth = 2.dp)
        }
    }
}
