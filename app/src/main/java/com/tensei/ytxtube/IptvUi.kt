package com.tensei.ytxtube

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun IptvScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlay: (channels: List<VideoItem>, index: Int) -> Unit,
) {
    Box(Modifier.fillMaxSize()) { Text("IPTV") }
}
