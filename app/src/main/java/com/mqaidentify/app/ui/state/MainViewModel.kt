package com.mqaidentify.app.ui.state

import androidx.annotation.StringRes
import com.mqaidentify.app.R
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mqaidentify.app.data.preferences.ScanPreferences
import com.mqaidentify.app.data.storage.CachedScan
import com.mqaidentify.app.data.storage.ExportFormat
import com.mqaidentify.app.data.storage.FileOperationsManager
import com.mqaidentify.app.data.storage.ReportExporter
import com.mqaidentify.app.data.storage.SafFlacScanner
import com.mqaidentify.app.data.storage.ScanCache
import com.mqaidentify.app.domain.detector.FlacMqaAnalyzer
import com.mqaidentify.app.domain.model.DetectionMethod
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.MqaType
import com.mqaidentify.app.domain.model.ScanPhase
import com.mqaidentify.app.domain.model.ScanProgress
import com.mqaidentify.app.service.ScanService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class ResultFilter(@StringRes val labelRes: Int) {
    ALL(R.string.filter_all),
    MQA_STUDIO(R.string.filter_mqa_studio),
    MQA_STANDARD(R.string.filter_mqa),
    SYNC_WORD(R.string.filter_sync_word),
    TAG(R.string.filter_tag)
}

data class MainUiState(
    val selectedFolderUri: Uri? = null,
    val selectedFolderLabel: String? = null,
    val verifyTaggedWithDeepScan: Boolean = false,
    val scanProgress: ScanProgress = ScanProgress(),
    val results: List<MqaScanResult> = emptyList(),
    val selectedUris: Set<String> = emptySet(),
    val activeFilter: ResultFilter = ResultFilter.ALL,
    val isBusyWithFileOp: Boolean = false,
    val darkModeOverride: Boolean? = null
) {
    val filteredResults: List<MqaScanResult>
        get() = when (activeFilter) {
            ResultFilter.ALL -> results
            ResultFilter.MQA_STUDIO -> results.filter { it.mqaType == MqaType.MQA_STUDIO }
            ResultFilter.MQA_STANDARD -> results.filter { it.mqaType == MqaType.MQA }
            ResultFilter.SYNC_WORD -> results.filter {
                it.detectionMethod == DetectionMethod.SYNC_WORD ||
                    it.detectionMethod == DetectionMethod.TAG_AND_SYNC_WORD
            }
            ResultFilter.TAG -> results.filter {
                it.detectionMethod == DetectionMethod.TAG ||
                    it.detectionMethod == DetectionMethod.TAG_AND_SYNC_WORD
            }
        }

    val isScanning: Boolean
        get() = scanProgress.phase == ScanPhase.DISCOVERING || scanProgress.phase == ScanPhase.SCANNING

    val selectedTotalBytes: Long
        get() = results.filter { it.uriString in selectedUris }.sumOf { it.sizeBytes }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = ScanPreferences(application)
    private val scanner = SafFlacScanner()
    private val analyzer = FlacMqaAnalyzer()
    private val fileOps = FileOperationsManager()
    private val scanCache = ScanCache(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<String>()
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _shareRequests = MutableSharedFlow<Uri>()
    val shareRequests: SharedFlow<Uri> = _shareRequests.asSharedFlow()

    private var scanJob: Job? = null
    private val parentUriByFileUri = ConcurrentHashMap<String, Uri>()

    init {
        val savedUri = prefs.loadTreeUri()
        val deepVerify = prefs.loadVerifyTaggedWithDeepScan()
        val folderLabel = savedUri?.let { resolveFolderDisplayName(it) }
        _uiState.update {
            it.copy(
                selectedFolderUri = savedUri,
                selectedFolderLabel = folderLabel,
                verifyTaggedWithDeepScan = deepVerify
            )
        }
    }

    fun onFolderSelected(uri: Uri) {
        val ctx = getApplication<Application>()
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
        }
        prefs.saveTreeUri(uri)
        val label = resolveFolderDisplayName(uri)
        _uiState.update {
            it.copy(
                selectedFolderUri = uri,
                selectedFolderLabel = label
            )
        }
    }

    fun setVerifyTaggedWithDeepScan(enabled: Boolean) {
        prefs.saveVerifyTaggedWithDeepScan(enabled)
        _uiState.update { it.copy(verifyTaggedWithDeepScan = enabled) }
    }

    fun toggleDarkMode(currentlyDark: Boolean) {
        _uiState.update { it.copy(darkModeOverride = !currentlyDark) }
    }

    fun startScan() {
        val folderUri = _uiState.value.selectedFolderUri ?: return
        if (_uiState.value.isScanning) return

        val deepVerify = _uiState.value.verifyTaggedWithDeepScan
        ScanService.start(getApplication())
        scanJob = viewModelScope.launchSafely {
            try {
                parentUriByFileUri.clear()
                _uiState.update {
                    it.copy(
                        results = emptyList(),
                        selectedUris = emptySet(),
                        scanProgress = ScanProgress(
                            phase = ScanPhase.DISCOVERING,
                            currentFileName = text(R.string.searching_files)
                        )
                    )
                }

                val ctx = getApplication<Application>()
                val discovered = withContext(Dispatchers.IO) {
                    scanner.discoverFlacFiles(ctx, folderUri) { dirPath ->
                        _uiState.update { state ->
                            state.copy(
                                scanProgress = state.scanProgress.copy(currentFileName = dirPath)
                            )
                        }
                    }
                }

                discovered.forEach { file ->
                    parentUriByFileUri[file.uri.toString()] = file.parentUri
                }

                if (discovered.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            scanProgress = ScanProgress(
                                phase = ScanPhase.COMPLETED,
                                totalFlacCount = 0,
                                scannedFlacCount = 0,
                                mqaFoundCount = 0
                            )
                        )
                    }
                    _events.emit(text(R.string.no_flac_found))
                    return@launchSafely
                }

                _uiState.update {
                    it.copy(
                        scanProgress = ScanProgress(
                            phase = ScanPhase.SCANNING,
                            totalFlacCount = discovered.size,
                            scannedFlacCount = 0,
                            mqaFoundCount = 0,
                            currentFileName = discovered.first().fileName
                        )
                    )
                }

                val scannedCounter = AtomicInteger(0)
                val foundCounter = AtomicInteger(0)
                val errorCounter = AtomicInteger(0)
                val cachedCounter = AtomicInteger(0)
                val cache = withContext(Dispatchers.IO) {
                    runCatching { scanCache.loadAll() }.getOrDefault(emptyMap())
                }
                val collected = Collections.synchronizedList(mutableListOf<MqaScanResult>())
                val semaphore = Semaphore(permits = 3)

                withContext(Dispatchers.IO) {
                    coroutineScope {
                        discovered.map { flacFile ->
                            async {
                                semaphore.withPermit {
                                    val key = flacFile.uri.toString()
                                    val cached = cache[key]?.takeIf {
                                        it.isReusable(flacFile.sizeBytes, flacFile.lastModified, deepVerify)
                                    }
                                    val result = if (cached != null) {
                                        ensureActive()
                                        cachedCounter.incrementAndGet()
                                        cached.result?.copy(
                                            fileName = flacFile.fileName,
                                            folderPath = flacFile.folderPath
                                        )
                                    } else {
                                        // Eine defekte Datei darf nicht den ganzen Scan abbrechen
                                        var failed = false
                                        val analyzed = try {
                                            analyzer.analyze(
                                                context = ctx,
                                                uri = flacFile.uri,
                                                fileName = flacFile.fileName,
                                                folderPath = flacFile.folderPath,
                                                sizeBytes = flacFile.sizeBytes,
                                                verifyTaggedWithDeepScan = deepVerify
                                            )
                                        } catch (_: Exception) {
                                            failed = true
                                            errorCounter.incrementAndGet()
                                            null
                                        }
                                        // Nach "Abbrechen" nichts mehr in Liste oder Cache schreiben
                                        ensureActive()
                                        if (!failed) {
                                            runCatching {
                                                scanCache.put(
                                                    key,
                                                    CachedScan(
                                                        sizeBytes = flacFile.sizeBytes,
                                                        lastModified = flacFile.lastModified,
                                                        deepVerify = deepVerify,
                                                        result = analyzed
                                                    )
                                                )
                                            }
                                        }
                                        analyzed
                                    }
                                    val doneCount = scannedCounter.incrementAndGet()
                                    val mqaCount = if (result != null) {
                                        collected.add(result)
                                        foundCounter.incrementAndGet()
                                    } else {
                                        foundCounter.get()
                                    }

                                    val snapshot = if (result != null) {
                                        synchronized(collected) { collected.toList() }
                                    } else {
                                        null
                                    }

                                    ScanService.update(ctx, doneCount, discovered.size)

                                    _uiState.update { state ->
                                        state.copy(
                                            results = snapshot ?: state.results,
                                            scanProgress = state.scanProgress.copy(
                                                scannedFlacCount = doneCount,
                                                mqaFoundCount = mqaCount,
                                                cachedCount = cachedCounter.get(),
                                                currentFileName = flacFile.fileName
                                            )
                                        )
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }

                val sorted = synchronized(collected) {
                    collected.sortedWith(compareBy({ it.folderPath }, { it.fileName }))
                }
                _uiState.update {
                    it.copy(
                        results = sorted,
                        scanProgress = it.scanProgress.copy(
                            phase = ScanPhase.COMPLETED,
                            scannedFlacCount = discovered.size,
                            mqaFoundCount = sorted.size,
                            currentFileName = ""
                        )
                    )
                }
                if (errorCounter.get() > 0) {
                    _events.emit(text(R.string.read_errors, errorCounter.get()))
                }
            } finally {
                // Bei Abbruch stoppt cancelScan(); sonst würde ein neuer Scan den Service verlieren
                if (currentCoroutineContext().isActive) ScanService.stop()
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        ScanService.stop()
        _uiState.update {
            it.copy(
                scanProgress = it.scanProgress.copy(
                    phase = ScanPhase.CANCELLED,
                    currentFileName = ""
                )
            )
        }
    }

    /** Leert die Ergebnisliste; Musikdateien bleiben unangetastet. */
    fun resetResults(clearCache: Boolean) {
        if (_uiState.value.isScanning || _uiState.value.isBusyWithFileOp) return
        parentUriByFileUri.clear()
        _uiState.update {
            it.copy(
                results = emptyList(),
                selectedUris = emptySet(),
                activeFilter = ResultFilter.ALL,
                scanProgress = ScanProgress()
            )
        }
        if (clearCache) {
            viewModelScope.launchSafely {
                withContext(Dispatchers.IO) { scanCache.clear() }
                _events.emit(text(R.string.cache_cleared))
            }
        }
    }

    override fun onCleared() {
        ScanService.stop()
        super.onCleared()
    }

    fun setFilter(filter: ResultFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
    }

    fun toggleSelection(uriString: String) {
        _uiState.update { state ->
            val updated = state.selectedUris.toMutableSet()
            if (!updated.add(uriString)) {
                updated.remove(uriString)
            }
            state.copy(selectedUris = updated)
        }
    }

    fun toggleSelectAllVisible() {
        _uiState.update { state ->
            val visibleUris = state.filteredResults.map { it.uriString }.toSet()
            if (visibleUris.isEmpty()) return@update state
            val allSelected = visibleUris.all { it in state.selectedUris }
            val updated = if (allSelected) {
                state.selectedUris - visibleUris
            } else {
                state.selectedUris + visibleUris
            }
            state.copy(selectedUris = updated)
        }
    }

    fun deleteSelectedFiles() {
        val targets = _uiState.value.let { state ->
            state.results.filter { it.uriString in state.selectedUris }
        }
        if (targets.isEmpty() || _uiState.value.isBusyWithFileOp) return

        viewModelScope.launchSafely {
            _uiState.update { it.copy(isBusyWithFileOp = true) }
            val summary = withContext(Dispatchers.IO) {
                fileOps.deleteFiles(getApplication(), targets)
            }
            removeProcessedItems(summary.succeededUris)
            _uiState.update { it.copy(isBusyWithFileOp = false) }
            val msg = if (summary.failedCount == 0) {
                text(R.string.deleted_ok, summary.succeededUris.size)
            } else {
                text(R.string.deleted_partial, summary.succeededUris.size, summary.failedCount)
            }
            _events.emit(msg)
        }
    }

    fun moveSelectedFiles(targetFolderUri: Uri) {
        val targets = _uiState.value.let { state ->
            state.results.filter { it.uriString in state.selectedUris }
        }
        if (targets.isEmpty() || _uiState.value.isBusyWithFileOp) return

        viewModelScope.launchSafely {
            _uiState.update { it.copy(isBusyWithFileOp = true) }
            val summary = withContext(Dispatchers.IO) {
                fileOps.moveFiles(
                    context = getApplication(),
                    items = targets,
                    parentUriMap = parentUriByFileUri,
                    targetTreeUri = targetFolderUri
                )
            }
            removeProcessedItems(summary.succeededUris)
            _uiState.update { it.copy(isBusyWithFileOp = false) }
            val msg = if (summary.failedCount == 0) {
                text(R.string.moved_ok, summary.succeededUris.size)
            } else {
                text(R.string.moved_partial, summary.succeededUris.size, summary.failedCount)
            }
            _events.emit(msg)
        }
    }

    /** Schreibt den TXT-Bericht in den Cache und meldet die Datei zum Teilen an die Oberfläche. */
    fun shareReport(fileName: String) {
        val state = _uiState.value
        val items = state.filteredResults
        if (items.isEmpty()) return
        viewModelScope.launchSafely {
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    val dir = java.io.File(app.cacheDir, "reports").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    val file = java.io.File(dir, fileName)
                    file.writeText(
                        ReportExporter.buildTextReport(app, items, state.scanProgress.scannedFlacCount),
                        Charsets.UTF_8
                    )
                    androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
                }.getOrNull()
            }
            if (uri != null) _shareRequests.emit(uri) else _events.emit(text(R.string.share_failed))
        }
    }

    fun exportReport(targetUri: Uri, format: ExportFormat) {
        val state = _uiState.value
        val itemsToExport = state.filteredResults
        viewModelScope.launchSafely {
            val ok = withContext(Dispatchers.IO) {
                ReportExporter.writeReport(
                    context = getApplication(),
                    targetUri = targetUri,
                    results = itemsToExport,
                    format = format,
                    scannedFlacCount = state.scanProgress.scannedFlacCount
                )
            }
            _events.emit(
                if (ok) {
                    text(R.string.report_saved, format.extension.uppercase())
                } else {
                    text(R.string.export_failed)
                }
            )
        }
    }

    private fun removeProcessedItems(succeededUris: Set<String>) {
        if (succeededUris.isEmpty()) return
        succeededUris.forEach { parentUriByFileUri.remove(it) }
        _uiState.update { state ->
            val remaining = state.results.filterNot { it.uriString in succeededUris }
            state.copy(
                results = remaining,
                selectedUris = state.selectedUris - succeededUris,
                scanProgress = state.scanProgress.copy(mqaFoundCount = remaining.size)
            )
        }
    }

    private fun text(@StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    private fun resolveFolderDisplayName(uri: Uri): String {
        val docName = DocumentFile.fromTreeUri(getApplication(), uri)?.name
        return docName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: text(R.string.folder_selected)
    }

    private inline fun kotlinx.coroutines.CoroutineScope.launchSafely(
        crossinline block: suspend () -> Unit
    ): Job {
        return this.launch {
            try {
                block()
            } catch (_: CancellationException) {
                // Abbruch ist normaler Kontrollfluss
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isBusyWithFileOp = false,
                        scanProgress = it.scanProgress.copy(
                            phase = ScanPhase.ERROR,
                            errorMessage = t.message ?: text(R.string.error_unknown)
                        )
                    )
                }
                _events.emit(text(R.string.error_message, t.message ?: text(R.string.error_unknown)))
            }
        }
    }
}
