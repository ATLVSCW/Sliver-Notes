package com.atlvscw.slivernotes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The crash catcher (the designer). When the app crashes, the error text (the build, the time
 * and which line of code failed; nothing from any note) is saved in the app's own private
 * storage as crash.txt, only the newest. The next time the app opens, a box shows it with Copy
 * and Close; Close deletes it. No internet: nothing leaves the tablet unless the designer pastes it.
 */
object CrashLog {
    private const val NAME = "crash.txt"
    private const val MAX = 12000

    private fun file(context: Context) = File(context.filesDir, NAME)

    /** Set up once at launch: the error is saved, then Android closes the app as it always does. */
    fun install(context: Context) {
        val app = context.applicationContext
        val before = Thread.getDefaultUncaughtExceptionHandler()
        if (before is Catcher) return
        Thread.setDefaultUncaughtExceptionHandler(Catcher(app, before))
    }

    private class Catcher(val app: Context, val before: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val build = try {
                    app.packageManager.getPackageInfo(app.packageName, 0).versionName
                } catch (_: Throwable) {
                    null
                }
                val text = "Sliver Notes $build\n$time, thread ${t.name}\n\n$trace"
                file(app).writeText(if (text.length > MAX) text.substring(0, MAX) else text)
            } catch (_: Throwable) {
            }
            before?.uncaughtException(t, e)
        }
    }

    /** The saved error text, or null when the app did not crash. */
    fun read(context: Context): String? = try {
        file(context).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun clear(context: Context) {
        try {
            file(context).delete()
        } catch (_: Exception) {
        }
    }

    fun copy(context: Context, text: String) {
        val board = context.getSystemService(ClipboardManager::class.java) ?: return
        board.setPrimaryClip(ClipData.newPlainText("Sliver Notes error", text))
    }
}

/** The box shown at the next launch after a crash: the error text, Copy on the left, Close on the right. */
@Composable
fun CrashBox(text: String, onCopy: () -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .background(Color(0xFF2C2D36), RoundedCornerShape(16.dp))
                .padding(16.dp),
        ) {
            Text("Sliver Notes closed unexpectedly", color = Color(0xFFEDEDF3), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "Tap Copy to copy this report.",
                color = Color(0xFFA9AABB),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .background(Color(0xFF1E1F24), RoundedCornerShape(8.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
            ) {
                Text(text, color = Color(0xFFEDEDF3), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((label, action) in listOf("Copy" to onCopy, "Close" to onClose)) {
                    Box(
                        modifier = Modifier
                            .background(Color(0xFF4700B5), RoundedCornerShape(10.dp))
                            .clickable(onClick = action)
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Text(label, color = Color(0xFFEDEDF3), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
