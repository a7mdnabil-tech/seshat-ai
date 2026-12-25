package com.noshy.seshat.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.noshy.seshat.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontFamily

internal val Bg = Color(0xFFF3E7CE)        // بردي
internal val Surface2 = Color(0xFFE6D9BE)    // سطح ثانوي
internal val Ink = Color(0xFF3A2A1E)         // بني غامق: النص والأيقونات والحدود
internal val Muted = Color(0xFF6B5544)       // بني أفتح: نص ثانوي
internal val Accent = Color(0xFF8C1C13)      // أحمر قاني: رسالة المستخدم
internal val SysGreen = Color(0xFF1E7A34)    // أخضر: سطر من التطبيق نفسه
internal val Blue = Color(0xFF6B5544)        // (اتشال الأزرق) بقى بني زي النص الثانوي
internal val UserBubble = Color(0xFF8C1C13)   // أحمر قاني: فقاعة المستخدم، وخطها أبيض

@Composable
fun ChatApp(vm: ChatViewModel = viewModel()) {
    LaunchedEffect(Unit) { Diag.log("boot.compose"); Diag.crumb("ui.chat") }
    val st by vm.state.collectAsState()
    val ctx = LocalContext.current
    val incoming by Incoming.uri.collectAsState()
    LaunchedEffect(incoming) {
        val u = incoming ?: return@LaunchedEffect
        Incoming.take()
        // ملف جاي من برّه: شات جديد ليه، عشان مايتلخبطش مع شغل قديم
        vm.newChat()
        vm.importIncoming(u)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(colorScheme = lightColorScheme(
            primary = Accent, onPrimary = Color.White,
            background = Bg, onBackground = Ink,
            surface = Surface2, onSurface = Ink,
            secondary = Ink, onSecondary = Color.White,
            secondaryContainer = Surface2, onSecondaryContainer = Ink,
            primaryContainer = Surface2, onPrimaryContainer = Ink,
            tertiary = SysGreen, onTertiary = Color.White,
            tertiaryContainer = Surface2, onTertiaryContainer = SysGreen,
            error = Accent, onError = Color.White,
            errorContainer = Surface2, onErrorContainer = Accent,
            outline = Muted, outlineVariant = Surface2,
            surfaceVariant = Surface2, onSurfaceVariant = Muted
        )) {
            Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
                var onboarded by remember { mutableStateOf(vm.onboarded()) }
                val filesOpen by vm.filesOpen.collectAsState()
                if (!onboarded) {
                    OnboardingScreen { bytes -> vm.finishOnboarding(bytes); onboarded = true }
                } else if (filesOpen) {
                    FilesScreen(vm)
                } else if (st.viewerPath != null) {
                    ViewerScreen(
                        path = st.viewerPath!!,
                        onClose = { vm.closeViewer() },
                        onShare = { Diag.crumb("ui.viewer.share"); FileShare.open(ctx, st.viewerPath!!) },
                        whiten = st.whiten,
                        filters = st.filters,
                        onFilters = { vm.showFilters(it) },
                        onPickFilter = { id ->
                            when {
                                id.startsWith("whiten:") -> vm.whitenPreview(id.removePrefix("whiten:"), false)
                                id.startsWith("color:") -> vm.whitenPreview(id.removePrefix("color:"), true)
                                else -> vm.previewFilter(id)
                            }
                        },
                        onRunWhiten = { vm.runWhiten() },
                        onCancelWhiten = { vm.cancelWhiten() },
                        onSplit = { vm.splitPdf(it) },
                        onOrder = { vm.reorderPages(it) },
                        onRotate = { vm.rotatePages("", 90) },
                        onDelete = { vm.deletePages(it) },
                        onToImages = { vm.pdfToImages() }
                    )
                } else {
                    ChatScreen(st, vm)
                    val open by vm.settingsOpen.collectAsState()
                    if (open) SettingsDialog(vm)
                }
            }
        }
    }
}

@Composable
private fun ChatScreen(st: UiState, vm: ChatViewModel) {
    val ctx = LocalContext.current
    val listState = rememberSaveable(saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    var input by rememberSaveable { mutableStateOf("") }
    var libAsk by remember { mutableStateOf<String?>(null) }
    val chats by vm.chats.collectAsState()
    var renamingFile by remember { mutableStateOf<Msg.FileMsg?>(null) }
    var moreFor by remember { mutableStateOf<Msg.Bot?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        Diag.crumb("ui.pick", "got" to (uri != null))
        if (uri != null) vm.import(uri)
    }

    // التقرير الجاهز بيتفتح في المشاركة، وبعدها الحالة بتتفضّى
    val reportPath by vm.reportPath.collectAsState()
    LaunchedEffect(reportPath) {
        val path = reportPath
        if (path != null) {
            FileShare.open(ctx, path)
            vm.reportShared()
        }
    }

    LaunchedEffect(st.messages.size, st.busy) {
        val total = st.messages.size + if (st.busy != null) 1 else 0
        if (total > 0) listState.animateScrollToItem(total - 1)
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ChatDrawer(
                chats = chats,
                onNewChat = { Diag.crumb("ui.drawer.new"); vm.newChat(); scope.launch { drawer.close() } },
                onOpen = { id -> Diag.crumb("ui.drawer.open"); vm.openChat(id); scope.launch { drawer.close() } },
                onRename = { id, t -> vm.renameChat(id, t) },
                onDelete = { id -> vm.deleteChat(id) },
                onMove = { id, g -> vm.moveChat(id, g) },
                onNewGroup = { n -> vm.newGroup(n) },
                onRenameGroup = { id, n -> vm.renameGroup(id, n) },
                onDeleteGroup = { id -> vm.deleteGroup(id) },
                onFiles = { Diag.crumb("ui.files"); scope.launch { drawer.close() }; vm.openFiles() },
                onUndo = { Diag.crumb("ui.undo"); vm.undoLast() },
                canUndo = vm.canUndo()
            )
        }
    ) {
    Column(Modifier.fillMaxSize()) {
        Header(
            st.doc,
            title = chats.current()?.title ?: Chats.DEFAULT_TITLE,
            onMenu = { Diag.crumb("ui.drawer"); scope.launch { drawer.open() } },
            onSettings = { Diag.crumb("ui.settings.open"); vm.setSettings(true) },
            onReport = {
                Diag.crumb("ui.report")
                val f = vm.reportFile()
                FileShare.open(ctx, f.path)
            }
        )
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(st.messages, key = { it.id }) { m ->
                when (m) {
                    is Msg.User -> UserBubble(m.text)
                    is Msg.Voice -> VoiceBubble(m)
                    is Msg.Bot -> if (m.sys) SysLine(m.text) else BotBubble(
                        m.text,
                        onCopy = { vm.copyText(m.text) },
                        onShare = { vm.shareText(m.text) },
                        onListen = { vm.speak(m.text) },
                        onMore = { moreFor = m }
                    )
                    is Msg.FileMsg -> FileBubble(
                        m,
                        onOpen = { vm.openViewer(m.doc.path) },
                        onShare = { Diag.crumb("ui.file.share"); FileShare.open(ctx, m.doc.path) },
                        onDelete = { if (m.isOutput || m.isDownload) vm.deleteOutput(m.doc.path) },
                        onRename = { renamingFile = m }
                    )
                    is Msg.Ask -> AskBlock(m, onPick = { id -> vm.onOption(m.id, id) },
                        onUndo = { vm.undoAsk(m.id) })
                    is Msg.Typing -> TypingBubble()
                    is Msg.Dl -> DlBubble(m, onPause = { vm.pauseDownload(m.jobId) },
                        onResume = { vm.resumeDownload(m.jobId) })
                    is Msg.Img -> ImgBubble(m)
                    is Msg.Slider -> SliderBlock(
                        m,
                        onPreview = { v -> vm.shadowPreview(m.id, v) },
                        onApply = { v -> vm.shadowApply(m.id, v) },
                        onCancel = { vm.shadowCancel(m.id) }
                    )
                }
            }
            if (st.busy != null) {
                item("busy") { BusyRow(st.busy!!) }
            }
        }
        val pv = st.preview
        if (pv != null) {
            val warm by vm.warm.collectAsState()
            PreviewDialog(pv, warm, onYes = { vm.confirmFilter() }, onNo = { vm.cancelFilter() })
        }
        moreFor?.let { b ->
            AlertDialog(
                onDismissRequest = { moreFor = null },
                confirmButton = { TextButton(onClick = { moreFor = null }) { Text("إغلاق", color = Muted) } },
                title = { Text("خيارات الرد", color = Ink, fontSize = 16.sp) },
                text = {
                    Column {
                        TextButton(onClick = { moreFor = null; vm.regenerate() }) {
                            Text("إعادة توليد", color = Ink, fontSize = 14.sp)
                        }
                        TextButton(onClick = { moreFor = null; vm.deleteMessage(b.id) }) {
                            Text("حذف من الشات", color = Accent, fontSize = 14.sp)
                        }
                    }
                }
            )
        }
        renamingFile?.let { f ->
            var name by remember(f.doc.path) { mutableStateOf(f.doc.name) }
            AlertDialog(
                onDismissRequest = { renamingFile = null },
                confirmButton = {
                    TextButton(onClick = { vm.renameFile(f.id, name.trim()); renamingFile = null }) {
                        Text("احفظ", color = Accent)
                    }
                },
                dismissButton = { TextButton(onClick = { renamingFile = null }) { Text("إلغاء", color = Muted) } },
                title = { Text("اسم الملف", color = Ink, fontSize = 16.sp) },
                text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) }
            )
        }
        val lib = libAsk
        if (lib != null) {
            var text by remember(lib) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { libAsk = null },
                confirmButton = {
                    TextButton(onClick = {
                        when (lib) {
                            "split" -> vm.splitPdf(text)
                            "order" -> vm.reorderPages(text)
                            "del" -> vm.deletePages(text)
                            "whiten" -> vm.whitenPreview(
                                when (text.trim()) {
                                    "خفيف" -> Whiten.LIGHT
                                    "قوي" -> Whiten.STRONG
                                    else -> Whiten.MEDIUM
                                }
                            )
                        }
                        libAsk = null
                    }) { Text("نفّذ", color = Accent) }
                },
                dismissButton = { TextButton(onClick = { libAsk = null }) { Text("إلغاء", color = Muted) } },
                title = {
                    Text(
                        when (lib) {
                            "split" -> "تقسيم: أنهي صفحات؟"
                            "order" -> "الترتيب الجديد للصفحات"
                            "whiten" -> "التبييض: خفيف / متوسط / قوي"
                            else -> "حذف: أنهي صفحات؟"
                        }, color = Ink, fontSize = 16.sp
                    )
                },
                text = {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it }, singleLine = true,
                        placeholder = { Text(
                            when (lib) {
                                "order" -> "3,1,2"
                                "whiten" -> "متوسط"
                                else -> "1-3,5"
                            }, fontSize = 14.sp) }
                    )
                }
            )
        }
        InputBar(
            input = input,
            onInput = { input = it },
            onSend = { vm.send(input); input = "" },
            onOpen = { picker.launch(arrayOf("application/pdf")) },
            onVoice = { f, ms, amps -> vm.askVoiceFile(f, ms, amps) }
        )
    }
    }
}

