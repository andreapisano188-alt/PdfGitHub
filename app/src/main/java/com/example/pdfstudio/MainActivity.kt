package com.example.pdfstudio

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.StrikethroughS
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val vm: PdfViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        if (savedInstanceState == null) handle(intent)
        setContent { MaterialTheme { PdfApp(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        if (i?.action == Intent.ACTION_VIEW) i.data?.let { vm.open(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfApp(vm: PdfViewModel) {
    val snack = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val hasDoc = vm.pageSizes.isNotEmpty()

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.open(uri)
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) vm.save(uri)
    }
    val openPdf = { openLauncher.launch(arrayOf("application/pdf")) }

    LaunchedEffect(vm.message) {
        vm.message?.let { snack.showSnackbar(it); vm.message = null }
    }
    LaunchedEffect(searchOpen) { if (searchOpen) focus.requestFocus() }

    // Dialogo nuova nota
    if (vm.pendingNoteTarget != null) {
        NoteEditorDialog(
            title = "Aggiungi annotazione",
            initialText = "",
            onConfirm = { vm.confirmNewNote(it) },
            onDismiss = { vm.dismissNewNote() }
        )
    }

    // Dialogo modifica nota esistente
    vm.editingNote?.let { note ->
        NoteEditorDialog(
            title = "Modifica annotazione",
            initialText = note.text,
            onConfirm = { vm.confirmEditNote(it) },
            onDismiss = { vm.dismissEditNote() }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(vm.fileName ?: "PDF Studio", maxLines = 1) },
                    actions = {
                        if (hasDoc) {
                            IconButton(onClick = { searchOpen = !searchOpen }) {
                                Icon(Icons.Default.Search, contentDescription = "Cerca")
                            }
                            IconButton(onClick = {
                                val base = vm.fileName?.removeSuffix(".pdf") ?: "documento"
                                saveLauncher.launch("${base}_modificato.pdf")
                            }) { Icon(Icons.Default.Save, contentDescription = "Salva PDF") }
                        }
                        IconButton(onClick = { openPdf() }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = "Apri PDF")
                        }
                    }
                )
                if (hasDoc) {
                    AnnotationToolbar(vm)
                }
                if (searchOpen && hasDoc) {
                    Surface(tonalElevation = 3.dp) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                modifier = Modifier.weight(1f).focusRequester(focus),
                                singleLine = true,
                                enabled = vm.texts != null,
                                placeholder = { Text(if (vm.texts == null) "Analisi del testo…" else "Cerca nel testo") },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    vm.search(query); focusManager.clearFocus()
                                })
                            )
                            Text(
                                if (vm.hits.isEmpty()) "0" else "${vm.hitIndex + 1}/${vm.hits.size}",
                                modifier = Modifier.padding(horizontal = 6.dp)
                            )
                            IconButton(onClick = { vm.moveHit(-1) }) {
                                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Precedente")
                            }
                            IconButton(onClick = { vm.moveHit(1) }) {
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Successivo")
                            }
                            IconButton(onClick = { searchOpen = false; vm.clearSearch() }) {
                                Icon(Icons.Default.Close, contentDescription = "Chiudi ricerca")
                            }
                        }
                    }
                }
            }
        },
        bottomBar = { if (hasDoc) BottomBar(vm, listState) }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (hasDoc) PdfPages(vm, listState) else EmptyState { openPdf() }
            if (vm.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

@Composable
fun AnnotationToolbar(vm: PdfViewModel) {
    Surface(tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = vm.activeTool == EditTool.UNDERLINE,
                    onClick = { vm.selectTool(EditTool.UNDERLINE) },
                    label = { Text("Sottolinea") },
                    leadingIcon = { Icon(Icons.Default.FormatUnderlined, contentDescription = null) }
                )
                FilterChip(
                    selected = vm.activeTool == EditTool.HIGHLIGHT,
                    onClick = { vm.selectTool(EditTool.HIGHLIGHT) },
                    label = { Text("Evidenzia") },
                    leadingIcon = { Icon(Icons.Default.BorderColor, contentDescription = null) }
                )
                FilterChip(
                    selected = vm.activeTool == EditTool.STRIKE,
                    onClick = { vm.selectTool(EditTool.STRIKE) },
                    label = { Text("Barra") },
                    leadingIcon = { Icon(Icons.Default.StrikethroughS, contentDescription = null) }
                )
                FilterChip(
                    selected = vm.activeTool == EditTool.NOTE,
                    onClick = { vm.selectTool(EditTool.NOTE) },
                    label = { Text("Nota testo") },
                    leadingIcon = { Icon(Icons.Default.NoteAdd, contentDescription = null) }
                )
            }
            val hint = when (vm.activeTool) {
                EditTool.UNDERLINE -> "Trascina il dito sul testo da sottolineare"
                EditTool.HIGHLIGHT -> "Trascina il dito sul testo da evidenziare"
                EditTool.STRIKE -> "Trascina il dito sul testo da barrare"
                EditTool.NOTE -> "Tocca un punto della pagina per inserire una nota"
                EditTool.NONE -> "Pizzica con due dita per zoomare • Tieni premuto o scegli uno strumento"
            }
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, start = 4.dp)
            )
        }
    }
}

