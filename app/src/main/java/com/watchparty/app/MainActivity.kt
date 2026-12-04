package com.watchparty.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val vm: MainViewModel = viewModel()
            val screen by vm.screen.collectAsState()
            WatchPartyTheme(darkTheme = screen is Screen.Room) {
                when (val s = screen) {
                    is Screen.Home -> HomeScreen(vm)
                    is Screen.Room -> RoomScreen(vm, s.code, s.name)
                }
            }
        }
    }
}