@Composable
private fun Header(doc: DocRef?, title: String, onMenu: () -> Unit, onSettings: () -> Unit,
                   onReport: () -> Unit = {}) {
    val ctx = LocalContext.current
    Surface(color = Surface2, shadowElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onMenu) { Text("☰", color = Accent, fontSize = 20.sp) }
            Column(Modifier.weight(1f)) {
                Text("سشات", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text(
                    doc?.let { "${it.name} · ${it.pages} صفحة" } ?: "$title · مفيش ملف مفتوح",
                    fontSize = 13.sp, color = Muted, maxLines = 1
                )
            }
            TextButton(onClick = onSettings) { Text("⚙", color = Accent, fontSize = 18.sp) }
            TextButton(onClick = onReport) { Text("تقرير", color = Accent, fontSize = 13.sp) }
        }
    }
}

/** أدوات الملف، جوه المستعرض: تقسيم، ترتيب، تدوير، حذف صفحات، صور PNG، والفلاتر */
@Composable
internal fun LibraryBar(
    onSplit: () -> Unit,
    onReorder: () -> Unit,
    onRotate: () -> Unit,
    onDeletePages: () -> Unit,
    onToImages: () -> Unit,
    onFilters: () -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        listOf(
            "تقسيم" to onSplit, "ترتيب" to onReorder, "تدوير ٩٠°" to onRotate,
            "حذف صفحة" to onDeletePages, "صور PNG" to onToImages, "الفلاتر" to onFilters
        ).forEach { (label, action) ->
            Box(
                Modifier.padding(end = 6.dp)
                    .background(Surface2, RoundedCornerShape(16.dp))
                    .clickable { action() }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) { Text(label, color = Ink, fontSize = 13.sp) }
        }
    }
}

/** What the results take on disk, and the one button that empties them. */
@Composable
internal fun StorageRow(sizeBytes: Long, capBytes: Long, onClear: () -> Unit) {
    Column {
        Text(
            "النتائج واخدة ${bytes(sizeBytes)} من ${bytes(capBytes)} " +
                "(آخر نتيجتين لكل ملف).",
            color = Ink, fontSize = 13.sp
        )
        TextButton(onClick = onClear) { Text("امسح النتائج القديمة", color = Accent, fontSize = 13.sp) }
        Text("الأصل مش بيتشال أبداً، وأي ملف شاركته أو صدّرته بره التطبيق مسؤوليتك.",
            color = Muted, fontSize = 12.sp)
    }
}

