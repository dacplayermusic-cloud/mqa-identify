package com.mqaidentify.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mqaidentify.app.R
import com.mqaidentify.app.domain.authenticity.AuthenticityVerdict
import com.mqaidentify.app.ui.state.AuthenticityItem
import com.mqaidentify.app.ui.state.AuthenticityViewModel

private fun verdictColor(v: AuthenticityVerdict): Color = when (v) {
    AuthenticityVerdict.GENUINE -> Color(0xFF2E9E6B)
    AuthenticityVerdict.SUSPICIOUS -> Color(0xFFE0A030)
    AuthenticityVerdict.FAKE -> Color(0xFFD9534F)
    AuthenticityVerdict.UNKNOWN -> Color(0xFF8A94A0)
}

@Composable
private fun verdictLabel(v: AuthenticityVerdict): String = stringResource(
    when (v) {
        AuthenticityVerdict.GENUINE -> R.string.auth_verdict_genuine
        AuthenticityVerdict.SUSPICIOUS -> R.string.auth_verdict_suspicious
        AuthenticityVerdict.FAKE -> R.string.auth_verdict_fake
        AuthenticityVerdict.UNKNOWN -> R.string.auth_verdict_unknown
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthenticityScreen(
    viewModel: AuthenticityViewModel,
    folderUri: Uri?,
    folderLabel: String?,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.auth_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.auth_back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = folderLabel ?: stringResource(R.string.auth_no_folder),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.running) {
                    Button(onClick = { viewModel.stop() }) { Text(stringResource(R.string.auth_stop)) }
                } else {
                    Button(onClick = { folderUri?.let { viewModel.start(it) } }, enabled = folderUri != null) {
                        Text(stringResource(R.string.auth_start))
                    }
                }
                if (state.total > 0) {
                    Text("${state.done} / ${state.total}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (state.running) {
                LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    state.currentFileName,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (state.items.isNotEmpty()) {
                Text(
                    stringResource(
                        R.string.auth_summary,
                        state.items.size,
                        state.count(AuthenticityVerdict.GENUINE),
                        state.count(AuthenticityVerdict.SUSPICIOUS),
                        state.count(AuthenticityVerdict.FAKE)
                    ),
                    style = MaterialTheme.typography.titleSmall
                )
            } else if (!state.running) {
                Text(
                    stringResource(R.string.auth_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(state.items, key = { it.uriString }) { AuthenticityRow(it) }
            }
        }
    }
}

@Composable
private fun AuthenticityRow(item: AuthenticityItem) {
    val r = item.result
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.padding(top = 4.dp).size(14.dp).clip(CircleShape).background(verdictColor(r.verdict))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    item.folderPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    verdictLabel(r.verdict) + (r.cutoffHz?.let { "  ·  %.1f kHz".format(it / 1000.0) } ?: ""),
                    style = MaterialTheme.typography.labelLarge,
                    color = verdictColor(r.verdict),
                    fontWeight = FontWeight.SemiBold
                )
                r.reasons.forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
