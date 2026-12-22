package com.mqaidentify.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mqaidentify.app.data.decoder.JFlacAuthenticityDecoder
import com.mqaidentify.app.domain.authenticity.AuthenticityResult
import com.mqaidentify.app.domain.authenticity.AuthenticityVerdict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class AuthItem(val file: File, val relPath: String, val result: AuthenticityResult)

private fun verdictColor(v: AuthenticityVerdict): Color = when (v) {
    AuthenticityVerdict.GENUINE -> Color(0xFF2E9E6B)
    AuthenticityVerdict.SUSPICIOUS -> Color(0xFFE0A030)
    AuthenticityVerdict.FAKE -> Color(0xFFD9534F)
    AuthenticityVerdict.UNKNOWN -> Color(0xFF8A94A0)
}

private fun severity(v: AuthenticityVerdict) = when (v) {
    AuthenticityVerdict.FAKE -> 0
    AuthenticityVerdict.SUSPICIOUS -> 1
    AuthenticityVerdict.UNKNOWN -> 2
    AuthenticityVerdict.GENUINE -> 3
}

private fun exportAuthCsv(target: File, items: List<AuthItem>) {
    fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    val lines = mutableListOf("Datei;Ordner;Urteil;Grenzfrequenz (Hz);Abfall (dB);Effektive Bits;Begründung")
    items.forEach {
        lines += listOf(
            q(it.file.name), q(it.relPath), q(it.result.verdict.displayName),
            (it.result.cutoffHz ?: "").toString(), (it.result.cliffDb ?: "").toString(),
            it.result.effectiveBits.toString(), q(it.result.reasons.joinToString(" | "))
        ).joinToString(";")
    }
    target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
}

@Composable
fun AuthenticityPanel(folder: File?, onChooseFolder: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val decoder = remember { JFlacAuthenticityDecoder() }
    val items = remember { mutableStateListOf<AuthItem>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf(0) }
    var current by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val running = job?.isActive == true

    fun start(root: File) {
        job = scope.launch {
            items.clear(); done = 0; total = 0
            try {
                val files = withContext(Dispatchers.IO) { listFlacFiles(root) }
                total = files.size
                for (f in files) {
                    ensureActive()
                    current = f.name
                    val result = withContext(Dispatchers.IO) {
                        runCatching { f.inputStream().use { decoder.analyze(it) } }.getOrNull()
                    } ?: AuthenticityResult(
                        AuthenticityVerdict.UNKNOWN, null, null, 0,
                        listOf("Datei nicht lesbar oder Format nicht unterstützt (nur 16/24 Bit)")
                    )
                    items.add(AuthItem(f, f.parentFile?.relativeTo(root)?.path ?: "", result))
                    done++
                }
                val sorted = items.sortedWith(compareBy({ severity(it.result.verdict) }, { it.relPath }, { it.file.name }))
                items.clear(); items.addAll(sorted)
                current = ""
            } catch (e: CancellationException) {
                current = ""
                throw e
            }
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onChooseFolder, enabled = !running) { Text("Ordner wählen") }
            if (running) {
                OutlinedButton(onClick = { job?.cancel() }) { Text("Abbrechen") }
            } else {
                Button(onClick = { folder?.let(::start) }, enabled = folder != null) { Text("Echtheit prüfen") }
            }
            OutlinedButton(
                onClick = {
                    chooseSaveFile("echtheit.csv")?.let { target ->
                        runCatching { exportAuthCsv(target, items.toList()) }
                            .onSuccess { message = "Exportiert: ${target.absolutePath}" }
                            .onFailure { e -> message = "Export fehlgeschlagen: ${e.message}" }
                    }
                },
                enabled = items.isNotEmpty() && !running
            ) { Text("Export CSV") }
            Text(folder?.absolutePath ?: "Kein Ordner gewählt", style = MaterialTheme.typography.bodyMedium)
        }

        if (total > 0) {
            LinearProgressIndicator(progress = { if (total > 0) done.toFloat() / total else 0f }, modifier = Modifier.fillMaxWidth())
            val g = items.count { it.result.verdict == AuthenticityVerdict.GENUINE }
            val s = items.count { it.result.verdict == AuthenticityVerdict.SUSPICIOUS }
            val f = items.count { it.result.verdict == AuthenticityVerdict.FAKE }
            Text("$done / $total geprüft · $g echt · $s verdächtig · $f unecht  $current", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(
                "Erkennt unechte Lossless-Dateien: MP3/AAC-Transcodes (harter Tiefpass bei 16–20 kHz), hochgerechnetes Hi-Res und aufgeblähte 24 Bit. Eine Heuristik, kein Beweis.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(items, key = { it.file.absolutePath }) { item ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.padding(top = 4.dp).size(14.dp).clip(CircleShape).background(verdictColor(item.result.verdict)))
                        Column(Modifier.weight(1f)) {
                            Text(item.file.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(item.relPath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                item.result.verdict.displayName + (item.result.cutoffHz?.let { "  ·  %.1f kHz".format(it / 1000.0) } ?: ""),
                                color = verdictColor(item.result.verdict), fontWeight = FontWeight.SemiBold
                            )
                            item.result.reasons.forEach {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    message?.let {
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
            text = { Text(it) }
        )
    }
}
