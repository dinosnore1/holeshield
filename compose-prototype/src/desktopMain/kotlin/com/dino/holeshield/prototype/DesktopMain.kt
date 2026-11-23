package com.dino.holeshield.prototype

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    val state = rememberWindowState(width = 1060.dp, height = 760.dp)
    Window(
        onCloseRequest = ::exitApplication,
        title = "Hole Shield · Query Log Prototype",
        state = state,
    ) {
        QueryLog(
            initialServer = "http://127.0.0.1:8080",
            active = !state.isMinimized,
            now = System::currentTimeMillis,
            timeLabel = ::timeLabel,
            connect = ::connectDashboard,
        )
    }
}
