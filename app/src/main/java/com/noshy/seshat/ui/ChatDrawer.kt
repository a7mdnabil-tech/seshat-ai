package com.noshy.seshat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun day(ms: Long): String = try {
    SimpleDateFormat("d MMM", Locale.US).format(Date(ms))
} catch (e: Throwable) { "" }

/** A folder drawn by hand: the same shape whatever the phone's emoji font does. */
@Composable
internal fun FolderIcon(color: androidx.compose.ui.graphics.Color, sizeDp: Int = 20) {
    Canvas(Modifier.size(sizeDp.dp)) {
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(color, topLeft = Offset(0f, h * 0.24f), size = Size(w, h * 0.7f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f))
        drawRoundRect(color, topLeft = Offset(w * 0.04f, h * 0.12f),
            size = Size(w * 0.44f, h * 0.22f), cornerRadius = CornerRadius(w * 0.08f, w * 0.08f))
    }
}

/**
 * The list of conversations: the newest first, grouped into folders the user made, each one with a
 * menu for renaming, moving and deleting. A chat can be dragged by a long press onto a folder and
 * moves into it.
 */
@Composable
internal fun ChatDrawer(
    chats: ChatsState,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onMove: (String, String?) -> Unit,
    onNewGroup: (String) -> Unit,
    onRenameGroup: (String, String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onFiles: () -> Unit,
    onUndo: (() -> Unit)? = null,
    canUndo: Boolean = false,
    /** جروب نبدأ منه: الشجرة بتفتح على الجذر، والاختبار بيفتح على جوه */
    startGroup: String? = null
) {
    var here by remember { mutableStateOf(startGroup) }
    var renaming by remember { mutableStateOf<ChatSession?>(null) }
    var moving by remember { mutableStateOf<ChatSession?>(null) }
    var deleting by remember { mutableStateOf<ChatSession?>(null) }
    var groupDialog by remember { mutableStateOf(false) }
    var renamingGroup by remember { mutableStateOf<ChatGroup?>(null) }

    // drag a chat onto a folder
    val folderRects = remember { mutableStateMapOf<String, Rect>() }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragTitle by remember { mutableStateOf("") }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var sheetOrigin by remember { mutableStateOf(Offset.Zero) }
    val dropTarget: String? = if (dragId == null) null
        else folderRects.entries.firstOrNull { it.value.contains(dragPos) }?.key

    Box(Modifier.fillMaxSize()) {
        ModalDrawerSheet(drawerContainerColor = Bg) {
            Column(
                Modifier.fillMaxSize().padding(12.dp)
                    .onGloballyPositioned { sheetOrigin = it.positionInRoot() }
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("الشاتات", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = onNewChat) { Text("+ جديد", color = Accent, fontSize = 14.sp) }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .background(Surface2, RoundedCornerShape(10.dp))
                        .clickable { onFiles() }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FolderIcon(Accent)
                    Spacer(Modifier.width(8.dp))
                    Text("ملفاتي", color = Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Text("كل الملفات اللي التطبيق طلّعها", color = Muted, fontSize = 12.sp)
                }
                Spacer(Modifier.height(6.dp))
                // المسار: من الجذر للجروب اللي إحنا جواه
                val path = chats.pathTo(here)
                if (here != null) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { here = path.dropLast(1).lastOrNull()?.id }) {
                            Text("‹ رجوع", color = Accent, fontSize = 13.sp)
                        }
                        Text(
                            path.joinToString(" / ") { it.name },
                            color = Muted, fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (canUndo && onUndo != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp)
                            .background(Surface2, RoundedCornerShape(10.dp))
                            .clickable { onUndo() }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("↩ تراجع عن آخر خطوة", color = Ink, fontSize = 14.sp,
                            modifier = Modifier.weight(1f))
                        Text("خطوة واحدة", color = Muted, fontSize = 12.sp)
                    }
                }
                LazyColumn(Modifier.weight(1f)) {
                    chats.childrenOf(here).forEach { g ->
                        val kids = chats.childrenOf(g.id).size
                        item("g-${g.id}") {
                            FolderRow(
                                group = g,
                                count = chats.inGroup(g.id).size,
                                highlighted = dropTarget == g.id,
                                onRename = { renamingGroup = g },
                                onDelete = { onDeleteGroup(g.id) },
                                onOpen = { here = g.id },
                                childGroups = kids,
                                onPosition = { folderRects[g.id] = it }
                            )
                        }
                        items(chats.inGroup(g.id), key = { it.id }) { c ->
                            ChatRow(c, c.id == chats.currentId, onOpen,
                                { renaming = c }, { moving = c }, { deleting = c },
                                onDragStart = { origin, local ->
                                    dragId = c.id; dragTitle = c.title
                                    dragPos = origin + local
                                },
                                onDrag = { d -> dragPos += d },
                                onDragEnd = {
                                    val target = folderRects.entries.firstOrNull { it.value.contains(dragPos) }?.key
                                    if (target != null) onMove(c.id, target)
                                    dragId = null
                                },
                                onDragCancel = { dragId = null }, indent = 14.dp)
                        }
                    }
                    if (here == null && chats.groups.isNotEmpty()) {
                        item("nogroup-head") {
                            Row(
                                Modifier.fillMaxWidth()
                                    .onGloballyPositioned { folderRects[""] = it.boundsInRoot() }
                                    .background(
                                        if (dropTarget == "") Accent.copy(alpha = 0.14f) else Bg,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .padding(top = 10.dp, bottom = 4.dp, start = 8.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FolderIcon(Muted, 16)
                                Spacer(Modifier.width(8.dp))
                                Text("بدون جروب", color = Muted, fontSize = 13.sp,
                                    modifier = Modifier.weight(1f))
                                Text("${chats.inGroup(null).size} شات", color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                    items(if (here == null) chats.inGroup(null) else emptyList(), key = { it.id }) { c ->
                        ChatRow(c, c.id == chats.currentId, onOpen,
                            { renaming = c }, { moving = c }, { deleting = c },
                            onDragStart = { origin, local ->
                                dragId = c.id; dragTitle = c.title
                                dragPos = origin + local
                            },
                            onDrag = { d -> dragPos += d },
                            onDragEnd = {
                                val target = folderRects.entries.firstOrNull { it.value.contains(dragPos) }?.key
                                if (target != null) onMove(c.id, if (target.isEmpty()) null else target)
                                dragId = null
                            },
                            onDragCancel = { dragId = null })
                    }
                }
                TextButton(onClick = { groupDialog = true }) {
                    Text("+ جروب جديد", color = Accent, fontSize = 14.sp)
                }
            }
        }
        if (dragId != null) {
            Box(
                Modifier.offset {
                    IntOffset(
                        (dragPos.x - sheetOrigin.x - 70.dp.toPx()).toInt(),
                        (dragPos.y - sheetOrigin.y - 18.dp.toPx()).toInt()
                    )
                }
                    .background(Accent, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(dragTitle, color = androidx.compose.ui.graphics.Color.White, fontSize = 13.sp, maxLines = 1)
            }
        }
    }

    renaming?.let { c ->
        TextDialog(
            title = "اسم الشات",
            initial = c.title,
            onCancel = { renaming = null },
            onDone = { name -> renaming = null; if (name.isNotBlank()) onRename(c.id, name.trim()) }
        )
    }
    if (groupDialog) {
        TextDialog(
            title = "جروب جديد",
            initial = "",
            onCancel = { groupDialog = false },
            onDone = { name -> groupDialog = false; if (name.isNotBlank()) onNewGroup(name.trim()) }
        )
    }
    renamingGroup?.let { g ->
        TextDialog(
            title = "اسم الجروب",
            initial = g.name,
            onCancel = { renamingGroup = null },
            onDone = { name -> renamingGroup = null; if (name.isNotBlank()) onRenameGroup(g.id, name.trim()) }
        )
    }
    moving?.let { c ->
        AlertDialog(
            onDismissRequest = { moving = null },
            confirmButton = { TextButton(onClick = { moving = null }) { Text("إلغاء", color = Muted) } },
            title = { Text("نقل «${c.title}» إلى", color = Ink, fontSize = 16.sp) },
            text = {
                Column {
                    TextButton(onClick = { onMove(c.id, null); moving = null }) {
                        Text("بدون جروب", color = Ink, fontSize = 16.sp)
                    }
                    chats.groups.forEach { g ->
                        TextButton(onClick = { onMove(c.id, g.id); moving = null }) {
                            Text(g.name, color = Ink, fontSize = 16.sp)
                        }
                    }
                }
            }
        )
    }
    deleting?.let { c ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = { onDelete(c.id); deleting = null }) {
                    Text("احذف", color = Accent)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("إلغاء", color = Muted) } },
            title = { Text("حذف الشات؟", color = Ink, fontSize = 16.sp) },
            text = { Text("«${c.title}» هيتشال من الجهاز. مش هينفع أرجّعه.", color = Muted, fontSize = 14.sp) }
        )
    }
}

@Composable
private fun FolderRow(
    group: ChatGroup,
    count: Int,
    highlighted: Boolean,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit = {},
    childGroups: Int = 0,
    onPosition: (Rect) -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { onPosition(it.boundsInRoot()) }
            .background(
                if (highlighted) Accent.copy(alpha = 0.22f) else Surface2,
                RoundedCornerShape(10.dp)
            )
            .then(
                if (highlighted) Modifier.border(1.dp, Accent, RoundedCornerShape(10.dp)) else Modifier
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FolderIcon(if (highlighted) Accent else Blue)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f).clickable { onOpen() }) {
            Text(group.name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(
                if (childGroups > 0) "$count شات · $childGroups جروب جواه" else "$count شات",
                color = Muted, fontSize = 12.sp
            )
        }
        // السهم معناه: الجروب ده جواه جروبات — تدوس تدخل
        if (childGroups > 0) {
            Text("‹", color = Muted, fontSize = 18.sp,
                modifier = Modifier.clickable { onOpen() }.padding(horizontal = 6.dp))
        }
        Box {
            TextButton(onClick = { menu = true }) { Text("⋮", color = Muted, fontSize = 18.sp) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("إعادة تسمية", fontSize = 14.sp) },
                    onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("حذف الجروب", fontSize = 14.sp) },
                    onClick = { menu = false; onDelete() })
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun ChatRow(
    c: ChatSession,
    current: Boolean,
    onOpen: (String) -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onDragStart: (Offset, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    indent: androidx.compose.ui.unit.Dp = 0.dp
) {
    var menu by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Row(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(c.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { local -> onDragStart(origin, local) },
                    onDrag = { change, delta -> change.consume(); onDrag(delta) },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() }
                )
            }
            .padding(start = indent)
            .background(if (current) Surface2 else Bg, RoundedCornerShape(10.dp))
            .clickable { onOpen(c.id) }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(c.title, color = Ink, fontSize = 16.sp, maxLines = 1)
            Text(day(c.updated), color = Muted, fontSize = 12.sp)
        }
        Box {
            TextButton(onClick = { menu = true }) { Text("⋮", color = Muted, fontSize = 18.sp) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("إعادة تسمية", fontSize = 14.sp) },
                    onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("نقل إلى جروب", fontSize = 14.sp) },
                    onClick = { menu = false; onMove() })
                DropdownMenuItem(text = { Text("حذف", fontSize = 14.sp) },
                    onClick = { menu = false; onDelete() })
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun TextDialog(title: String, initial: String, onCancel: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onCancel,
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text("احفظ", color = Accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("إلغاء", color = Muted) } },
        title = { Text(title, color = Ink, fontSize = 16.sp) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true)
        }
    )
}
