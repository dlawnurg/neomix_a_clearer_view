package com.neomix.ai.glasses.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neomix.ai.glasses.MainUiState
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import com.neomix.ai.glasses.util.LogLevel

@Composable
fun LogsScreen(uiState: MainUiState) {
    val entries by DebugLogger.entries.collectAsStateWithLifecycle()
    var selectedCategory by remember { mutableStateOf<LogCategory?>(null) }
    var onlyErrorsAndWarnings by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val listState = rememberLazyListState()

    val warnErrorCount = remember(entries, selectedCategory) {
        entries.count {
            (selectedCategory == null || it.category == selectedCategory) &&
                (it.level == LogLevel.ERROR || it.level == LogLevel.WARN)
        }
    }

    val filtered = remember(entries, selectedCategory, onlyErrorsAndWarnings) {
        entries.filter { entry ->
            val catOk = selectedCategory == null || entry.category == selectedCategory
            val levelOk = !onlyErrorsAndWarnings || entry.level == LogLevel.ERROR || entry.level == LogLevel.WARN
            catOk && levelOk
        }
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty()) {
            listState.scrollToItem(filtered.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Live Debug Log (${filtered.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    onClick = {
                        val header = buildString {
                            appendLine("=== NeoMix AI Diagnostics ===")
                            appendLine("Device: ${uiState.glassesStatus.deviceName} (${uiState.glassesStatus.deviceAddress})")
                            appendLine("BLE: ${uiState.glassesStatus.connectionState} | FW: ${uiState.glassesStatus.firmwareVersion} | Bat: ${uiState.glassesStatus.batteryPercent}%")
                            appendLine("WiFi SSID: '${uiState.glassesStatus.wifiSsid}' | Mode: ${uiState.glassesStatus.wifiModeEnabled} | Sync: ${uiState.wifiSyncState}")
                            appendLine("AI Provider: ${uiState.settings.aiProvider} | Model: ${uiState.settings.geminiModel} | State: ${uiState.aiState}")
                            appendLine("Audio Route: ${uiState.audioRoute.activeRouteLabel}")
                            appendLine("=============================")
                        }
                        val body = DebugLogger.exportText(selectedCategory, onlyErrorsAndWarnings)
                        clipboard.setText(AnnotatedString(header + body))
                        Toast.makeText(context, "Copied ${filtered.size} log lines", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Copy", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    onClick = { DebugLogger.clear() }
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear", maxLines = 1, softWrap = false)
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            FilterChip(
                selected = onlyErrorsAndWarnings,
                onClick = { onlyErrorsAndWarnings = !onlyErrorsAndWarnings },
                leadingIcon = {
                    Icon(
                        Icons.Default.WarningAmber,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = { Text("Errors & Warn ($warnErrorCount)", maxLines = 1, softWrap = false) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFFF87171).copy(alpha = 0.22f),
                    selectedLabelColor = Color(0xFFFCA5A5),
                    selectedLeadingIconColor = Color(0xFFF87171)
                )
            )
            FilterChip(
                selected = selectedCategory == null,
                onClick = { selectedCategory = null },
                label = { Text("ALL") }
            )
            LogCategory.entries.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                    label = { Text(cat.name) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF070B14))
                .padding(8.dp)
        ) {
            if (filtered.isEmpty()) {
                Text(
                    text = "No log events yet. Trigger 'Hey Neo', 'Capture & Ask AI', or 'Enable & Sync' on Media tab, then tap Copy All.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { item ->
                        val color = when (item.level) {
                            LogLevel.ERROR -> Color(0xFFF87171)
                            LogLevel.WARN -> Color(0xFFFBBF24)
                            LogLevel.INFO -> Color(0xFFCBD5E1)
                        }
                        Text(
                            text = item.formatLine(),
                            color = color,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }
        }
    }
}
