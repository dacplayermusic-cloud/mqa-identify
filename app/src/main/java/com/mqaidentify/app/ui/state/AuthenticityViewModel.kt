package com.mqaidentify.app.ui.state

import android.app.Application
import android.net.Uri
import android.graphics.Color
import androidx.core.content.FileProvider
import com.mqaidentify.app.R
import com.mqaidentify.app.data.storage.AuthenticityReport
import com.mqaidentify.app.data.storage.AuthenticityReportRow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mqaidentify.app.data.decoder.JFlacAuthenticityDecoder
import com.mqaidentify.app.data.storage.AuthenticityCache
import com.mqaidentify.app.data.storage.CachedAuthenticity
import com.mqaidentify.app.data.storage.SafFlacScanner
import com.mqaidentify.app.domain.authenticity.AuthenticityResult
import com.mqaidentify.app.domain.authenticity.AuthenticityVerdict
import com.mqaidentify.app.service.ScanService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.os.SystemClock
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

data class AuthenticityItem(
    val uriString: String,
    val fileName: String,
    val folderPath: String,
    val result: AuthenticityResult
)

data class AuthenticityUiState(
    val running: Boolean = false,
    val total: Int = 0,
    val done: Int = 0,
    val currentFileName: String = "",
    val items: List<AuthenticityItem> = emptyList(),
    val finished: Boolean = false
) {
    val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    fun count(verdict: AuthenticityVerdict) = items.count { it.result.verdict == verdict }
}

/** Echtheitsprüfung (Lossy-Transcode, Hochrechnung, Bit-Aufblähung) – getrennt vom MQA-Scan. */
class AuthenticityViewModel(application: Application) : AndroidViewModel(application) {

    private val scanner = SafFlacScanner()
    private val decoder = JFlacAuthenticityDecoder()
    private val cache = AuthenticityCache(application)

    private val _state = MutableStateFlow(AuthenticityUiState())
    val state: StateFlow<AuthenticityUiState> = _state.asStateFlow()

    private val _shareRequests = MutableSharedFlow<Uri?>()
    /** Uri des fertigen PDFs zum Teilen; null, wenn das Erzeugen fehlgeschlagen ist. */
    val shareRequests: SharedFlow<Uri?> = _shareRequests.asSharedFlow()

