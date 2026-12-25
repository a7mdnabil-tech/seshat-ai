package com.noshy.seshat.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.log("boot.activity")
        Diag.crumb("activity.create", "action" to intent?.action)
        val fromIntent = intent?.getBooleanExtra("crash", false) == true
        val stored = Diag.peekCrash(this)
        setContent {
            if (fromIntent || stored != null) {
                CrashScreen(stored) {
                    Diag.clearCrash(this)
                    intent?.removeExtra("crash")
                    recreate()
                }
            } else {
                ChatApp()
            }
        }
        // a share is handled once: a recreated activity must not import the same file again
        if (savedInstanceState == null) takePdf(intent)
    }

    override fun onResume() {
        super.onResume()
        Diag.crumb("activity.resume")
    }

    override fun onPause() {
        Diag.crumb("activity.pause")
        // the local server lives only while the app is on screen
        LocalMcp.stop()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        takePdf(intent)
    }

    /** A PDF opened with us or shared to us: hand it to the chat, never to the viewer. */
    private fun takePdf(intent: Intent?) {
        if (intent == null) return
        try {
            val uri: Uri? = when (intent.action) {
                Intent.ACTION_VIEW -> intent.data
                Intent.ACTION_SEND -> @Suppress("DEPRECATION") intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
                    as? Uri ?: intent.clipData?.getItemAt(0)?.uri
                Intent.ACTION_SEND_MULTIPLE -> {
                    @Suppress("DEPRECATION")
                    val list = intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
                    (list?.firstOrNull() as? Uri) ?: intent.clipData?.getItemAt(0)?.uri
                }
                else -> null
            }
            if (uri != null) {
                Diag.log("incoming.pdf", "action" to intent.action)
                Incoming.post(uri)
                // the intent is spent: it must never hand the same file over a second time
                intent.action = null
                intent.data = null
                setIntent(Intent())
            }
        } catch (e: Throwable) {
            Diag.log("incoming.fail", "type" to e.javaClass.simpleName)
        }
    }
}
