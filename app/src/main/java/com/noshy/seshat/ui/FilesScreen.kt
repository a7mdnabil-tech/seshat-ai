package com.noshy.seshat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun mb(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 ->
        String.format(Locale.US, "%.1f جيجا", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f ميجا", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> "${bytes / 1024} كيلو"
    else -> "$bytes بايت"
}

private fun day(ms: Long): String = if (ms <= 0) "" else try {
    SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(ms))
} catch (e: Throwable) { "" }

/** نوع الملف من امتداده، وكل نوع له لونه وحروفه على الأيقونة */
internal data class Kind(val label: String, val color: Color)

internal fun kindOf(name: String): Kind {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
    return when (ext) {
        "pdf" -> Kind("PDF", Accent)
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic" -> Kind("IMG", Blue)
        "zip", "rar", "7z", "tar", "gz" -> Kind("ZIP", Color(0xFF6E7A3A))
        "doc", "docx", "txt", "rtf" -> Kind("DOC", Color(0xFF4A5B8C))
        else -> Kind("ملف", Muted)
    }
}

private enum class SortBy { DATE, NAME, SIZE }

private fun label(s: SortBy): String = when (s) {
    SortBy.DATE -> "التاريخ"
    SortBy.NAME -> "الاسم"
    SortBy.SIZE -> "الحجم"
}

/**
 * «ملفاتي»: مستعرض ملفات جوه التطبيق. فولدر لكل جروب من جروبات الشاتات، والشاتات اللي من غير
 * جروب ليها فولدر لوحدها. شبكة عمودين، أيقونة بلون النوع، الاسم وتحته الحجم والتاريخ، شريط مسار
 * وبحث وترتيب، ومؤشر للمساحة المسموحة.
 */
@Composable
fun FilesScreen(vm: ChatViewModel) {
    val chats by vm.chats.collectAsState()
    val files = remember(chats) { vm.outputs() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    FilesView(
        files = files,
        groups = chats.groups,
        capBytes = vm.appCapBytes(),
        onClose = { vm.closeFiles() },
        onDelete = { vm.deleteOutput(it) },
        onOpen = { path -> vm.closeFiles(); vm.openViewer(path) },
        onShare = { path -> FileShare.open(ctx, path) },
        onNewGroup = { name -> vm.newGroup(name) }
    )
}

@Composable
internal fun FilesView(
    files: List<FileItem>,
    groups: List<ChatGroup>,
    capBytes: Long,
    onClose: () -> Unit,
    onDelete: (String) -> Unit,
    onOpen: (String) -> Unit = {},
    onShare: (String) -> Unit = {},
    onNewGroup: (String) -> Unit = {}
) {
    var openGroup by remember { mutableStateOf<String?>(null) }
    var inside by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<FileItem?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(SortBy.DATE) }
    var asc by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }

    val inFolder = files.filter { it.groupId == openGroup }
    val order: Comparator<FileItem> = when (sort) {
        SortBy.DATE -> compareBy { f: FileItem -> f.modified }
        SortBy.NAME -> compareBy { f: FileItem -> f.name }
        SortBy.SIZE -> compareBy { f: FileItem -> f.size }
    }
    val shown = inFolder
        .filter { query.isBlank() || it.name.contains(query, true) || it.chat.contains(query, true) }
        .sortedWith(if (asc) order else order.reversed())
    val used = files.sumOf { it.size }

    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // ---- شريط المسار ----
            Surface(color = Surface2, shadowElevation = 2.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = {
                        when {
                            inside -> { inside = false; openGroup = null; query = "" }
                            else -> onClose()
                        }
                    }) { Text(if (inside) "‹" else "رجوع", color = Accent, fontSize = 16.sp) }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "ملفاتي",
                            color = if (inside) Muted else Ink, fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { inside = false; openGroup = null; query = "" }
                        )
                        if (inside) {
                            Text("  ›  ", color = Muted, fontSize = 14.sp)
                            Text(
                                groups.firstOrNull { it.id == openGroup }?.name ?: "بدون جروب",
                                color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    TextButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                        Text("بحث", color = if (searching) Accent else Muted, fontSize = 13.sp)
                    }
                    Box {
                        TextButton(onClick = { sortOpen = true }) {
                            Text("⋮", color = Muted, fontSize = 20.sp)
                        }
                        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                            DropdownMenuItem(text = { Text("فولدر جديد", fontSize = 14.sp) },
                                onClick = { sortOpen = false; newFolder = true })
                            SortBy.values().forEach { s ->
                                DropdownMenuItem(text = { Text("ترتيب: ${label(s)}", fontSize = 14.sp) },
                                    onClick = { sortOpen = false; if (sort == s) asc = !asc else { sort = s; asc = false } })
                            }
                        }
                    }
                }
            }

            if (searching) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("دوّر على ملف", color = Muted, fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            // ---- مؤشر المساحة + شريط الترتيب ----
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpaceDonut(used = used, cap = capBytes)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${mb(used)} من ${mb(capBytes)}", color = Ink, fontSize = 13.sp)
                    Text("المساحة المسموحة للتطبيق", color = Muted, fontSize = 10.sp)
                }
                Row(
                    Modifier
                        .background(Surface2, RoundedCornerShape(14.dp))
                        .clickable { sortOpen = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${label(sort)} ${if (asc) "↑" else "↓"}", color = Ink, fontSize = 12.sp)
                    Spacer(Modifier.width(6.dp))
                    Text("✕", color = Muted, fontSize = 12.sp,
                        modifier = Modifier.clickable { sort = SortBy.DATE; asc = false })
                }
            }

            if (!inside) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    groups.forEach { g ->
                        item("g-${g.id}") {
                            val list = files.filter { it.groupId == g.id }
                            FolderTile(g.name, list.size, list.sumOf { it.size }) {
                                openGroup = g.id; inside = true
                            }
                        }
                    }
                    item("g-none") {
                        val list = files.filter { it.groupId == null }
                        FolderTile("بدون جروب", list.size, list.sumOf { it.size }) {
                            openGroup = null; inside = true
                        }
                    }
                    if (files.isEmpty()) {
                        item("empty") {
                            Text(
                                "لسه مفيش ملفات. أي فلتر تشغّله بيكتب ملف جديد، وهتلاقيه هنا.",
                                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp)
                            )
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(shown, key = { it.path }) { f ->
                        FileTile(f, onOpen = { onOpen(f.path) }, onShare = { onShare(f.path) },
                            onDelete = { deleting = f })
                    }
                    if (shown.isEmpty()) {
                        item("empty2") {
                            Text(
                                if (query.isBlank()) "الفولدر فاضي." else "مفيش ملف بالاسم ده.",
                                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = { onDelete(f.path); deleting = null }) {
                    Text("احذف", color = Accent)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("إلغاء", color = Muted) } },
            title = { Text("حذف الملف؟", color = Ink, fontSize = 16.sp) },
            text = {
                Text("«${f.name}» هيتشال من مساحة التطبيق. الشات بيفضل زي ما هو، والملف الأصلي مش هيتأثر.",
                    color = Muted, fontSize = 14.sp)
            }
        )
    }
    if (newFolder) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newFolder = false },
            confirmButton = {
                TextButton(onClick = { if (name.isNotBlank()) onNewGroup(name.trim()); newFolder = false }) {
                    Text("اعمل", color = Accent)
                }
            },
            dismissButton = { TextButton(onClick = { newFolder = false }) { Text("إلغاء", color = Muted) } },
            title = { Text("فولدر جديد", color = Ink, fontSize = 16.sp) },
            text = {
                Column {
                    Text("الفولدر هو نفسه جروب الشاتات: أي شات تحطه فيه، ملفاته تبقى هنا.",
                        color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
                }
            }
        )
    }
}

