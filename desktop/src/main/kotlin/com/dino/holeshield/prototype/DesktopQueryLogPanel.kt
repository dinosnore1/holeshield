package com.dino.holeshield.prototype

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.event.HierarchyEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.JPanel
import javax.swing.Scrollable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DesktopQueryLogPanel : JPanel(BorderLayout()), Scrollable {
    interface Data {
        fun page(offset: Int, length: Int, filter: Int, search: String): List<QueryRow>
        fun export(filter: Int, search: String)
        fun copy(domain: String)
        fun rule(domain: String, allow: Boolean)
    }

    private var feed by mutableStateOf<Feed?>(null)
    private var palette by mutableStateOf(darkColorScheme())
    private var warningColor by mutableStateOf(Color.Unspecified)
    private var active by mutableStateOf(false)
    private var refreshRequest by mutableIntStateOf(0)
    private var refreshEnabled = true

    private class Feed(val data: Data, val label: String, val exportLabel: String) : QuerySource {
        override suspend fun page(offset: Int, search: String, filter: QueryFilter) =
            withContext(Dispatchers.IO) { data.page(offset, PAGE_SIZE, filter.ordinal, search) }
    }

    init {
        val view = ComposePanel()
        val time = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
        view.setContent {
            feed?.let { current ->
                key(current) {
                    QueryLog(
                        initialServer = "", now = System::currentTimeMillis,
                        active = active, timeLabel = { time.format(Instant.ofEpochMilli(it)) },
                        connect = { _, _, _ -> error("Use desktop settings to change servers.") },
                        embeddedSource = current, embeddedLabel = current.label, palette = palette,
                        export = current.data::export, exportLabel = current.exportLabel,
                        rowActions = { row -> RowActions(current.data, row) },
                        refreshRequest = refreshRequest, warningColor = warningColor,
                    )
                }
            }
        }
        add(view, BorderLayout.CENTER)
        addHierarchyListener {
            if (it.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                active = isShowing && refreshEnabled
            }
        }
    }

    fun setData(data: Data, label: String, exportLabel: String) {
        feed = Feed(data, label, exportLabel)
    }

    fun setRefreshEnabled(enabled: Boolean) {
        refreshEnabled = enabled
        active = isShowing && enabled
    }

    fun refreshNow() {
        refreshRequest++
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = true
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = 16
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
        visibleRect.height

    fun setPalette(dark: Boolean, background: Int, surface: Int, focused: Int, ink: Int,
                   muted: Int, accent: Int, onAccent: Int, border: Int, danger: Int, warn: Int) {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        warningColor = Color(warn)
        palette = base.copy(
            background = Color(background), onBackground = Color(ink),
            surface = Color(surface), onSurface = Color(ink),
            surfaceVariant = Color(focused), onSurfaceVariant = Color(muted),
            surfaceContainer = Color(surface), surfaceContainerHigh = Color(surface),
            primary = Color(accent), onPrimary = Color(onAccent),
            outline = Color(border), error = Color(danger),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@androidx.compose.runtime.Composable
private fun RowActions(data: DesktopQueryLogPanel.Data, row: QueryRow) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { data.copy(row.domain) }) { Text("Copy domain") }
        OutlinedButton(onClick = { data.rule(row.domain, true) }) { Text("Allow") }
        OutlinedButton(onClick = { data.rule(row.domain, false) }) { Text("Block") }
    }
}
