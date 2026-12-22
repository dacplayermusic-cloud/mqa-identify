package com.mqaidentify.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.text.font.FontWeight
import com.mqaidentify.app.domain.model.MqaType
import com.mqaidentify.app.ui.theme.MqaStandardBadge
import com.mqaidentify.app.ui.theme.MqaStudioBadge
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.DpSize
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.ScanPhase
import com.mqaidentify.app.domain.model.ScanProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "MQA Identify",
        icon = BitmapPainter(useResource("window.png", ::loadImageBitmap)),
        state = rememberWindowState(size = DpSize(980.dp, 720.dp))
    ) {
        MqaIdentifyTheme {
            Surface(Modifier.fillMaxSize()) { App() }
        }
    }
}

private fun chooseFolder(): File? {
    System.setProperty("apple.awt.fileDialogForDirectories", "true")
    val dialog = FileDialog(null as Frame?, "Musikordner wählen", FileDialog.LOAD)
    dialog.isVisible = true
    System.setProperty("apple.awt.fileDialogForDirectories", "false")
    val dir = dialog.directory ?: return null
    val name = dialog.file ?: return null
    return File(dir, name)
}

internal fun chooseSaveFile(defaultName: String): File? {
    val dialog = FileDialog(null as Frame?, "Trefferliste speichern", FileDialog.SAVE)
    dialog.file = defaultName
    dialog.isVisible = true
    val dir = dialog.directory ?: return null
    val name = dialog.file ?: return null
    return File(dir, name)
}

private fun exportCsv(target: File, items: List<MqaScanResult>) {
    fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    val lines = mutableListOf("Datei;Ordner;Pfad;Typ;Format;Erkennung;Größe (Bytes)")
    items.forEach {
        lines += listOf(
            q(it.fileName), q(it.folderPath), q(it.uriString), q(it.mqaType.displayName),
            q(it.audioInfo.formatSummary()), q(it.detectionMethod.displayName), it.sizeBytes.toString()
        ).joinToString(";")
    }
    target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
}

@Composable
private fun App() {
    val scope = rememberCoroutineScope()
    val analyzer = remember { DesktopMqaAnalyzer() }
    val results = remember { mutableStateListOf<MqaScanResult>() }
    val selected = remember { mutableStateListOf<String>() }
    var folder by remember { mutableStateOf<File?>(null) }
    var progress by remember { mutableStateOf(ScanProgress()) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scanning = scanJob?.isActive == true

    fun startScan(root: File) {
        scanJob = scope.launch {
            results.clear(); selected.clear()
            progress = ScanProgress(phase = ScanPhase.DISCOVERING)
            try {
                val files = withContext(Dispatchers.IO) { listFlacFiles(root) }
                progress = ScanProgress(phase = ScanPhase.SCANNING, totalFlacCount = files.size)
                var scanned = 0
                for (f in files) {
                    ensureActive()
                    val r = withContext(Dispatchers.IO) { runCatching { analyzer.analyze(f, root) }.getOrNull() }
                    scanned++
                    if (r != null) results.add(r)
                    progress = progress.copy(
                        scannedFlacCount = scanned,
                        mqaFoundCount = results.size,
                        currentFileName = f.name
                    )
                }
                progress = progress.copy(phase = ScanPhase.COMPLETED)
            } catch (e: CancellationException) {
                progress = progress.copy(phase = ScanPhase.CANCELLED)
                throw e
            } catch (e: Throwable) {
                progress = progress.copy(phase = ScanPhase.ERROR, errorMessage = e.message)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("MQA Identify", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)

        var tab by remember { mutableStateOf(0) }
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("MQA-Scan") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Echtheitsprüfung") })
        }
        if (tab == 1) {
            AuthenticityPanel(folder, onChooseFolder = { chooseFolder()?.let { folder = it } }, modifier = Modifier.weight(1f))
            return@Column
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { chooseFolder()?.let { folder = it } }, enabled = !scanning) { Text("Ordner wählen") }
            if (scanning) {
                OutlinedButton(onClick = { scanJob?.cancel() }) { Text("Abbrechen") }
            } else {
                Button(onClick = { folder?.let(::startScan) }, enabled = folder != null) { Text("Scan starten") }
            }
            Text(folder?.absolutePath ?: "Kein Ordner gewählt", style = MaterialTheme.typography.bodyMedium)
        }

        if (progress.phase != ScanPhase.IDLE) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        when (progress.phase) {
                            ScanPhase.DISCOVERING -> "Suche FLAC-Dateien …"
                            ScanPhase.SCANNING -> "${progress.scannedFlacCount} / ${progress.totalFlacCount} gescannt · ${progress.mqaFoundCount} MQA · ${progress.currentFileName}"
                            ScanPhase.COMPLETED -> "Fertig: ${progress.scannedFlacCount} FLACs gescannt, ${progress.mqaFoundCount} MQA gefunden"
                            ScanPhase.CANCELLED -> "Abgebrochen (${progress.scannedFlacCount} / ${progress.totalFlacCount})"
                            ScanPhase.ERROR -> "Fehler: ${progress.errorMessage}"
                            else -> ""
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    if (selected.size == results.size) selected.clear()
                    else { selected.clear(); selected.addAll(results.map { it.uriString }) }
                },
                enabled = results.isNotEmpty()
            ) { Text("Alle auswählen") }
            OutlinedButton(onClick = { confirmDelete = true }, enabled = selected.isNotEmpty()) {
                Text("In Papierkorb (${selected.size})")
            }
            OutlinedButton(
                onClick = {
                    chooseSaveFile("mqa-treffer.csv")?.let { target ->
                        runCatching { exportCsv(target, results.toList()) }
                            .onSuccess { message = "Exportiert: ${target.absolutePath}" }
                            .onFailure { e -> message = "Export fehlgeschlagen: ${e.message}" }
                    }
                },
                enabled = results.isNotEmpty()
            ) { Text("Export CSV") }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(results, key = { it.uriString }) { r ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = r.uriString in selected,
                            onCheckedChange = { if (it) selected.add(r.uriString) else selected.remove(r.uriString) }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(r.fileName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                "${r.audioInfo.formatSummary()} · ${r.detectionMethod.displayName} · ${r.folderPath}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            r.mqaType.displayName,
                            color = androidx.compose.ui.graphics.Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (r.mqaType == MqaType.MQA_STUDIO) MqaStudioBadge else MqaStandardBadge)
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("In den Papierkorb legen?") },
            text = { Text("${selected.size} Datei(en) werden in den Papierkorb verschoben.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val desktop = Desktop.getDesktop()
                    var ok = 0
                    selected.toList().forEach { path ->
                        if (desktop.moveToTrash(File(path))) {
                            ok++
                            results.removeAll { it.uriString == path }
                            selected.remove(path)
                        }
                    }
                    message = "$ok Datei(en) in den Papierkorb verschoben."
                }) { Text("Verschieben") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }

    message?.let {
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
            text = { Text(it) }
        )
    }
}