/** one chip per provider, the one that answers in copper, a tick on the ones that hold a key */
@Composable
internal fun ProviderChips(
    list: List<Providers.P>,
    active: Providers.P,
    hasKey: (Providers.P) -> Boolean,
    onPick: (Providers.P) -> Unit
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        list.forEach { pr ->
            val on = pr.id == active.id
            val has = hasKey(pr)
            Box(
                Modifier.padding(end = 6.dp)
                    .background(if (on) Accent else Surface2, RoundedCornerShape(16.dp))
                    .clickable { onPick(pr) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    pr.label + if (has) " ✓" else "",
                    color = if (on) Color.White else Ink, fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun SettingsDialog(vm: ChatViewModel) {
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(vm.currentModel()) }
    var prov by remember { mutableStateOf(vm.activeProvider()) }
    val mcp by vm.mcp.collectAsState()
    val ctx2 = LocalContext.current
    AlertDialog(
        onDismissRequest = { vm.setSettings(false) },
        confirmButton = {
            TextButton(onClick = { vm.saveSettings(key, model) }) { Text("احفظ واختبر") }
        },
        dismissButton = { TextButton(onClick = { vm.setSettings(false) }) { Text("إلغاء") } },
        title = { Text("الإعدادات", color = Ink) },
        text = {
            Column {
                var resSize by remember { mutableStateOf(vm.resultsSize()) }
                var capBytes by remember { mutableStateOf(vm.appCapBytes()) }
                Text("المساحة المسموحة للتطبيق", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("أقصى مساحة ياخدها التطبيق من جهازك. لما يقرب يخلص، بمسح أقدم النتائج ويقولك.",
                    color = Muted, fontSize = 12.sp)
                SpaceChips(capBytes) { b -> capBytes = b; vm.setAppCapBytes(b) }
                Spacer(Modifier.height(6.dp))
                StorageRow(resSize, capBytes) {
                    val n = vm.clearResults()
                    resSize = vm.resultsSize()
                    android.widget.Toast.makeText(ctx2, "اتشال $n ملف نتيجة", android.widget.Toast.LENGTH_SHORT).show()
                }
                Spacer(Modifier.height(10.dp))
                Text("مين يرد عليك؟", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("المفتاح بيتحفظ مشفّر على الجهاز، ومش بيتبعت لأي حتة غير صاحب الخدمة نفسه. " +
                    "لو الخدمة اللي شغالة قالت «طلبات كتير»، سشات بيحوّل لواحدة تانية عندها مفتاح ويقولك.",
                    color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ProviderChips(vm.providers(), prov, { vm.providerHasKey(it) }) { pr ->
                    vm.setProvider(pr); prov = pr; key = ""
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = key, onValueChange = { key = it },
                    label = { Text("مفتاح " + prov.label + " (سيبه فاضي لو مش عايز تغيّره)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                Spacer(Modifier.height(6.dp))
                // المفتاح بلا كتابة: افتح صفحة المفاتيح، وبعد ما ترجع التطبيق بيقرا الحافظة
                var clipKey by remember { mutableStateOf<String?>(null) }
                fun readClipboard() {
                    val cm = ctx2.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as? android.content.ClipboardManager
                    val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.text?.toString()?.trim()
                    clipKey = if (text != null && text.isNotEmpty()) text else null
                }
                androidx.compose.runtime.LaunchedEffect(prov) { readClipboard() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            try {
                                ctx2.startActivity(android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://aistudio.google.com/apikey")
                                ))
                                Diag.crumb("key.browser")
                            } catch (e: Throwable) {
                                Diag.log("key.browser.fail", "type" to e.javaClass.simpleName)
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                        border = BorderStroke(1.dp, Ink)
                    ) { Text("اعمل مفتاح", fontSize = 13.sp) }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { readClipboard(); clipKey?.let { vm.keyFromClipboard(it, prov) } },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                        border = BorderStroke(1.dp, Ink)
                    ) { Text("الصق المفتاح", fontSize = 13.sp) }
                }
                val ck = clipKey
                if (ck != null && ck.length > 12) {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("حط المفتاح ده؟ ${Providers.tail(ck)}", color = Ink, fontSize = 13.sp,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.keyFromClipboard(ck, prov); clipKey = null }) {
                            Text("احفظ", color = Accent, fontSize = 13.sp)
                        }
                        TextButton(onClick = { clipKey = null }) {
                            Text("لا", color = Muted, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("النسخ الاحتياطي", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("الشاتات والجروبات والذاكرة على درايف حسابك (مساحة التطبيق المخفية). " +
                    "الملفات نفسها بتفضل على الجهاز.", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { },
                        enabled = Backup.configured(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                        border = BorderStroke(1.dp, Ink)
                    ) { Text("الدخول بحساب جوجل", fontSize = 13.sp) }
                    Spacer(Modifier.width(8.dp))
                    Text(Backup.summary(ctx2), color = Muted, fontSize = 11.sp,
                        modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("سجل التشخيص", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text(bytes(vm.logSize()), color = Muted, fontSize = 12.sp)
                }
                Row {
                    TextButton(onClick = {
                        val f = vm.reportFile()
                        FileShare.open(ctx2, f.path)
                    }) { Text("تقرير كامل", color = Accent, fontSize = 13.sp) }
                    TextButton(onClick = { vm.clearLog() }) { Text("امسح السجل", color = Muted, fontSize = 13.sp) }
                }
                Spacer(Modifier.height(12.dp))
                var memOn by remember { mutableStateOf(vm.memoryEnabled()) }
                var memNotes by remember { mutableStateOf(vm.memoryNotes()) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("ذاكرة سشات", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(
                        checked = memOn,
                        onCheckedChange = { memOn = it; vm.setMemoryEnabled(it) },
                        colors = androidx.compose.material3.SwitchDefaults.colors(
                            checkedThumbColor = Color.White, checkedTrackColor = Accent,
                            uncheckedThumbColor = Muted, uncheckedTrackColor = Surface2
                        )
                    )
                }
                Text("سطور قصيرة عنك بتتعلّمها من المحادثات، على الجهاز، وبتتراجع لوحدها.",
                    color = Muted, fontSize = 12.sp)
                if (memNotes.isEmpty()) {
                    Text("لسه مفيش حاجة محفوظة.", color = Muted, fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 6.dp))
                } else {
                    val fmt = remember { java.text.SimpleDateFormat("d MMM", java.util.Locale("ar", "EG")) }
                    Column(Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(rememberScrollState())) {
                        memNotes.forEach { n ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(n.text, color = Ink, fontSize = 13.sp)
                                    val used = if (n.lastUsed > 0) " · اتستخدمت ${fmt.format(java.util.Date(n.lastUsed))}" else ""
                                    Text(n.kind + " · " + fmt.format(java.util.Date(n.at)) + used,
                                        color = Muted, fontSize = 11.sp)
                                }
                                Text("✕", color = Muted, fontSize = 14.sp,
                                    modifier = Modifier.clickable {
                                        vm.memoryForget(n.id); memNotes = vm.memoryNotes()
                                    }.padding(horizontal = 8.dp))
                            }
                        }
                    }
                }
                Row {
                    TextButton(onClick = { vm.reviewMemoryNow() }) {
                        Text("راجع الذاكرة الآن", color = Accent, fontSize = 13.sp)
                    }
                    TextButton(onClick = { vm.memoryForgetAll(); memNotes = vm.memoryNotes() }) {
                        Text("امسح الكل", color = Muted, fontSize = 13.sp)
                    }
                }
                // مفيش اختيار موديل: التطبيق بيختار أسرع موديل متاح لوحده
                Spacer(Modifier.height(12.dp))
                Text("سيرفر محلي للوكلاء (MCP)", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    "بيشتغل على 127.0.0.1 بس، ومقفول لحد ما تفتحه، وبيقفل أول ما تسيب التطبيق. " +
                    "أي تطبيق تاني على التليفون يقدر يوصل للبورت، فالتوكن هو الباب.",
                    color = Muted, fontSize = 12.sp
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { vm.mcpToggle(!mcp.running) }) {
                        Text(if (mcp.running) "اقفل السيرفر" else "افتح السيرفر", fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (mcp.running) "شغال" else "مقفول", color = if (mcp.running) Accent else Muted, fontSize = 13.sp)
                }
                if (mcp.running) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("البورت: ${mcp.port}", color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            val cm = ctx2.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("port", "${mcp.port}"))
                        }) { Text("انسخ", color = Accent, fontSize = 13.sp) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("التوكن: ${mcp.token.take(10)}…", color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            val cm = ctx2.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("token", mcp.token))
                        }) { Text("انسخ", color = Accent, fontSize = 13.sp) }
                    }
                    Text(
                        "أي agent: GET http://127.0.0.1:${mcp.port}/status\n" +
                        "مع الهيدر: Authorization: Bearer <التوكن>\n" +
                        "وفيه /pages و /preview?page=0 — قراءة بس، وبيقرا الملف المفتوح في التطبيق.",
                        color = Muted, fontSize = 12.sp
                    )
                }
            }
        }
    )
}

@Composable
internal fun UserBubble(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Box(
            Modifier
                .background(UserBubble, RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) { Text(text, color = Color.White, fontSize = 16.sp) }
    }
}

@Composable
internal fun BotBubble(
    text: String,
    onCopy: () -> Unit = {},
    onShare: () -> Unit = {},
    onListen: () -> Unit = {},
    onMore: () -> Unit = {},
    showActions: Boolean = true
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text(md(text), color = Ink, fontSize = 16.sp, lineHeight = 24.sp)
        if (showActions) {
            Spacer(Modifier.height(6.dp))
            ReplyActions(onCopy = onCopy, onShare = onShare, onListen = onListen, onMore = onMore)
        }
    }
}

/** bold inside a line: the only markdown the answers use */
private fun md(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val start = text.indexOf("**", i)
        if (start < 0) { append(text.substring(i)); break }
        append(text.substring(i, start))
        val end = text.indexOf("**", start + 2)
        if (end < 0) { append(text.substring(start)); break }
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.substring(start + 2, end)) }
        i = end + 2
    }
}

/** the small grey row under every answer: copy, the two votes, listen, share, more */
@Composable
internal fun ReplyActions(
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onListen: () -> Unit,
    onMore: () -> Unit,
    onUp: () -> Unit = {},
    onDown: () -> Unit = {}
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ActionGlyph(Glyph.COPY, onCopy)
        ActionGlyph(Glyph.UP, onUp)
        ActionGlyph(Glyph.DOWN, onDown)
        ActionGlyph(Glyph.SPEAKER, onListen)
        ActionGlyph(Glyph.SHARE, onShare)
        ActionGlyph(Glyph.MORE, onMore)
    }
}

internal enum class Glyph { COPY, UP, DOWN, SPEAKER, SHARE, MORE }

