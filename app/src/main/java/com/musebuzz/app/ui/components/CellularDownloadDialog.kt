package com.musebuzz.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CellularDownloadDialog(
    onDismiss: () -> Unit,
    onDownloadNow: (alwaysAllow: Boolean) -> Unit,
    onWaitForWifi: () -> Unit
) {
    var alwaysAllow by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Download over mobile data?",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "You are currently connected to mobile data. Cellular downloads can consume your mobile data plan.",
                    color = Color.LightGray,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { alwaysAllow = !alwaysAllow }
                ) {
                    Checkbox(
                        checked = alwaysAllow,
                        onCheckedChange = { alwaysAllow = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = Color(0xFF10B981),
                            checkmarkColor = Color.White,
                            uncheckedColor = Color.Gray
                        )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Always allow cellular downloads",
                        color = Color.White,
                        fontSize = 13.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDownloadNow(alwaysAllow) }) {
                Text(
                    text = "Download Now",
                    color = Color(0xFF10B981),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onWaitForWifi) {
                Text(
                    text = "Wait for Wi-Fi",
                    color = Color.White
                )
            }
        },
        containerColor = Color(0xFF1E1B24)
    )
}