    private var job: Job? = null
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(folderUri: Uri) {
        if (_state.value.running) return
        ScanService.start(getApplication())
        job = viewModelScope.launch {
            try {
                _state.value = AuthenticityUiState(running = true)
                val ctx = getApplication<Application>()
                val files = withContext(Dispatchers.IO) { scanner.discoverFlacFiles(ctx, folderUri) }
                _state.update { it.copy(total = files.size) }

                val doneCounter = AtomicInteger(0)
                val collected = Collections.synchronizedList(mutableListOf<AuthenticityItem>())
                val semaphore = Semaphore(permits = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4))
                val known = withContext(Dispatchers.IO) { runCatching { cache.loadAll() }.getOrDefault(emptyMap()) }
                var lastPublish = 0L

                withContext(Dispatchers.IO) {
                    coroutineScope {
                        files.map { file ->
                            async {
                                semaphore.withPermit {
                                    ensureActive()
                                    val cached = known[file.uri.toString()]
                                        ?.takeIf { it.isReusable(file.sizeBytes, file.lastModified) }
                                    var timedOut = false
                                    val result = cached?.result ?: run {
                                        val outcome = analyzeWithTimeout(ctx, file.uri)
                                        timedOut = outcome === TIMED_OUT
                                        outcome as? AuthenticityResult
                                    } ?: AuthenticityResult(
                                        AuthenticityVerdict.UNKNOWN, null, null, 0,
                                        listOf(
                                            if (timedOut) "Zeitüberschreitung beim Lesen (Datei übersprungen)"
                                            else "Datei nicht lesbar oder Format nicht unterstützt (nur 16/24 Bit)"
                                        )
                                    )
                                    ensureActive()
                                    collected.add(AuthenticityItem(file.uri.toString(), file.fileName, file.folderPath, result))
                                    if (cached == null && !timedOut) {
                                        runCatching {
                                            cache.put(file.uri.toString(), CachedAuthenticity(file.sizeBytes, file.lastModified, result))
                                        }
                                    }
                                    val done = doneCounter.incrementAndGet()
                                    ScanService.update(ctx, done, files.size)
                                    // Oberfläche höchstens ca. 3x pro Sekunde aktualisieren (nicht nach jeder Datei)
                                    val now = SystemClock.elapsedRealtime()
                                    val publish = synchronized(collected) {
                                        if (done == files.size || now - lastPublish >= PUBLISH_INTERVAL_MS) {
                                            lastPublish = now
                                            true
                                        } else false
                                    }
                                    if (publish) {
                                        val snapshot = synchronized(collected) { collected.toList() }
                                        _state.update {
                                            it.copy(done = done, currentFileName = file.fileName, items = snapshot)
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
                val sorted = synchronized(collected) {
                    collected.sortedWith(
                        compareBy<AuthenticityItem>({ it.result.verdict.ordinal.let { o -> severityRank(o) } },
                            { it.folderPath }, { it.fileName })
                    )
                }
                _state.update { it.copy(items = sorted, running = false, finished = true, currentFileName = "") }
            } catch (_: CancellationException) {
                _state.update { it.copy(running = false, currentFileName = "") }
            } finally {
                if (currentCoroutineContext().isActive) ScanService.stop()
            }
        }
    }

    /**
     * Analyse in eigenem Scope mit Zeitlimit: Eine Datei, die hängt (z. B. langsamer Speicher oder defekte
     * Daten), blockiert so weder den Scan noch das Ende des Laufs. Rückgabe: Ergebnis, null (nicht lesbar)
     * oder [TIMED_OUT].
     */
    private suspend fun analyzeWithTimeout(ctx: Application, uri: Uri): Any? {
        val worker = workerScope.async {
            ctx.contentResolver.openInputStream(uri)?.use { decoder.analyze(it) }
        }
        return try {
            val r = withTimeoutOrNull(FILE_TIMEOUT_MS) { worker.await() }
            if (r == null && !worker.isCompleted) {
                worker.cancel()
                TIMED_OUT
            } else {
                r
            }
        } catch (e: CancellationException) {
            worker.cancel()
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    /** PDF nur mit den verdächtigen und unechten Dateien erzeugen und zum Teilen anmelden. */
    fun sharePdf(folderLabel: String?, fileName: String) {
        val current = _state.value
        val problems = current.items.filter {
            it.result.verdict == AuthenticityVerdict.SUSPICIOUS || it.result.verdict == AuthenticityVerdict.FAKE
        }
        if (problems.isEmpty()) return
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    val rows = problems.map {
                        val v = it.result.verdict
                        AuthenticityReportRow(
                            fileName = it.fileName,
                            folderPath = it.folderPath,
                            verdictLabel = app.getString(
                                if (v == AuthenticityVerdict.FAKE) R.string.auth_verdict_fake else R.string.auth_verdict_suspicious
                            ) + (it.result.cutoffHz?.let { hz -> "  ·  %.1f kHz".format(hz / 1000.0) } ?: ""),
                            verdictColor = if (v == AuthenticityVerdict.FAKE) Color.rgb(217, 83, 79) else Color.rgb(200, 130, 20),
                            reasons = it.result.reasons
                        )
                    }
                    val dir = java.io.File(app.cacheDir, "reports").apply { mkdirs() }
                    dir.listFiles()?.forEach { f -> f.delete() }
                    val file = java.io.File(dir, fileName)
                    file.outputStream().use { out ->
                        AuthenticityReport.writePdf(
                            app, rows, current.items.size,
                            current.count(AuthenticityVerdict.SUSPICIOUS),
                            current.count(AuthenticityVerdict.FAKE),
                            folderLabel, out
                        )
                    }
                    FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
                }.getOrNull()
            }
            _shareRequests.emit(uri)
        }
    }

    fun stop() {
        job?.cancel()
        ScanService.stop()
        _state.update { it.copy(running = false, currentFileName = "") }
    }

    private companion object {
        val TIMED_OUT = Any()
        const val FILE_TIMEOUT_MS = 60_000L
        const val PUBLISH_INTERVAL_MS = 300L
    }

    // Reihenfolge der Liste: unecht, verdächtig, nicht beurteilbar, echt
    private fun severityRank(ordinal: Int): Int = when (AuthenticityVerdict.entries[ordinal]) {
        AuthenticityVerdict.FAKE -> 0
        AuthenticityVerdict.SUSPICIOUS -> 1
        AuthenticityVerdict.UNKNOWN -> 2
        AuthenticityVerdict.GENUINE -> 3
    }
}
