package com.noshy.seshat.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Android share sheet for a document the app produced. */
object FileShare {
    fun intent(ctx: Context, path: String): Intent? = try {
        val f = File(path)
        if (!f.exists()) null else {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    } catch (e: Throwable) {
        Diag.log("share.fail", "type" to e.javaClass.simpleName)
        null
    }

    fun open(ctx: Context, path: String): Boolean {
        val i = intent(ctx, path) ?: return false
        return try {
            ctx.startActivity(Intent.createChooser(i, "مشاركة الملف"))
            true
        } catch (e: Throwable) {
            false
        }
    }
}