/** 20dp of line inside a 40dp tap target, all in one grey */
@Composable
internal fun ActionGlyph(kind: Glyph, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(20.dp)) {
            val w = size.width
            val h = size.height
            val stroke = w * 0.085f
            when (kind) {
                Glyph.COPY -> {
                    drawRoundRect(Muted, Offset(w * 0.28f, h * 0.18f), Size(w * 0.46f, h * 0.56f),
                        CornerRadius(w * 0.08f), style = Stroke(stroke))
                    drawRoundRect(Muted, Offset(w * 0.42f, h * 0.34f), Size(w * 0.34f, h * 0.48f),
                        CornerRadius(w * 0.08f), style = Stroke(stroke))
                }
                Glyph.UP -> {
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(w * 0.5f, h * 0.2f); lineTo(w * 0.82f, h * 0.62f); lineTo(w * 0.18f, h * 0.62f); close()
                    }
                    drawPath(path, Muted, style = Stroke(stroke))
                }
                Glyph.DOWN -> {
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(w * 0.5f, h * 0.8f); lineTo(w * 0.82f, h * 0.38f); lineTo(w * 0.18f, h * 0.38f); close()
                    }
                    drawPath(path, Muted, style = Stroke(stroke))
                }
                Glyph.SPEAKER -> {
                    val body = androidx.compose.ui.graphics.Path().apply {
                        moveTo(w * 0.10f, h * 0.40f); lineTo(w * 0.26f, h * 0.40f)
                        lineTo(w * 0.46f, h * 0.20f); lineTo(w * 0.46f, h * 0.80f)
                        lineTo(w * 0.26f, h * 0.60f); lineTo(w * 0.10f, h * 0.60f); close()
                    }
                    drawPath(body, Muted, style = Stroke(stroke))
                    drawArc(Muted, startAngle = -52f, sweepAngle = 104f, useCenter = false,
                        topLeft = Offset(w * 0.44f, h * 0.32f), size = Size(w * 0.24f, h * 0.36f),
                        style = Stroke(stroke * 0.9f))
                    drawArc(Muted, startAngle = -52f, sweepAngle = 104f, useCenter = false,
                        topLeft = Offset(w * 0.44f, h * 0.18f), size = Size(w * 0.44f, h * 0.64f),
                        style = Stroke(stroke * 0.9f))
                }
                Glyph.SHARE -> {
                    drawLine(Muted, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.74f, h * 0.24f), strokeWidth = stroke)
                    drawLine(Muted, Offset(w * 0.44f, h * 0.24f), Offset(w * 0.74f, h * 0.24f), strokeWidth = stroke)
                    drawLine(Muted, Offset(w * 0.74f, h * 0.24f), Offset(w * 0.74f, h * 0.54f), strokeWidth = stroke)
                }
                Glyph.MORE -> {
                    for (i in 0 until 3) drawCircle(Muted, radius = w * 0.07f,
                        center = Offset(w * (0.24f + i * 0.26f), h * 0.5f))
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun FileBubble(
    m: Msg.FileMsg,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit = {},
    onRename: () -> Unit = {}
) {
    val k = kindOf(m.doc.name)
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .background(Surface2, RoundedCornerShape(22.dp))
                    .combinedClickable(enabled = !m.removed, onClick = { onOpen() }, onLongClick = { menu = true })
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(26.dp).background(k.color, RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center
                ) { Text(k.label, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.width(8.dp))
                Text(
                    "\u200F" + m.doc.name,
                    color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // السهم معناه: الشريحة بتفتح الملف — مرسوم، وبيتّجه شمال في العربي
                Canvas(Modifier.padding(start = 4.dp, end = 8.dp).size(10.dp)) {
                    val w = size.width
                    val h = size.height
                    val st = w * 0.16f
                    drawLine(Muted, Offset(w * 0.72f, h * 0.14f), Offset(w * 0.26f, h * 0.5f), strokeWidth = st)
                    drawLine(Muted, Offset(w * 0.26f, h * 0.5f), Offset(w * 0.72f, h * 0.86f), strokeWidth = st)
                }
                Box {
                    Text("", modifier = Modifier.size(0.dp))
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("فتح", fontSize = 13.sp) },
                            onClick = { menu = false; onOpen() })
                        DropdownMenuItem(text = { Text("مشاركة", fontSize = 13.sp) },
                            onClick = { menu = false; onShare() })
                        DropdownMenuItem(text = { Text("تغيير الاسم", fontSize = 13.sp) },
                            onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("حذف", fontSize = 13.sp) },
                            onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
    }
}

/**
 * فقاعة تسجيل: موجة حقيقية من عينات الصوت، زرار تشغيل، المدة، والتلوين بيتقدّم مع التشغيل.
 * الضغط على أي نقطة في الموجة بيشغّل من النقطة دي.
 */
@Composable
internal fun VoiceBubble(m: Msg.Voice) {
    var playing by remember { mutableStateOf(false) }
    var posMs by remember { mutableStateOf(0L) }
    var total by remember { mutableStateOf(m.ms) }
    val player = remember { try { android.media.MediaPlayer() } catch (e: Throwable) { null } }
    DisposableEffect(m.path) {
        try {
            player?.setDataSource(m.path)
            player?.prepare()
            if (total <= 0L) total = player?.duration?.toLong() ?: 0L
        } catch (_: Throwable) { }
        onDispose {
            try { player?.release() } catch (_: Throwable) { }
        }
    }
    LaunchedEffect(playing) {
        while (playing) {
            posMs = try { player?.currentPosition?.toLong() ?: 0L } catch (_: Throwable) { 0L }
            if (!playing) break
            kotlinx.coroutines.delay(80)
        }
    }
    VoiceView(
        amps = m.amps, totalMs = total, posMs = posMs, playing = playing,
        onPlayPause = {
            try {
                if (playing) { player?.pause(); playing = false } else { player?.start(); playing = true }
            } catch (_: Throwable) { }
        },
        onSeek = { fraction ->
            try {
                player?.seekTo((total * fraction).toInt())
                posMs = (total * fraction).toLong()
            } catch (_: Throwable) { }
        }
    )
}

/** الفقاعة نفسها من غير مشغّل: موجة، زرار، مدة، وتلوين بيتقدّم */
@Composable
internal fun VoiceView(
    amps: List<Int>,
    totalMs: Long,
    posMs: Long,
    playing: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (Float) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.End
    ) {
        Row(
            Modifier.background(UserBubble, RoundedCornerShape(20.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(34.dp).background(Color.White.copy(alpha = 0.22f), CircleShape)
                    .clickable { onPlayPause() },
                contentAlignment = Alignment.Center
            ) { Text(if (playing) "❚❚" else "▶", color = Color.White, fontSize = 13.sp) }
            Spacer(Modifier.width(8.dp))
            Canvas(
                Modifier.width(150.dp).height(30.dp).pointerInput(amps, totalMs) {
                    detectTapGestures { off ->
                        if (totalMs > 0) onSeek((off.x / size.width).coerceIn(0f, 1f))
                    }
                }
            ) {
                val n = if (amps.isEmpty()) 40 else amps.size
                val max = (amps.maxOrNull() ?: 1).coerceAtLeast(1)
                val w = size.width
                val h = size.height
                val step = w / n
                val done = if (totalMs > 0) (posMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
                for (i in 0 until n) {
                    val v = if (amps.isEmpty()) 0.25f
                    else (amps[i * amps.size / n].toFloat() / max).coerceIn(0.08f, 1f)
                    val bh = h * v
                    val x = i * step + step * 0.25f
                    val played = (i.toFloat() / n) <= done
                    drawRoundRect(
                        color = if (played) Color.White else Color.White.copy(alpha = 0.45f),
                        topLeft = Offset(x, (h - bh) / 2f),
                        size = Size(step * 0.5f, bh),
                        cornerRadius = CornerRadius(step * 0.25f)
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(clock(if (totalMs > 0) totalMs else 0L), color = Color.White, fontSize = 12.sp)
        }
    }
}

/** 0:07 */
internal fun clock(ms: Long): String {
    val s = (ms / 1000).toInt()
    return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
}

/** سطر التطبيق: نتيجة فعل أو حالة — أخضر صغير، من غير فقاعة */
@Composable
internal fun SysLine(text: String) {
    // Start في RTL يعني اليمين: السطر الأخضر بيتزح ناحية اليمين
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Start) {
        Text(text, color = SysGreen, fontSize = 13.sp, lineHeight = 19.sp,
            textAlign = TextAlign.Start)
    }
}

/** the quiet line that says the file arrived, under its chip */
@Composable
internal fun UploadLine(text: String = "تم رفع الملف بنجاح ✓") {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Start) {
        Text(text, color = Muted, fontSize = 12.sp, textAlign = TextAlign.Start)
    }
}

@Composable
private fun ImgBubble(m: Msg.Img) {
    val bmp by produceState<Bitmap?>(initialValue = null, m.path) {
        value = withContext(Dispatchers.IO) { ShadowOp.decode(m.path) }
    }
    DisposableEffect(m.path) { onDispose { bmp?.recycle() } }
    val frame = bmp
    Column(Modifier.fillMaxWidth()) {
        Text(m.caption, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp, bottom = 4.dp))
        if (frame != null) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = m.caption,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            )
        } else {
            Box(
                Modifier.fillMaxWidth().height(120.dp).background(Surface2, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) { Text("الصورة مش موجودة", color = Muted, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun SliderBlock(m: Msg.Slider, onPreview: (Int) -> Unit, onApply: (Int) -> Unit, onCancel: () -> Unit) {
    var v by remember(m.id) { mutableStateOf(m.initial.toFloat()) }
    Column(Modifier.fillMaxWidth()) {
        BotBubble(m.text)
        Spacer(Modifier.height(6.dp))
        Column(
            Modifier.fillMaxWidth().background(Surface2, RoundedCornerShape(12.dp)).padding(12.dp)
        ) {
            // no early return here: a return in the middle of a composable leaves the composer's
            // groups unbalanced, and that is the crash that came back on "apply"
            if (m.done) {
                Text("✓ الدرجة ${m.chosen}", color = Accent, fontSize = 14.sp)
            } else {
                Text("الدرجة: ${v.toInt()}", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Slider(
                    value = v,
                    onValueChange = { v = it },
                    valueRange = m.min.toFloat()..m.max.toFloat(),
                    steps = (m.max - m.min - 1).coerceAtLeast(0)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${m.min} · أخف", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.width(8.dp))
                    Text("أقوى · ${m.max}", color = Muted, fontSize = 12.sp)
                }
                Row {
                    TextButton(onClick = { onPreview(v.toInt()) }) { Text("معاينة", color = Accent, fontSize = 14.sp) }
                    TextButton(onClick = { onApply(v.toInt()) }) { Text("طبّق على كل الصفحات", color = Accent, fontSize = 14.sp) }
                    TextButton(onClick = onCancel) { Text("إلغاء", color = Muted, fontSize = 14.sp) }
                }
            }
        }
    }
}

/**
 * The approval step: one page, before and after, side by side, before anything runs on the whole
 * file. This is the only place in the app that shows a page.
 */
@Composable
internal fun PreviewDialog(
    p: PreviewAsk,
    warm: Pair<Int, Int> = 0 to 0,
    onYes: () -> Unit,
    onNo: () -> Unit
) {
    Dialog(onDismissRequest = onNo, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ComparePreview(p, onYes, onNo, warm = warm)
    }
}

/**
 * The approval step, full screen: one page, before and after at the same spot, with a line you drag
 * to reveal one over the other. This is the only place in the app that shows a page.
 */
@Composable
internal fun ComparePreview(p: PreviewAsk, onYes: () -> Unit, onNo: () -> Unit,
                            load: (String) -> Bitmap? = { ShadowOp.decode(it) },
                            warm: Pair<Int, Int> = 0 to 0) {
    val before = remember(p.beforePath) { try { load(p.beforePath) } catch (e: Throwable) { null } }
    val after = remember(p.afterPath) { try { load(p.afterPath) } catch (e: Throwable) { null } }
    var cut by remember { mutableStateOf(0.5f) }
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Text("قبل التنفيذ على ${p.pages} صفحة", color = Ink, fontSize = 18.sp)
            Text(
                "صفحة ${p.pageNo} من ${p.pages} بالفلتر «${p.filterName}». اسحب الخط تشوف قبل وبعد " +
                    "في نفس المكان، وبإصبعين تزوّم.",
                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
            )
            // the picture area is direction-neutral: before on the left, after on the right
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                BoxWithConstraints(
                    Modifier.fillMaxWidth().weight(1f).clipToBounds()
                        .background(Surface2, RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var pinch = false
                                do {
                                    val event = awaitPointerEvent()
                                    val down = event.changes.count { it.pressed }
                                    if (down >= 2) {
                                        pinch = true
                                        val z = event.calculateZoom()
                                        if (z != 1f) {
                                            zoom = (zoom * z).coerceIn(1f, 5f)
                                            event.changes.forEach { it.consume() }
                                        }
                                        val move = event.calculatePan()
                                        if (move != Offset.Zero) {
                                            pan = clampPan(pan + move, zoom, size)
                                            event.changes.forEach { it.consume() }
                                        }
                                    } else if (!pinch) {
                                        val dx = event.changes.firstOrNull()?.positionChange()?.x ?: 0f
                                        if (dx != 0f) {
                                            cut = (cut + dx / size.width).coerceIn(0f, 1f)
                                            event.changes.forEach { it.consume() }
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                ) {
                    val w = maxWidth
                    val h = maxHeight
                    Canvas(Modifier.fillMaxSize()) {
                        val a = after
                        val b = before
                        val iw = (a ?: b)?.width ?: 0
                        val ih = (a ?: b)?.height ?: 0
                        if (iw <= 0 || ih <= 0) return@Canvas
                        val scale = minOf(size.width / iw, size.height / ih) * zoom
                        val dw = (iw * scale).roundToInt()
                        val dh = (ih * scale).roundToInt()
                        val dx = ((size.width - dw) / 2f + pan.x).roundToInt()
                        val dy = ((size.height - dh) / 2f + pan.y).roundToInt()
                        if (a != null) {
                            drawImage(a.asImageBitmap(), IntOffset.Zero, IntSize(a.width, a.height),
                                IntOffset(dx, dy), IntSize(dw, dh), filterQuality = FilterQuality.Medium)
                        }
                        if (b != null) {
                            // before is revealed on the left of the line
                            clipRect(right = size.width * cut) {
                                drawImage(b.asImageBitmap(), IntOffset.Zero, IntSize(b.width, b.height),
                                    IntOffset(dx, dy), IntSize(dw, dh), filterQuality = FilterQuality.Medium)
                            }
                        }
                    }
                    Box(Modifier.align(Alignment.CenterStart).offset(x = w * cut - 1.dp).width(2.dp).fillMaxHeight().background(Accent))
                    Box(
                        Modifier.align(Alignment.CenterStart).offset(x = w * cut - 18.dp).size(36.dp)
                            .clip(CircleShape).background(Accent),
                        contentAlignment = Alignment.Center
                    ) { Text("⇔", color = Color.White, fontSize = 18.sp) }
                    Text("قبل", color = Ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
                    Text("بعد", color = Ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
            }
            val note = p.spaceNote
            if (note != null) {
                Text(note, color = Accent, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            }
            Text(
                "اتغيّر ${String.format(java.util.Locale.US, "%.1f", p.changedPct)}٪ من بكسلات الصفحة.",
                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onNo) { Text("لأ، تراجع", color = Muted, fontSize = 16.sp) }
                Spacer(Modifier.width(8.dp))
                val ready = warm.second > 0 && warm.first >= warm.second
                val label = when {
                    ready -> "أيوة، نفّذ على ${p.pages} صفحة — جاهز"
                    warm.second > 0 -> "أيوة، نفّذ على ${p.pages} صفحة — خلص ${warm.first} من ${warm.second}"
                    else -> "أيوة، نفّذ على ${p.pages} صفحة"
                }
                FilledTonalButton(onClick = onYes) { Text(label, color = Ink, fontSize = 16.sp) }
            }
        }
    }
}

/** Keeps a zoomed page inside its frame: no panning into empty space. */
private fun clampPan(o: Offset, scale: Float, size: IntSize): Offset {
    if (scale <= 1.01f) return Offset.Zero
    val maxX = size.width * (scale - 1f) / 2f
    val maxY = size.height * (scale - 1f) / 2f
    return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
}

/** The one progress line: a spinner and "بنضّف صفحة ٣ من ٨٠ — تحسين". */
@Composable
internal fun BusyRow(text: String) {
    // مفيش كلام عن الحالة: ثلاث نقط بتتحرك، وبس
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Accent)
    }
}

@Composable
internal fun AskBlock(m: Msg.Ask, onPick: (String) -> Unit, onUndo: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth()) {
        BotBubble(m.text, showActions = false)
        Spacer(Modifier.height(6.dp))
        if (m.answered != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                Text("✓ ${m.answerLabel ?: ""}", color = Accent, fontSize = 14.sp)
                if (m.undoable && onUndo != null) {
                    TextButton(onClick = onUndo) { Text("↩ تراجع", color = Blue, fontSize = 14.sp) }
                }
            }
        } else {
            when (m.present) {
                Present.BUTTONS -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    m.options.forEachIndexed { i, o ->
                        val first = i == 0
                        val body: @Composable () -> Unit = {
                            Column(Modifier.fillMaxWidth()) {
                                Text(o.label, color = if (first) Color.White else Ink, fontSize = 16.sp)
                                if (o.desc != null) Text(o.desc!!,
                                    color = if (first) Color.White.copy(alpha = 0.85f) else Muted, fontSize = 13.sp)
                                if (o.note != null) Text(o.note!!,
                                    color = if (first) Color.White.copy(alpha = 0.85f) else Muted, fontSize = 12.sp)
                            }
                        }
                        if (first) {
                            Button(
                                onClick = { onPick(o.id) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Accent, contentColor = Color.White),
                                shape = RoundedCornerShape(12.dp)
                            ) { body() }
                        } else {
                            OutlinedButton(
                                onClick = { onPick(o.id) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                                border = BorderStroke(1.dp, Ink),
                                shape = RoundedCornerShape(12.dp)
                            ) { body() }
                        }
                    }
                }
                Present.RADIO -> Column {
                    m.options.forEachIndexed { i, o ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(o.id) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = false, onClick = { onPick(o.id) })
                            Column(Modifier.weight(1f)) {
                                Text("${i + 1}. ${o.label}", color = Ink, fontSize = 16.sp)
                                if (o.desc != null) Text(o.desc!!, color = Muted, fontSize = 13.sp)
                                if (o.note != null) Text(o.note!!, color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
                Present.LIST -> Column {
                    m.options.forEachIndexed { i, o ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(o.id) }
                                .background(Surface2, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${i + 1}", color = Accent, fontSize = 14.sp, modifier = Modifier.width(20.dp))
                            Column(Modifier.weight(1f)) {
                                Text(o.label, color = Ink, fontSize = 16.sp)
                                if (o.desc != null) Text(o.desc!!, color = Muted, fontSize = 13.sp)
                                if (o.note != null) Text(o.note!!, color = Muted, fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
                Present.NUMBERED -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    m.options.forEachIndexed { i, o ->
                        Text("${i + 1}. ${o.label}", color = Ink, fontSize = 16.sp,
                            modifier = Modifier.fillMaxWidth().clickable { onPick(o.id) }.padding(vertical = 4.dp))
                    }
                }
            }
            Text("تقدر تكتب الرقم بدل ما تدوس.", color = Muted, fontSize = 12.sp,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp))
        }
    }
}

@Composable
internal fun InputBar(
    input: String,
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    onOpen: () -> Unit,
    onVoice: (File, Long, List<Int>) -> Unit
) {
    val ctx = LocalContext.current
    var recording by remember { mutableStateOf(false) }
    var seconds by remember { mutableStateOf(0) }
    var denyNote by remember { mutableStateOf(false) }
    var liveAmps by remember { mutableStateOf<List<Int>>(emptyList()) }

    fun begin() {
        // الملف بيتحفظ في مجلد التطبيق عشان يفضل بعد الإغلاق
        val ok = Mic.start(ctx, File(ctx.filesDir, "audio"))
        recording = ok
        seconds = 0
        if (!ok) denyNote = true
        Diag.crumb("ui.mic.start", "ok" to ok)
    }

    fun finish() {
        val f = Mic.stop()
        val ms = Mic.durationMs()
        val amps = Mic.amplitudes()
        recording = false
        if (f != null) onVoice(f, ms, amps) else denyNote = true
    }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else { denyNote = true; Diag.crumb("ui.mic.denied") }
    }

    LaunchedEffect(recording) {
        while (recording) {
            seconds = Mic.seconds()
            liveAmps = Mic.amplitudes()
            kotlinx.coroutines.delay(100)
        }
    }

    InputBarView(
        input = input, onInput = onInput, onSend = onSend, onOpen = onOpen,
        recording = recording, seconds = seconds, denyNote = denyNote, liveAmps = liveAmps,
        onMic = {
            if (recording) finish()
            else perm.launch(android.Manifest.permission.RECORD_AUDIO)
        },
        onCancelRecording = { Mic.cancel(); recording = false }
    )
}

/** the bar itself, without the recorder: one pill, the mic and send on one side, the attach on the other */
@Composable
internal fun InputBarView(
    input: String,
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    onOpen: () -> Unit,
    recording: Boolean = false,
    seconds: Int = 0,
    denyNote: Boolean = false,
    onMic: () -> Unit = {},
    onCancelRecording: () -> Unit = {},
    liveAmps: List<Int> = emptyList()
) {
    Surface(color = Bg, shadowElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (denyNote) {
                Text(
                    "محتاج إذن المايك عشان تكلّمني. تقدر تفتحه من إعدادات التطبيق، أو تكتب طلبك عادي.",
                    color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            // الشريط طبقة فوق المربع: لما التسجيل يبدأ المربع بيفضل مكانه والشريط يغطيه
            Box(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Surface2, RoundedCornerShape(26.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = onInput,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    placeholder = { Text("اكتب أو اتكلم…", fontSize = 16.sp, color = Muted) },
                    maxLines = 4,
                    shape = RoundedCornerShape(22.dp),
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Surface2,
                        unfocusedContainerColor = Surface2
                    )
                )
                if (input.isNotBlank()) {
                    // زرار إرسال دايري بلون الهوية
                    Box(
                        Modifier.size(48.dp).background(Accent, CircleShape).clickable { onSend() },
                        contentAlignment = Alignment.Center
                    ) { Text("↑", color = Color.White, fontSize = 20.sp) }
                } else if (recording) {
                    IconButtonLike("■") { onMic() }
                } else {
                    Box(
                        Modifier.size(48.dp)
                            .background(Surface2, CircleShape)
                            .clickable { onMic() },
                        contentAlignment = Alignment.Center
                    ) { MicIcon() }
                }
                IconButtonLike("+") { onOpen() }
            }
            if (recording) {
                // موجة حيّة: طبقة فوق المربع، بتترسم من عيّنات المايك لحظة بلحظة، والأحدث على اليمين
                RecordingWave(
                    amps = liveAmps, seconds = seconds,
                    onCancel = onCancelRecording, onSend = onMic,
                    modifier = Modifier.matchParentSize()
                )
            }
            }
        }
    }
}

/** شريط التسجيل: طبقة رفيعة فوق مربع الكتابة — نقطة حمراء، المدة، الموجة الحيّة، إلغاء وإرسال */
@Composable
internal fun RecordingWave(
    amps: List<Int>,
    seconds: Int,
    onCancel: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(Surface2)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(9.dp).background(Accent, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(
            String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60),
            color = Ink, fontSize = 13.sp
        )
        Spacer(Modifier.width(10.dp))
        Waveform(amps, Modifier.weight(1f).height(26.dp))
        Spacer(Modifier.width(6.dp))
        TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
            Text("إلغاء", color = Muted, fontSize = 13.sp)
        }
        TextButton(onClick = onSend, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
            Text("إرسال", color = Accent, fontSize = 13.sp)
        }
    }
}

/** الموجة: كتلة واحدة متصلة — مسار واحد بأعمدة ملزوقة (مفيش فراغ)، والأحدث على اليمين */
@Composable
private fun Waveform(amps: List<Int>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val n = 60
        val tail = if (amps.size > n) amps.takeLast(n) else amps
        val peak = (tail.maxOrNull() ?: 1).coerceAtLeast(1)
        val step = size.width / n
        val mid = size.height / 2f
        val half = size.height / 2f

        fun value(i: Int): Float {
            val idx = tail.size - 1 - i          // i = 0 هو الأحدث
            if (idx < 0) return 0.08f
            return (tail[idx].toFloat() / peak).coerceIn(0.08f, 1f)
        }

        val path = Path()
        // الحافة العليا: من اليمين للشمال، أعلى كل عمود مسطّح وعرضه = المسافة بينه وبين اللي جنبه
        for (i in 0 until n) {
            val right = size.width - i * step
            val left = right - step
            val y = mid - half * value(i)
            if (i == 0) path.moveTo(right, y) else path.lineTo(right, y)
            path.lineTo(left, y)
        }
        // الحافة السفلية: راجع من الشمال لليمين
        for (i in n - 1 downTo 0) {
            val right = size.width - i * step
            val left = right - step
            val y = mid + half * value(i)
            path.lineTo(left, y)
            path.lineTo(right, y)
        }
        path.close()
        drawPath(path, Accent)
    }
}

/** the microphone, drawn: the same shape whatever the phone's emoji font does */
@Composable
private fun MicIcon() {
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.11f
        // the capsule
        drawRoundRect(
            color = Ink,
            topLeft = Offset(w * 0.34f, h * 0.08f),
            size = Size(w * 0.32f, h * 0.5f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
            style = Stroke(width = stroke)
        )
        // the cradle
        drawArc(
            color = Ink, startAngle = 0f, sweepAngle = 180f, useCenter = false,
            topLeft = Offset(w * 0.18f, h * 0.26f), size = Size(w * 0.64f, h * 0.44f),
            style = Stroke(width = stroke)
        )
        // the stand
        drawLine(Ink, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.9f), strokeWidth = stroke)
        drawLine(Ink, Offset(w * 0.32f, h * 0.9f), Offset(w * 0.68f, h * 0.9f), strokeWidth = stroke)
    }
}

/** a round tap target of at least 48dp: no label, no border, one glyph */
@Composable
private fun IconButtonLike(glyph: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp)
            .background(Surface2, androidx.compose.foundation.shape.CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { Text(glyph, color = Ink, fontSize = 20.sp) }
}

@Composable
private fun ViewerScreen(
    path: String,
    onClose: () -> Unit,
    onShare: () -> Unit,
    whiten: WhitenAsk? = null,
    filters: Boolean = false,
    onFilters: (Boolean) -> Unit = {},
    onPickFilter: (String) -> Unit = {},
    onRunWhiten: () -> Unit = {},
    onCancelWhiten: () -> Unit = {},
    onSplit: (String) -> Unit = {},
    onOrder: (String) -> Unit = {},
    onRotate: () -> Unit = {},
    onDelete: (String) -> Unit = {},
    onToImages: () -> Unit = {}
) {
    var libAsk by remember { mutableStateOf<String?>(null) }
    var renderer by remember(path) { mutableStateOf<PdfRenderer?>(null) }
    var count by remember(path) { mutableStateOf(0) }
    var error by remember(path) { mutableStateOf<String?>(null) }

    DisposableEffect(path) {
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
            val r = PdfRenderer(pfd)
            renderer = r
            count = r.pageCount
        } catch (e: Exception) {
            error = e.message
            pfd?.close()
        }
        onDispose {
            try { renderer?.close() } catch (_: Exception) { }
            try { pfd?.close() } catch (_: Exception) { }
            renderer = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Surface(color = Surface2, shadowElevation = 2.dp) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("عرض الملف", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ink,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = onShare) { Text("مشاركة", color = Accent, fontSize = 14.sp) }
                TextButton(onClick = onClose) { Text("إغلاق", color = Accent, fontSize = 14.sp) }
            }
        }
        // كل أدوات الملف هنا، والشات فضل محادثة
        LibraryBar(
            onSplit = { libAsk = "split" }, onReorder = { libAsk = "order" },
            onRotate = onRotate, onDeletePages = { libAsk = "del" },
            onToImages = onToImages, onFilters = { onFilters(!filters) }
        )
        val lib = libAsk
        if (lib != null) {
            var text by remember(lib) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { libAsk = null },
                confirmButton = {
                    TextButton(onClick = {
                        when (lib) {
                            "split" -> onSplit(text)
                            "order" -> onOrder(text)
                            else -> onDelete(text)
                        }
                        libAsk = null
                    }) { Text("نفّذ", color = Accent) }
                },
                dismissButton = { TextButton(onClick = { libAsk = null }) { Text("إلغاء", color = Muted) } },
                title = {
                    Text(
                        when (lib) {
                            "split" -> "تقسيم: أنهي صفحات؟"
                            "order" -> "الترتيب الجديد للصفحات"
                            else -> "حذف: أنهي صفحات؟"
                        }, color = Ink, fontSize = 16.sp
                    )
                },
                text = {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it }, singleLine = true,
                        placeholder = { Text(if (lib == "order") "3,1,2" else "1-3,5", fontSize = 14.sp) }
                    )
                }
            )
        }
        val r = renderer
        if (whiten != null) {
            WhitenPanel(whiten, onRun = onRunWhiten, onCancel = onCancelWhiten)
        } else if (filters) {
            FiltersPanel(onPick = onPickFilter)
        } else if (error != null) {
            Text("مش قادر أفتح الملف: $error", color = Ink, modifier = Modifier.padding(16.dp))
        } else if (r == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            var scale by remember { mutableStateOf(1f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            val listState = rememberLazyListState()
            // the zoom belongs to the page you are looking at: move to another page and it is 1x again
            LaunchedEffect(listState.firstVisibleItemIndex) {
                scale = 1f
                pan = Offset.Zero
            }
            Box(
                Modifier.fillMaxSize().clipToBounds()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var multi = false
                            do {
                                val e = awaitPointerEvent()
                                val pressed = e.changes.count { it.pressed }
                                if (pressed >= 2) {
                                    multi = true
                                    val zoom = e.calculateZoom()
                                    val move = e.calculatePan()
                                    val c = e.calculateCentroid(useCurrent = true)
                                    val next = (scale * zoom).coerceIn(1f, 6f)
                                    if (next != scale) {
                                        val f = next / scale
                                        pan = (pan + c) * f - c
                                        scale = next
                                    }
                                    if (move != Offset.Zero) pan += move
                                    e.changes.forEach { it.consume() }
                                } else if (!multi && scale > 1.01f) {
                                    // one finger pans only while zoomed; at 1x the list scrolls
                                    val d = e.changes.firstOrNull()?.positionChange() ?: Offset.Zero
                                    if (d != Offset.Zero) {
                                        pan += d
                                        e.changes.forEach { it.consume() }
                                    }
                                }
                            } while (e.changes.any { it.pressed })
                            pan = clampPan(pan, scale, size)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = {
                            scale = if (scale > 1.01f) 1f else 2.5f
                            if (scale <= 1.01f) pan = Offset.Zero
                        })
                    }
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = pan.x, translationY = pan.y)
                ) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        items((0 until count).toList()) { i ->
                            PageImage(r, i)
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}

/** قايمة الفلاتر جوه المستعرض: التبييض بدرجاته، وتحسين، وبدون علامة مائية */
@Composable
internal fun FiltersPanel(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Text("الفلاتر", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            "بتشتغل على صورة الصفحة نفسها، والأصل مايتلمسش. بنعرض صفحة واحدة قبل وبعد وأرقامها، " +
                "وبعد موافقتك بنكمّل على كل الصفحات.",
            color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )
        listOf(
            "whiten:خفيف" to "تبييض — خفيف",
            "whiten:متوسط" to "تبييض — متوسط",
            "whiten:قوي" to "تبييض — قوي",
            "color:خفيف" to "تبييض ملوّن — خفيف",
            "color:متوسط" to "تبييض ملوّن — متوسط",
            "color:قوي" to "تبييض ملوّن — قوي",
            "lev" to Recipes.NAME_LEVELS,
            "unblend" to Recipes.NAME_OURS
        ).forEach { (id, label) ->
            Box(
                Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    .background(Surface2, RoundedCornerShape(14.dp))
                    .clickable { onPick(id) }
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) { Text(label, color = Ink, fontSize = 15.sp) }
        }
    }
}

/** معاينة التبييض جوه المستعرض: الصفحة الأولى قبل (يمين) وبعد (شمال)، وتحتها الأرقام، والقرار */
@Composable
internal fun WhitenPanel(w: WhitenAsk, onRun: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text(
            (if (w.colorful) "تبييض ملوّن ${Whiten.label(w.level)}" else "تبييض ${Whiten.label(w.level)}") +
                " — أول صفحة من ${Ar.of(w.pages)}",
            color = Ink, fontSize = 17.sp
        )
        // اللوحتين بعرض المساحة، والارتفاع على نسبة الصفحة، والاتنين بنفس الارتفاع بالظبط،
        // ومتوسّطين في اللي فاضل عشان ميبقاش تحتهم فراغ كبير
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Shot(w.beforePath, "قبل", Modifier.weight(1f))
            Shot(w.afterPath, "بعد", Modifier.weight(1f))
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(10.dp))
        Text(
            "شال ${"%.1f".format(w.removedPct)}٪ من بكسلات الصفحة، والحبر اللي اتأثر " +
                "${"%.1f".format(w.inkPct)}٪." +
                (if (w.colorful) " التشبّع قلّ ${"%.2f".format(kotlin.math.abs(w.satDelta))} نقطة." else "") +
                if (w.inkPct > 5f) " النص الرفيع اتأثر، جرّب درجة أخف." else " النص سليم.",
            color = Ink, fontSize = 14.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onRun, modifier = Modifier.weight(1f)) {
                Text("كمّل على كل الصفحات", fontSize = 15.sp)
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onCancel) { Text("إلغاء", color = Muted, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun Shot(path: String, label: String, modifier: Modifier = Modifier) {
    val bmp = remember(path) { try { ShadowOp.decode(path) } catch (e: Throwable) { null } }
    // نسبة الصفحة نفسها، فالصورة بتاخد العرض كله ومفيش فراغ فوقها ولا تحتها
    val ratio = if (bmp != null && bmp.height > 0) bmp.width.toFloat() / bmp.height else 0.707f
    Column(modifier) {
        Text(label, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        Box(
            Modifier.fillMaxWidth().aspectRatio(ratio).clipToBounds()
                .background(Surface2, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(), contentDescription = label,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillWidth
                )
            }
        }
    }
}

@Composable
private fun PageImage(renderer: PdfRenderer, index: Int) {
    val density = LocalDensity.current
    val cfg = LocalConfiguration.current
    val widthPx = with(density) { cfg.screenWidthDp.dp.toPx() }.toInt().coerceAtLeast(320)
    var failed by remember(index) { mutableStateOf(false) }
    val bmp by produceState<Bitmap?>(initialValue = null, index) {
        value = withContext(Dispatchers.IO) {
            try {
                synchronized(renderer) {
                    renderer.openPage(index).use { page ->
                        val h = (widthPx.toFloat() * page.height / page.width).toInt().coerceIn(1, 6000)
                        val b = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                        b.eraseColor(AColor.WHITE)
                        page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        b
                    }
                }
            } catch (e: Throwable) {
                Diag.log("viewer.page.fail", "page" to index, "type" to e.javaClass.simpleName)
                failed = true
                null
            }
        }
    }
    // a page that scrolls away gives its bitmap back: a long document never holds them all
    DisposableEffect(index) {
        onDispose { bmp?.recycle() }
    }
    val frame = bmp
    if (frame != null) {
        Image(
            bitmap = frame.asImageBitmap(),
            contentDescription = "صفحة ${index + 1}",
            modifier = Modifier.fillMaxWidth()
        )
    } else {
        Box(Modifier.fillMaxWidth().height(400.dp), contentAlignment = Alignment.Center) {
            Text(
                if (failed) "الصفحة ${index + 1} مش قادرة تتعرض. جرّب تقفل وتفتح الملف تاني."
                else "صفحة ${index + 1}…",
                color = Muted, fontSize = 13.sp
            )
        }
    }
}

@Composable
fun CrashScreen(trace: String?, onContinue: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Diag.crumb("ui.crashscreen") }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(Modifier.fillMaxSize().background(Bg).padding(20.dp)) {
            Text("حصل خطأ غير متوقع", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            val crashes = remember { Diag.crashCount(ctx) }
            Text(
                if (crashes > 1) "فيه $crashes كراشات محفوظة، وده نصهم كلهم. ابعته أو انسخه."
                else "ده نص الخطأ كامل. ابعته أو انسخه، وبيه أعرف السبب بالظبط.",
                color = Muted, fontSize = 14.sp
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                color = Surface2,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(10.dp)) {
                    Text(
                        trace ?: "مفيش تفاصيل محفوظة من آخر مرة.",
                        color = Ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = {
                val i = Diag.shareIntent(ctx, trace)
                if (i != null) ctx.startActivity(Intent.createChooser(i, "ابعت التقرير"))
            }, modifier = Modifier.fillMaxWidth()) { Text("ابعت") }
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(onClick = { Diag.copy(ctx, trace) }, modifier = Modifier.fillMaxWidth()) { Text("انسخ") }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onContinue, modifier = Modifier.fillMaxWidth()) { Text("كمّل للتطبيق", color = Accent) }
        }
    }
}

/** فتحة واحدة للاختيار: ٢٥٠ ميجا لحد ٤ جيجا */
private val SPACE_CHOICES = listOf(
    250L * 1024 * 1024, 500L * 1024 * 1024, 1024L * 1024 * 1024,
    2048L * 1024 * 1024, 4096L * 1024 * 1024
)

@Composable
internal fun SpaceChips(current: Long, onPick: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SPACE_CHOICES.forEach { b ->
            val on = b == current
            Surface(
                color = if (on) Accent else Surface2,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                modifier = Modifier.clickable { onPick(b) }
            ) {
                Text(
                    if (b >= 1024L * 1024 * 1024) "${b / (1024 * 1024 * 1024)} جيجا" else "${b / (1024 * 1024)} ميجا",
                    color = if (on) Color.White else Ink, fontSize = 13.sp,
                    modifier = Modifier.height(48.dp).padding(horizontal = 10.dp, vertical = 14.dp)
                )
            }
        }
    }
}

/**
 * أول تشغيل: المساحة المسموحة تتحدد قبل أي شغل، والشات الفاضي يفتح بعدها. مرة واحدة بس.
 */
@Composable
fun OnboardingScreen(onDone: (Long) -> Unit) {
    var capBytes by remember { mutableStateOf(1024L * 1024 * 1024) }
    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text("سشات", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Accent)
            Spacer(Modifier.height(14.dp))
            Text(
                "التطبيق بيشتغل على ملفات كبيرة، وكل ما تشغّل فلتر زي «تحسين» أو «بدون علامة مائية» " +
                    "بيكتب ملف جديد على جهازك. فالمساحة اللي بياخدها بتزيد مع الشغل.",
                color = Ink, fontSize = 16.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "اختار أقصى مساحة تسمح للتطبيق يستخدمها. مش هيعدّيها: لما يقرب يخلص، بيمسح أقدم النتائج ويقولك.",
                color = Ink, fontSize = 16.sp
            )
            Spacer(Modifier.height(12.dp))
            Text("المساحة المسموحة", color = Muted, fontSize = 13.sp)
            SpaceChips(capBytes) { capBytes = it }
            Spacer(Modifier.height(16.dp))
            Text(
                "الملفات الأصلية بيفضلوا زي ما هما، ومفيش ملف بيطلع من جهازك.",
                color = Muted, fontSize = 12.sp
            )
            Spacer(Modifier.height(18.dp))
            Surface(
                color = Accent,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                modifier = Modifier.clickable { onDone(capBytes) }
            ) {
                Text("تمام، افتح الشات", color = Color.White, fontSize = 16.sp,
                    modifier = Modifier.height(52.dp).padding(horizontal = 20.dp, vertical = 15.dp))
            }
        }
    }
}

