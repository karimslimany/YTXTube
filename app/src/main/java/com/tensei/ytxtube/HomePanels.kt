package com.tensei.ytxtube

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "+" button: paste a YouTube link and play it. */
@Composable
fun OpenLinkDialog(onDismiss: () -> Unit, onOpen: (VideoItem, Boolean) -> Unit) {
    var text by remember { mutableStateOf("") }
    val target = remember(text) { parseYouTubeLink(text.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("open_link", "Open a link")) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                isError = text.isNotBlank() && target == null,
                placeholder = { Text("https://youtu.be/…") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = target != null,
                onClick = {
                    val found = target ?: return@TextButton
                    val id = found.videoId
                    onDismiss()
                    onOpen(
                        VideoItem(
                            id = id, title = "", channel = "", channelUrl = null,
                            thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                            avatar = null, durationSec = 0L, views = 0L, uploaded = null,
                        ),
                        found.isShort,
                    )
                },
            ) { Text(I18n.t("open", "Open")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(I18n.t("cancel", "Cancel")) } },
    )
}

/** Bell button: the alerts switch and the newest uploads from subscriptions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsSheet(feed: FeedState, onDismiss: () -> Unit, onOpen: (VideoItem) -> Unit) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { feed.refreshIfStale(10 * 60 * 1000L) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(I18n.t("new_video_alerts", "New video alerts"), fontWeight = FontWeight.Bold)
                Switch(
                    checked = NewVideoAlerts.enabled,
                    onCheckedChange = { NewVideoAlerts.setEnabled(context.applicationContext, it) },
                )
            }
            if (!Account.signedIn) {
                Text(
                    I18n.t("alerts_need_sign_in", "Sign in to receive alerts."),
                    color = c.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            val latest = feed.videos.distinctBy { it.id }.take(20)
            if (latest.isEmpty()) {
                Text(
                    feed.error ?: if (feed.loading) I18n.t("loading", "Loading…")
                    else I18n.t("no_new_uploads", "No new uploads from your subscriptions."),
                    color = c.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            } else {
                LazyColumn {
                    items(latest, key = { it.id }) { video ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    onOpen(video)
                                }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                        ) {
                            Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(video.channel, color = c.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
