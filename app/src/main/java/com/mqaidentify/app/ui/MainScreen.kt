package com.mqaidentify.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.Info
import com.mqaidentify.app.ui.components.AboutDialog
import androidx.compose.ui.res.stringResource
import com.mqaidentify.app.R
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mqaidentify.app.data.storage.ExportFormat
import com.mqaidentify.app.data.storage.ReportExporter
import com.mqaidentify.app.domain.model.ScanPhase
import com.mqaidentify.app.ui.components.DeleteConfirmDialog
import com.mqaidentify.app.ui.components.FolderHeaderCard
import com.mqaidentify.app.ui.components.MqaResultItem
import com.mqaidentify.app.ui.components.ScanProgressCard
import com.mqaidentify.app.ui.state.MainViewModel
import com.mqaidentify.app.ui.state.ResultFilter
import kotlinx.coroutines.flow.collectLatest

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onOpenAuthenticity: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val audioPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, audioPermission) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    var showExportMenu by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    val reportName = stringResource(R.string.report_file_name)
    val scope = rememberCoroutineScope()
    val noPlayerText = stringResource(R.string.no_player)
    val shareTitle = stringResource(R.string.share_title)
    var showResetMenu by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPermission = granted
    }

    // Der Scan startet auch ohne Erlaubnis; dann fehlt nur die sichtbare Benachrichtigung
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.startScan()
    }

    // Zurück-Taste legt die App während des Scans nur in den Hintergrund
    BackHandler(enabled = uiState.isScanning) {
        (context as? Activity)?.moveTaskToBack(true)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.onFolderSelected(uri)
        }
    }

    val moveTargetPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.moveSelectedFiles(uri)
        }
    }

    val exportTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            viewModel.exportReport(uri, ExportFormat.TXT)
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            viewModel.exportReport(uri, ExportFormat.CSV)
        }
    }

    val exportPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.exportReport(uri, ExportFormat.PDF)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.shareRequests.collect { uri ->
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { context.startActivity(Intent.createChooser(send, shareTitle)) }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val systemDark = isSystemInDarkTheme()
    val effectiveDark = uiState.darkModeOverride ?: systemDark

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "MQA Identify",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenAuthenticity) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = stringResource(R.string.auth_title)
                        )
                    }
                    IconButton(onClick = { viewModel.toggleDarkMode(effectiveDark) }) {
                        Icon(
                            imageVector = if (effectiveDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = stringResource(R.string.cd_theme)
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { showResetMenu = true },
                            enabled = !uiState.isScanning && !uiState.isBusyWithFileOp
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = stringResource(R.string.cd_reset)
                            )
                        }
                        DropdownMenu(
                            expanded = showResetMenu,
                            onDismissRequest = { showResetMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.reset_results)) },
                                enabled = uiState.scanProgress.phase != ScanPhase.IDLE,
                                onClick = {
                                    showResetMenu = false
                                    viewModel.resetResults(clearCache = false)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.reset_results_cache)) },
                                onClick = {
                                    showResetMenu = false
                                    viewModel.resetResults(clearCache = true)
                                }
                            )
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showExportMenu = true },
                            enabled = uiState.filteredResults.isNotEmpty()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FileDownload,
                                contentDescription = stringResource(R.string.cd_export)
                            )
                        }
                        DropdownMenu(
                            expanded = showExportMenu,
                            onDismissRequest = { showExportMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.export_txt)) },
                                onClick = {
                                    showExportMenu = false
                                    exportTxtLauncher.launch("$reportName.txt")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.export_csv)) },
                                onClick = {
                                    showExportMenu = false
                                    exportCsvLauncher.launch("$reportName.csv")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.export_pdf)) },
                                onClick = {
                                    showExportMenu = false
                                    exportPdfLauncher.launch("$reportName.pdf")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.export_share)) },
                                leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                onClick = {
                                    showExportMenu = false
                                    viewModel.shareReport("$reportName.pdf")
                                }
                            )
                        }
                    }

                    IconButton(onClick = { showAbout = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = stringResource(R.string.cd_about)
                        )
                    }
                }
            )
        },
        bottomBar = {
            if (uiState.selectedUris.isNotEmpty()) {
                SelectionActionBar(
                    selectedCount = uiState.selectedUris.size,
                    selectedBytes = uiState.selectedTotalBytes,
                    isBusy = uiState.isBusyWithFileOp,
                    onMoveClick = { moveTargetPickerLauncher.launch(null) },
                    onDeleteClick = { showDeleteConfirm = true }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            FolderHeaderCard(
                folderLabel = uiState.selectedFolderLabel,
                hasAudioPermission = hasAudioPermission,
                isScanning = uiState.isScanning,
                verifyTaggedWithDeepScan = uiState.verifyTaggedWithDeepScan,
                onRequestAudioPermission = { permissionLauncher.launch(audioPermission) },
                onPickFolder = { folderPickerLauncher.launch(uiState.selectedFolderUri) },
                onStartScan = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.startScan()
                    }
                },
                onToggleDeepVerify = { viewModel.setVerifyTaggedWithDeepScan(it) }
            )

            if (uiState.scanProgress.phase != ScanPhase.IDLE) {
                Spacer(modifier = Modifier.height(10.dp))
                ScanProgressCard(
                    progress = uiState.scanProgress,
                    onCancel = { viewModel.cancelScan() }
                )
            }

            if (uiState.results.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ResultFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = uiState.activeFilter == filter,
                            onClick = { viewModel.setFilter(filter) },
                            label = { Text(stringResource(filter.labelRes)) }
                        )
                    }
                }

                val visible = uiState.filteredResults
                val allVisibleSelected = visible.isNotEmpty() &&
                    visible.all { it.uriString in uiState.selectedUris }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { viewModel.toggleSelectAllVisible() }) {
                        Icon(
                            imageVector = if (allVisibleSelected) {
                                Icons.Rounded.CheckBox
                            } else {
                                Icons.Rounded.CheckBoxOutlineBlank
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(if (allVisibleSelected) R.string.select_none else R.string.select_all))
                    }

                    Text(
                        text = stringResource(R.string.matches_selected, visible.size, uiState.selectedUris.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val visibleResults = uiState.filteredResults
            if (visibleResults.isEmpty() && !uiState.isScanning) {
                EmptyStatePanel(
                    phase = uiState.scanProgress.phase,
                    hasFolder = uiState.selectedFolderUri != null,
                    hasUnfilteredResults = uiState.results.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = visibleResults,
                        key = { it.uriString }
                    ) { item ->
                        MqaResultItem(
                            item = item,
                            isSelected = item.uriString in uiState.selectedUris,
                            onToggleSelect = { viewModel.toggleSelection(item.uriString) },
                            onPlay = {
                                val view = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(Uri.parse(item.uriString), "audio/flac")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                // Kein Player oder Zugriff verweigert: Hinweis statt Absturz
                                val opened = runCatching { context.startActivity(view) }.isSuccess
                                if (!opened) scope.launch { snackbarHostState.showSnackbar(noPlayerText) }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showAbout) {
        AboutDialog(onDismiss = { showAbout = false })
    }

    if (showDeleteConfirm) {
        DeleteConfirmDialog(
            selectedCount = uiState.selectedUris.size,
            totalBytes = uiState.selectedTotalBytes,
            onConfirm = {
                showDeleteConfirm = false
                viewModel.deleteSelectedFiles()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun SelectionActionBar(
    selectedCount: Int,
    selectedBytes: Long,
    isBusy: Boolean,
    onMoveClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 8.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.selected_count, selectedCount),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = ReportExporter.formatFileSize(selectedBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                FilledTonalButton(
                    onClick = onMoveClick,
                    enabled = !isBusy
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DriveFileMove,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.move))
                }

                Button(
                    onClick = onDeleteClick,
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.delete))
                }
            }
        }
    }
}

@Composable
private fun EmptyStatePanel(
    phase: ScanPhase,
    hasFolder: Boolean,
    hasUnfilteredResults: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            val text = when {
                hasUnfilteredResults -> stringResource(R.string.empty_filter)
                phase == ScanPhase.COMPLETED -> stringResource(R.string.empty_clean)
                hasFolder -> stringResource(R.string.empty_ready)
                else -> stringResource(R.string.empty_no_folder)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
