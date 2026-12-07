package io.github.rosgardius.qolissen.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.grakovne.lissen.R

/** A question with [dismiss] (No unless given) and [confirm]. */
@Composable
fun ConfirmDialog(
  title: String,
  text: String,
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  dismiss: String = stringResource(R.string.qol_downloads_no),
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    // both buttons in one row, composed as they stand: Material composes the confirm button first
    confirmButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onDismiss) { Text(dismiss) }
        TextButton(onClick = {
          onDismiss()
          onConfirm()
        }) { Text(confirm) }
      }
    },
  )
}
