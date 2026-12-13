package bg.smartsketcher.kids.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import bg.smartsketcher.kids.ble.ScannedBleDevice
import kotlinx.coroutines.launch

@Composable
fun BleDiagnosticsDialog(
    strings: AppStrings,
    devices: List<ScannedBleDevice>,
    debugLog: List<String>,
    onScanNearby: suspend () -> Unit,
    onConnectAddress: (address: String, name: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var scanning by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBF5)),
            border = BorderStroke(2.dp, Color(0xFF7B1FA2)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    strings.bleDiagTitle,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color(0xFF4A148C),
                )

                Text(
                    strings.bleDiagHint,
                    fontSize = 12.sp,
                    color = Color(0xFF5D4037),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !scanning,
                        onClick = {
                            scope.launch {
                                scanning = true
                                onScanNearby()
                                scanning = false
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7B1FA2)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (scanning) strings.bleScanning else strings.bleDiagScanBtn, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        enabled = debugLog.isNotEmpty(),
                        onClick = {
                            clipboard.setText(AnnotatedString(debugLog.joinToString("\n")))
                            copied = true
                        },
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(if (copied) strings.bleDiagCopied else strings.bleDiagCopyBtn, fontSize = 12.sp)
                    }
                }

                // Nearby BLE devices list with direct tap-to-connect
                Text(
                    strings.bleDiagDevicesHeader(devices.size),
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = Color(0xFF4A148C),
                )

                if (devices.isEmpty()) {
                    Text(
                        strings.bleDiagNoDevices,
                        fontSize = 12.sp,
                        color = Color.Gray,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 170.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(devices, key = { it.address }) { dev ->
                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (dev.matchesProjector) Color(0xFFE8F5E9) else Color.White,
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (dev.matchesProjector) Color(0xFF2E7D32) else Color(0xFFE0E0E0),
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            dev.name ?: "(unnamed BLE)",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            buildString {
                                                append("${dev.address} • ${dev.rssi} dBm")
                                                if (dev.advertisedUuids.isNotEmpty()) {
                                                    append(" • ${dev.advertisedUuids.joinToString(",")}")
                                                }
                                            },
                                            fontSize = 11.sp,
                                            color = Color.DarkGray,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Button(
                                        onClick = {
                                            onDismiss()
                                            onConnectAddress(dev.address, dev.name)
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (dev.matchesProjector) Color(0xFF2E7D32) else Color(0xFF5E35B1),
                                        ),
                                        modifier = Modifier.height(32.dp),
                                    ) {
                                        Text(strings.btnConnect, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // Live step-by-step BLE diagnostic log
                Text(
                    strings.bleDiagLogHeader,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = Color(0xFF4A148C),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp, max = 140.dp)
                        .background(Color(0xFF212121), RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp),
                ) {
                    Text(
                        if (debugLog.isEmpty()) "(no BLE events yet)" else debugLog.joinToString("\n"),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = Color(0xFFE0E0E0),
                    )
                }

                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.btnClose)
                }
            }
        }
    }
}