@Composable
fun NoteEditorDialog(
    title: String,
    initialText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                placeholder = { Text("Scrivi qui la tua nota…") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(value) }) { Text("Salva") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Annulla") }
        }
    )
}

@Composable
fun EmptyState(onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Nessun PDF aperto")
        Spacer(Modifier.height(12.dp))
        Button(onClick = onOpen) { Text("Apri un PDF") }
    }
}

@Composable
fun BottomBar(vm: PdfViewModel, listState: LazyListState) {
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            when {
                vm.selection != null -> {
                    IconButton(onClick = { vm.applySelection(MarkType.UNDERLINE) }) {
                        Icon(Icons.Default.FormatUnderlined, contentDescription = "Sottolinea")
                    }
                    IconButton(onClick = { vm.applySelection(MarkType.HIGHLIGHT) }) {
                        Icon(Icons.Default.BorderColor, contentDescription = "Evidenzia")
                    }
                    IconButton(onClick = { vm.applySelection(MarkType.STRIKE) }) {
                        Icon(Icons.Default.StrikethroughS, contentDescription = "Barra")
                    }
                    IconButton(onClick = { vm.clearSelection() }) {
                        Icon(Icons.Default.Close, contentDescription = "Annulla selezione")
                    }
                }
                vm.selectedNoteId != null -> {
                    Row {
                        TextButton(onClick = { vm.startEditSelectedNote() }) {
                            Icon(Icons.Default.Edit, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Modifica")
                        }
                        TextButton(onClick = { vm.removeSelectedNote() }) {
                            Icon(Icons.Default.Delete, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Elimina")
                        }
                    }
                    IconButton(onClick = { vm.clearSelection() }) {
                        Icon(Icons.Default.Close, contentDescription = "Chiudi")
                    }
                }
                vm.selectedMarkId != null -> {
                    TextButton(onClick = { vm.removeSelectedMark() }) {
                        Icon(Icons.Default.Delete, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Rimuovi segno")
                    }
                    IconButton(onClick = { vm.clearSelection() }) {
                        Icon(Icons.Default.Close, contentDescription = "Chiudi")
                    }
                }
                else -> {
                    Text("Pag. ${listState.firstVisibleItemIndex + 1}/${vm.pageSizes.size} • ${(vm.zoom * 100).roundToInt()}%")
                    Row {
                        IconButton(onClick = { vm.zoomBy(-0.25f) }, enabled = vm.zoom > 1f) {
                            Icon(Icons.Default.ZoomOut, contentDescription = "Riduci")
                        }
                        IconButton(onClick = { vm.zoomBy(0.25f) }, enabled = vm.zoom < 3.5f) {
                            Icon(Icons.Default.ZoomIn, contentDescription = "Ingrandisci")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PdfPages(vm: PdfViewModel, listState: LazyListState) {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color(0xFFCFD8DC))
            // Gestione pinch-to-zoom fluido con due dita
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            if (zoomChange != 1f) {
                                vm.setZoomClamped(vm.zoom * zoomChange)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
    ) {
        val pageWidth: Dp = maxWidth * vm.zoom
        val widthPx = with(LocalDensity.current) { pageWidth.roundToPx() }

        // Scorri fino al risultato di ricerca corrente
        LaunchedEffect(vm.hits, vm.hitIndex) {
            val h = vm.hits.getOrNull(vm.hitIndex) ?: return@LaunchedEffect
            val pw = vm.pageSizes.getOrNull(h.page)?.first ?: return@LaunchedEffect
            val y = h.rects.firstOrNull()?.top ?: 0f
            val offset = (y * widthPx / pw - 300f).toInt().coerceAtLeast(0)
            listState.animateScrollToItem(h.page, offset)
        }

        Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
            LazyColumn(
                modifier = Modifier.width(pageWidth).fillMaxHeight(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(vm.pageSizes.size) { i -> PageView(vm, i, widthPx, pageWidth) }
            }
        }
    }
}

private fun DrawScope.fillR(r: android.graphics.RectF, s: Float, c: Color) =
    drawRect(c, Offset(r.left * s, r.top * s), Size(r.width() * s, r.height() * s))

@Composable
fun PageView(vm: PdfViewModel, index: Int, widthPx: Int, widthDp: Dp) {
    val (pw, ph) = vm.pageSizes[index]
    var bmp by remember(index, widthPx) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(index, widthPx) {
        bmp = try {
            vm.engine.render(index, widthPx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    val isTextToolActive = vm.activeTool == EditTool.HIGHLIGHT ||
        vm.activeTool == EditTool.UNDERLINE ||
        vm.activeTool == EditTool.STRIKE

    Box(Modifier.width(widthDp).aspectRatio(pw / ph).background(Color.White)) {
        bmp?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize()) }

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(index, vm.activeTool) {
                    detectTapGestures { o ->
                        val s = size.width / pw
                        vm.onTap(index, o.x / s, o.y / s)
                    }
                }
                .pointerInput(index, isTextToolActive) {
                    if (isTextToolActive) {
                        // Trascinamento diretto quando Sottolinea/Evidenzia/Barra è selezionato
                        detectDragGestures(
                            onDragStart = { o ->
                                val s = size.width / pw
                                vm.startSelection(index, o.x / s, o.y / s)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val s = size.width / pw
                                vm.extendSelection(index, change.position.x / s, change.position.y / s)
                            },
                            onDragEnd = { vm.finishDragSelection() },
                            onDragCancel = { vm.clearSelection() }
                        )
                    } else {
                        // Tocco lungo standard quando nessuno strumento testo è attivo
                        detectDragGesturesAfterLongPress(
                            onDragStart = { o ->
                                val s = size.width / pw
                                vm.startSelection(index, o.x / s, o.y / s)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val s = size.width / pw
                                vm.extendSelection(index, change.position.x / s, change.position.y / s)
                            }
                        )
                    }
                }
        ) {
            val s = size.width / pw

            // risultati della ricerca
            vm.hits.forEachIndexed { hi, h ->
                if (h.page == index) {
                    val c = if (hi == vm.hitIndex) Color(0x99FF9800) else Color(0x66FFEB3B)
                    h.rects.forEach { fillR(it, s, c) }
                }
            }
            // segni (sottolineature, evidenziazioni, barrature)
            vm.marks.forEach { m ->
                if (m.page != index) return@forEach
                m.rects.forEach { r ->
                    when (m.type) {
                        MarkType.HIGHLIGHT -> fillR(r, s, Color(0x66FFEB3B))
                        MarkType.UNDERLINE -> drawLine(
                            Color(0xFF1E88E5),
                            Offset(r.left * s, (r.bottom - 1f) * s),
                            Offset(r.right * s, (r.bottom - 1f) * s),
                            strokeWidth = 2.dp.toPx()
                        )
                        MarkType.STRIKE -> drawLine(
                            Color(0xFFE53935),
                            Offset(r.left * s, (r.top + r.bottom) / 2f * s),
                            Offset(r.right * s, (r.top + r.bottom) / 2f * s),
                            strokeWidth = 2.dp.toPx()
                        )
                    }
                    if (m.id == vm.selectedMarkId) {
                        drawRect(
                            Color(0xFF1976D2),
                            Offset(r.left * s, r.top * s),
                            Size(r.width() * s, r.height() * s),
                            style = Stroke(2.dp.toPx())
                        )
                    }
                }
            }
            // selezione in corso
            vm.selection?.let { sel ->
                if (sel.page == index) sel.rects.forEach { fillR(it, s, Color(0x552196F3)) }
            }
        }

        // Visualizza le note di testo aggiunte sulla pagina
        val scaleDp = widthDp / pw
        vm.notes.filter { it.page == index }.forEach { note ->
            val isSelected = note.id == vm.selectedNoteId
            Box(
                modifier = Modifier
                    .offset(
                        x = (scaleDp * note.x).coerceAtLeast(0.dp),
                        y = (scaleDp * note.y).coerceAtLeast(0.dp)
                    )
                    .background(
                        color = if (isSelected) Color(0xFFFFF59D) else Color(0xE6E3F2FD),
                        shape = RoundedCornerShape(6.dp)
                    )
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) Color(0xFFF57C00) else Color(0xFF1976D2),
                        shape = RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text(
                    text = note.text,
                    color = Color(0xFF0D47A1),
                    fontSize = (11f * vm.zoom).sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
