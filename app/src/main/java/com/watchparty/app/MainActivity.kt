package com.watchparty.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.PrintWriter
import java.io.StringWriter

class MainActivity : ComponentActivity() {

    companion object {
        private const val CRASH_PREFS = "watchparty_crash"
        private const val CRASH_KEY = "last_crash"
        @Volatile
        private var crashHandlerInstalled = false
    }

    private fun installCrashCatcher() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val appCtx = applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val report = "Thread: ${thread.name}\n${sw.toString().take(3500)}"
                appCtx.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(CRASH_KEY, report)
                    .commit()
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashCatcher()

        val prefs = getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
        val savedCrash = prefs.getString(CRASH_KEY, null)

        setContent {
            val vm: MainViewModel = viewModel()
            val screen by vm.screen.collectAsState()
            var crashReport by remember { mutableStateOf(savedCrash) }

            WatchPartyTheme(darkTheme = screen is Screen.Room) {
                when (val s = screen) {
                    is Screen.Home -> HomeScreen(vm)
                    is Screen.Room -> RoomScreen(vm, s.title, s.name)
                }

                val report = crashReport
                if (!report.isNullOrBlank()) {
                    AlertDialog(
                        onDismissRequest = {
                            prefs.edit().remove(CRASH_KEY).apply()
                            crashReport = null
                        },
                        title = { Text("Previous crash details") },
                        text = {
                            Text(
                                text = report,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Crash report", report))
                                Toast.makeText(this@MainActivity, "Crash log copied", Toast.LENGTH_SHORT).show()
                            }) {
                                Text("Copy")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                prefs.edit().remove(CRASH_KEY).apply()
                                crashReport = null
                            }) {
                                Text("Close")
                            }
                        },
                    )
                }
            }
        }
    }
}