/** دونات المساحة: المستخدم من المساحة المسموحة */
@Composable
private fun SpaceDonut(used: Long, cap: Long) {
    val frac = if (cap <= 0) 0f else (used.toFloat() / cap).coerceIn(0f, 1f)
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.minDimension
            val stroke = w * 0.16f
            val inset = stroke / 2
            drawArc(
                color = Surface2, startAngle = 0f, sweepAngle = 360f, useCenter = false,
                topLeft = Offset(inset, inset), size = Size(w - stroke, w - stroke),
                style = Stroke(width = stroke)
            )
            drawArc(
                color = if (frac > 0.9f) Accent else Blue, startAngle = -90f, sweepAngle = 360f * frac,
                useCenter = false, topLeft = Offset(inset, inset), size = Size(w - stroke, w - stroke),
                style = Stroke(width = stroke)
            )
        }
        Text("${(frac * 100).toInt()}%", color = Ink, fontSize = 10.sp)
    }
}

@Composable
private fun FolderTile(name: String, count: Int, total: Long, onOpen: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Surface2)
            .clickable { onOpen() }
            .padding(10.dp)
    ) {
        FolderIcon(Blue, 34)
        Spacer(Modifier.height(8.dp))
        Text(name, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("$count ملف · ${mb(total)}", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun FileTile(f: FileItem, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val k = kindOf(f.name)
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Surface2)
            .clickable { onOpen() }
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(34.dp).background(k.color, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) { Text(k.label, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.weight(1f))
            Box {
                Text("⋮", color = Muted, fontSize = 18.sp,
                    modifier = Modifier.clickable { menu = true }.padding(horizontal = 4.dp))
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("فتح", fontSize = 14.sp) },
                        onClick = { menu = false; onOpen() })
                    DropdownMenuItem(text = { Text("مشاركة", fontSize = 14.sp) },
                        onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text("حذف", fontSize = 14.sp) },
                        onClick = { menu = false; onDelete() })
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(f.name, color = Ink, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            "${if (f.exists) mb(f.size) else "مش موجود"} · ${day(f.modified)}",
            color = Muted, fontSize = 10.sp
        )
        Text(f.chat, color = Muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
