package com.example.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.ui.theme.AppIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.TelegramChannelConfig
import com.example.ui.theme.MidnightSurface
import com.example.ui.theme.MidnightSurfaceElevated
import com.example.ui.theme.TelegramDeep
import com.example.ui.theme.TelegramSky

fun openTelegramChannel(
    context: Context,
    config: TelegramChannelConfig,
    onOpened: (String) -> Unit = {}
): Boolean {
    val httpsUrl = config.normalizedJoinUrl()
    if (httpsUrl.isBlank()) return false

    val tgUri = config.telegramAppUri()
    val launchedApp = if (!tgUri.isNullOrBlank()) {
        try {
            val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse(tgUri)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(appIntent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    } else {
        false
    }

    if (!launchedApp) {
        try {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(httpsUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
        } catch (_: Exception) {
            return false
        }
    }

    onOpened(httpsUrl)
    return true
}

@Composable
fun TopTelegramChannelBar(
    config: TelegramChannelConfig,
    hasJoined: Boolean,
    onChannelOpened: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val joinUrl = config.normalizedJoinUrl()
    if (joinUrl.isBlank()) return

    val barShape = RoundedCornerShape(14.dp)
    Surface(
        color = Color.Transparent,
        shape = barShape,
        modifier = modifier
            .fillMaxWidth()
            .clip(barShape)
            .background(
                Brush.horizontalGradient(
                    listOf(
                        TelegramDeep.copy(alpha = 0.24f),
                        MidnightSurfaceElevated,
                        MidnightSurface
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    listOf(
                        TelegramSky.copy(alpha = 0.65f),
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
                    )
                ),
                shape = barShape
            )
            .clickable {
                openTelegramChannel(context, config) { openedUrl ->
                    onChannelOpened(openedUrl)
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(TelegramSky, TelegramDeep))),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.Send,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = config.channelTitle.ifBlank { "AutoTask Official Channel" },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = joinUrl.removePrefix("https://"),
                    style = MaterialTheme.typography.labelSmall,
                    color = TelegramSky,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Button(
                onClick = {
                    openTelegramChannel(context, config) { openedUrl ->
                        onChannelOpened(openedUrl)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (hasJoined) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        TelegramDeep
                    },
                    contentColor = if (hasJoined) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        Color.White
                    }
                ),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .testTag("runner_telegram_button")
            ) {
                Icon(
                    imageVector = if (hasJoined) {
                        AppIcons.CheckCircle
                    } else {
                        AppIcons.OpenInNew
                    },
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (hasJoined) "Channel" else "Join",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}
