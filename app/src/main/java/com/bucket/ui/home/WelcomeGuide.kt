package com.bucket.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.ui.theme.Bucket

@Composable
fun WelcomeGuide() {
    val c = Bucket.colors
    Column(
        Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 32.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Welcome to Bucket!",
                    color = c.textPrimary,
                    fontSize = (Bucket.settings.fontSizeHeader + 6).sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                Text(
                    "Bucket is a completely free, open source app made for roleplay with LLMs. All of your data is " +
                        "stored locally on your phone, and you have full control over it!\n\n" +
                        "You'll need to bring your own API key (BYOK) to use any provider. We don't provide LLMs " +
                        "ourselves and are not responsible for what third-party providers do with your data.",
                    color = c.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 64.dp).padding(horizontal = 8.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(80.dp)) {
            Arrow("Themes,\nproviders & more", Modifier.align(Alignment.BottomStart).offset(x = (-30).dp))
            Arrow("Switch views.\nDouble tap Chat\nto close", Modifier.align(Alignment.BottomCenter))
            Arrow("Create a\nnew character", Modifier.align(Alignment.BottomEnd).offset(x = 30.dp))
        }
    }
}

@Composable
private fun Arrow(label: String, modifier: Modifier) {
    // May be taller than the 80dp row (absolutely positioned in 1.x).
    Column(modifier.wrapContentHeight(unbounded = true, align = Alignment.Bottom), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Bucket.colors.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
        Text("↓", color = Bucket.colors.accent, fontSize = 28.sp, modifier = Modifier.padding(top = 4.dp))
    }
}