/** A download in the chat: how many bytes arrived, and the one button that matters now. */
@Composable
private fun DlBubble(m: Msg.Dl, onPause: () -> Unit, onResume: () -> Unit) {
    val mb = { b: Long -> String.format(Locale.US, "%.1f", b / (1024.0 * 1024.0)) }
    val frac = if (m.total > 0) (m.done.toFloat() / m.total).coerceIn(0f, 1f) else 0f
    Surface(color = Surface2, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(m.name, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Spacer(Modifier.height(6.dp))
            val line = when (m.state) {
                "running" -> if (m.total > 0) "${mb(m.done)} من ${mb(m.total)} ميجا" else "${mb(m.done)} ميجا"
                "paused" -> "واقف — ${mb(m.done)} من ${mb(m.total)} ميجا"
                "failed" -> "وقف بخطأ"
                else -> "خلص — ${mb(m.done)} ميجا"
            }
            Text(line, color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier.fillMaxWidth().height(6.dp)
                    .background(Bg, androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
            ) {
                Box(
                    Modifier.fillMaxWidth(frac).height(6.dp)
                        .background(Accent, androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
                )
            }
            Spacer(Modifier.height(8.dp))
            if (m.state == "running") {
                TextButton(onClick = onPause) { Text("إيقاف مؤقت", color = Accent, fontSize = 13.sp) }
            } else if (m.state == "paused" || m.state == "failed") {
                TextButton(onClick = onResume) { Text("استكمل", color = Accent, fontSize = 13.sp) }
            }
        }
    }
}

/** three dots that breathe: the answer is coming, and the app said so at once */
@Composable
private fun TypingBubble() {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "typing")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = 3f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(900),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart
        ), label = "phase"
    )
    Surface(color = Surface2, shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            for (i in 0 until 3) {
                val on = phase.toInt() == i
                Box(
                    Modifier.padding(horizontal = 2.dp).size(7.dp)
                        .background(if (on) Ink else Muted.copy(alpha = 0.45f), CircleShape)
                )
            }
        }
    }
}
