package com.dino.holeshield.prototype

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Charcoal = Color(0xff171717)
private val Panel = Color(0xff222222)
private val Border = Color(0xff3a3a3a)
private val Ink = Color(0xfff2f2f2)
private val Muted = Color(0xffc1c1c1)
private val Violet = Color(0xffc9b5ff)
private val Coral = Color(0xffffaca9)
private val Amber = Color(0xfff5c98b)
private val Rounded = RoundedCornerShape(14.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueryLog(
    initialServer: String,
    television: Boolean = false,
    active: Boolean = true,
    now: () -> Long,
    timeLabel: (Long) -> String,
    connect: suspend (String, String, String) -> QuerySource,
    embeddedSource: QuerySource? = null,
    embeddedLabel: String = "",
    palette: androidx.compose.material3.ColorScheme? = null,
    export: ((Int, String) -> Unit)? = null,
    exportLabel: String = "Export",
    rowActions: @Composable (QueryRow) -> Unit = {},
    refreshRequest: Int = 0,
    warningColor: Color = Amber,
) {
    val demo = remember { if (embeddedSource == null) SampleSource(now()) else null }
    var source by remember(embeddedSource) { mutableStateOf(embeddedSource ?: checkNotNull(demo)) }
    var sourceName by remember { mutableStateOf("Sample data") }
    var address by remember { mutableStateOf(initialServer) }
    var serverPanel by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var connectionError by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(QueryFilter.All) }
    var offset by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var live by remember { mutableStateOf(true) }
    var rows by remember { mutableStateOf<List<QueryRow>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<QueryRow?>(null) }
    val listing = rememberLazyListState()
    var rowFocused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val serverFocus = remember { FocusRequester() }
    val filterFocus = remember { FocusRequester() }
    var connectionJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val isActive by rememberUpdatedState(active)

    fun atTop() = listing.firstVisibleItemIndex == 0 && listing.firstVisibleItemScrollOffset == 0
    fun invalidate() {
        loading = true
        error = ""
        offset = 0
    }

    LaunchedEffect(source, search, filter, offset, refresh, refreshRequest) {
        loading = true
        error = ""
        rows = emptyList()
        listing.scrollToItem(0)
        if (search.isNotBlank()) delay(250)
        while (!isActive) delay(250)
        suspend fun fetch(automatic: Boolean) {
            try {
                val page = withContext(Dispatchers.Default) { source.page(offset, search, filter) }
                if (!automatic || (atTop() && !listing.isScrollInProgress && !rowFocused && selected == null)) {
                    rows = page
                    error = ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not load queries."
                if (!automatic) rows = emptyList()
            } finally {
                loading = false
            }
        }
        fetch(false)
        while (true) {
            delay(5000)
            if (isActive && live && source !== demo && offset == 0 && !serverPanel && atTop() &&
                !listing.isScrollInProgress && !rowFocused && selected == null) fetch(true)
        }
    }

    val colors = palette ?: darkColorScheme(
        primary = Violet, onPrimary = Color(0xff23183d), secondary = Violet,
        secondaryContainer = Color(0xff35275c), onSecondaryContainer = Ink,
        surface = Panel, onSurface = Ink, onSurfaceVariant = Muted, outline = Border,
        background = Charcoal, onBackground = Ink, error = Coral,
    )
    MaterialTheme(colorScheme = colors) {
        val Violet = colors.primary
        val Muted = colors.onSurfaceVariant
        val Border = colors.outline
        val Panel = colors.surface
        val Coral = colors.error
        Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
            BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
                val wide = maxWidth >= (if (embeddedSource == null) 820 else 690).dp && !television
                val pad = when {
                    television -> 32.dp
                    embeddedSource != null -> 24.dp
                    wide -> 28.dp
                    else -> 14.dp
                }
                Column(
                    Modifier.fillMaxSize().padding(horizontal = pad,
                        vertical = if (television) 22.dp else if (embeddedSource != null) 20.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            if (embeddedSource == null) Text("HOLE SHIELD / PROTOTYPE",
                                color = Violet, letterSpacing = 1.5.sp, style = MaterialTheme.typography.labelSmall)
                            Text("Query log", fontWeight = FontWeight.Bold,
                                style = if (embeddedSource == null && (wide || television))
                                    MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall)
                            if (embeddedSource != null) Text(embeddedLabel, color = Muted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (embeddedSource == null) {
                            FocusButton("Server", modifier = Modifier.focusRequester(serverFocus)) {
                                connectionError = ""
                                serverPanel = true
                            }
                        }
                        if (export != null) FocusButton(exportLabel) { export(filter.ordinal, search.trim()) }
                    }
                    if (embeddedSource == null) Text(sourceName, color = Muted,
                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Surface(shape = Rounded, border = BorderStroke(1.dp, Border), color = Panel) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            OutlinedTextField(
                                value = search,
                                onValueChange = { search = it; invalidate() },
                                label = { Text("Search domain or client") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().onPreviewKeyEvent {
                                    when {
                                        it.type != KeyEventType.KeyDown -> false
                                        television && it.key == Key.DirectionDown -> filterFocus.requestFocus()
                                        television && it.key == Key.DirectionUp -> serverFocus.requestFocus()
                                        it.key == Key.Escape && search.isNotEmpty() -> {
                                            search = ""; invalidate(); true
                                        }
                                        else -> false
                                    }
                                },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                QueryFilter.entries.forEach { value ->
                                    FocusButton(value.label, selected = value == filter, modifier =
                                        if (value == QueryFilter.All) Modifier.focusRequester(filterFocus) else Modifier) {
                                        if (filter != value) { filter = value; invalidate() }
                                    }
                                }
                                if (wide || television) {
                                    Spacer(Modifier.weight(1f))
                                    FocusButton(if (live) "Live on" else "Live off", selected = live) { live = !live }
                                    FocusButton("Refresh") { refresh++ }
                                }
                            }
                        }
                    }
                    Surface(Modifier.weight(1f).fillMaxWidth(), shape = Rounded, border = BorderStroke(1.dp, Border), color = Panel) {
                        Column {
                            if (wide) TableHeader()
                            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (rows.isEmpty() && !loading) {
                                Text(error.ifBlank { "No matching queries." }, Modifier.padding(20.dp), color = Muted)
                            }
                            LazyColumn(
                                Modifier.weight(1f).fillMaxWidth().onFocusChanged { rowFocused = it.hasFocus },
                                state = listing,
                            ) {
                                items(rows.size) { index ->
                                    QueryItem(rows[index], wide, television, timeLabel, warningColor) {
                                        selected = rows[index]
                                    }
                                    HorizontalDivider(color = Border.copy(alpha = .65f))
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        FocusButton("Newer", enabled = offset > 0 && !loading) { offset = (offset - PAGE_SIZE).coerceAtLeast(0) }
                        FocusButton("Older", enabled = rows.size == PAGE_SIZE && !loading && error.isEmpty()) { offset += PAGE_SIZE }
                        if (!wide && !television) FocusButton(if (live) "Live" else "Paused", selected = live) { live = !live }
                        Spacer(Modifier.weight(1f))
                        Text(when {
                            loading -> "Loading…"
                            error.isNotEmpty() -> error
                            rows.isEmpty() -> "0 matches"
                            offset == 0 && rows.size == 1 -> "1 query"
                            else -> "${offset + 1}–${offset + rows.size}"
                        }, color = if (error.isEmpty()) Muted else Coral, maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (wide || television) Text(
                        if (live && (offset != 0 || !atTop() || rowFocused)) "Live refresh paused while browsing"
                        else "Newest first · select any row for details",
                        color = Muted, style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            if (serverPanel && demo != null) {
                var username by remember { mutableStateOf("") }
                var password by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { connectionJob?.cancel(); connecting = false; serverPanel = false },
                    title = { Text("Connect to Hole Shield") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Read-only access to an existing dashboard. Use HTTPS or a trusted LAN.", color = Muted)
                            OutlinedTextField(address, { address = it }, singleLine = true,
                                label = { Text("Dashboard URL") })
                            OutlinedTextField(username, { username = it }, singleLine = true,
                                label = { Text("Username (if required)") })
                            OutlinedTextField(password, { password = it }, singleLine = true,
                                label = { Text("Password (if required)") }, visualTransformation = PasswordVisualTransformation())
                            if (connectionError.isNotEmpty()) Text(connectionError, color = Coral)
                        }
                    },
                    confirmButton = {
                        FocusButton(if (connecting) "Connecting…" else "Connect", enabled = !connecting && address.isNotBlank()) {
                            connectionError = ""
                            connecting = true
                            val target = address.trim()
                            connectionJob = scope.launch {
                                try {
                                    source = connect(target, username, password)
                                    sourceName = "Connected dashboard"
                                    password = ""
                                    invalidate()
                                    serverPanel = false
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    connectionError = e.message ?: "Could not connect."
                                } finally {
                                    connecting = false
                                }
                            }
                        }
                    },
                    dismissButton = {
                        FocusButton("Use samples", enabled = !connecting) {
                            source = demo
                            sourceName = "Sample data"
                            invalidate()
                            refresh++
                            serverPanel = false
                        }
                    },
                )
            }
            selected?.let { row ->
                AlertDialog(
                    onDismissRequest = { selected = null },
                    title = { Text(row.domain) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(timeLabel(row.epochMillis))
                            Text("Client: ${row.client} (${row.address})")
                            Text("${row.type} · ${row.status} · ${row.response.ifBlank { "—" }}")
                            Text("Upstream: ${row.upstream.ifBlank { "—" }}")
                            Text("Category: ${row.category.ifBlank { "—" }}")
                            Text("Latency: ${row.latencyMs?.let { "${kotlin.math.round(it * 10) / 10} ms" } ?: "—"}")
                            Text("Rule: ${row.rule.ifBlank { "—" }}")
                            rowActions(row)
                        }
                    },
                    confirmButton = { FocusButton("Close") { selected = null } },
                )
            }
        }
    }
}

@Composable
private fun FocusButton(
    label: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    click: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = click, enabled = enabled,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (selected || focused) colors.primary else colors.onSurface,
            containerColor = if (selected) colors.primary.copy(alpha = .12f) else Color.Transparent,
        ),
        border = BorderStroke(if (focused) 2.dp else 1.dp,
            if (focused || selected) colors.primary else colors.outline),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    ) { Text(label, maxLines = 1) }
}

@Composable
private fun TableHeader() {
    val Muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
        .padding(horizontal = 14.dp, vertical = 9.dp)) {
        Text("DOMAIN", Modifier.weight(3f), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("CLIENT", Modifier.weight(1.5f), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("STATUS", Modifier.weight(1.4f), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("TYPE", Modifier.weight(.65f), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("TIME", Modifier.weight(1.1f), color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun QueryItem(
    row: QueryRow, wide: Boolean, television: Boolean, time: (Long) -> String,
    warningColor: Color, open: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val Muted = colors.onSurfaceVariant
    Surface(
        onClick = open, modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        color = if (focused) colors.surfaceVariant else colors.surface,
        border = if (focused) BorderStroke(2.dp, colors.primary) else null,
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (television) 62.dp else 48.dp)
            .padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            val statusColor = if (row.blocked) colors.error
                else if (row.status == "ERROR") warningColor else colors.primary
            Column(Modifier.weight(3f)) {
                Text(row.domain, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                if (!wide) Text("${row.client} · ${row.type} · ${time(row.epochMillis)}", color = Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            }
            if (wide) Text(row.client, Modifier.weight(1.5f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
            Box(if (wide) Modifier.weight(1.4f) else Modifier.padding(start = 8.dp)) {
                Text(row.status.ifBlank { "—" },
                    Modifier.clip(RoundedCornerShape(20.dp)).background(statusColor.copy(alpha = .12f))
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall)
            }
            if (wide) {
                Text(row.type, Modifier.weight(.65f), color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(time(row.epochMillis), Modifier.weight(1.1f), color = Muted,
                    maxLines = 1, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
