package com.bucket.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.BuildConfig
import com.bucket.ui.theme.Bucket

@Composable
fun SplashScreen(progress: Float, label: String) {
    val c = Bucket.colors
    val animatedProgress by animateFloatAsState(progress, tween(300), label = "splashProgress")
    Box(
        Modifier.fillMaxSize().background(c.bgPrimary).safeDrawingPadding(),
    ) {
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            Section("Developer", listOf("Poor Adrian"))
            Section("Special Thanks to", listOf("Asphodel", "Sabalan"))
        }
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(label, color = c.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { animatedProgress },
                Modifier.width(160.dp).height(3.dp),
                color = c.accent,
                trackColor = c.borderPrimary,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "v${BuildConfig.VERSION_NAME}",
                color = c.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun Section(label: String, names: List<String>) {
    val c = Bucket.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = c.textMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        names.forEach {
            Text(it, color = c.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
