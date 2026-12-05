package com.watchparty.app

import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.PrintWriter
import java.io.StringWriter

class MainActivity : ComponentActivity() {

    companion object {
        private const val CRASH_PREFS = "watchparty_crash"
        private const val CRASH_KEY = "last_crash"
        @Volatile
        private var crashHandlerInstalled = false
    }

    private val pipModeFlow = MutableStateFlow(false)

    @Volatile
    private var pipEligible = false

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

    fun tryEnterPipMode(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val builder = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setAutoEnterEnabled(pipEligible)
            }
            enterPictureInPictureMode(builder.build())
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateAutoPipParam(eligible: Boolean) {
        pipEligible = eligible
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .setAutoEnterEnabled(eligible)
                    .build()
                setPictureInPictureParams(params)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pipEligible && Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S) {
            tryEnterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipModeFlow.value = isInPictureInPictureMode
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashCatcher()

        val prefs = getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
        val savedCrash = prefs.getString(CRASH_KEY, null)

        setContent {
            val vm: MainViewModel = viewModel()
            val screen by vm.screen.collectAsState()
            val currentVideoId by vm.currentVideoId.collectAsState()
            val inPipMode by pipModeFlow.collectAsState()
            var crashReport by remember { mutableStateOf(savedCrash) }

            LaunchedEffect(screen, currentVideoId) {
                updateAutoPipParam(screen is Screen.Room && currentVideoId.isNotBlank())
            }

            WatchPartyTheme(darkTheme = screen is Screen.Room) {
                when (val s = screen) {
                    is Screen.Home -> HomeScreen(vm)
                    is Screen.Room -> RoomScreen(
                        vm = vm,
                        roomTitle = s.title,
                        name = s.name,
                        inPipMode = inPipMode,
                        onEnterPip = { tryEnterPipMode() },
                    )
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
