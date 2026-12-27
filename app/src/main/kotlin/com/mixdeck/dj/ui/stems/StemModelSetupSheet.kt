package com.mixdeck.dj.ui.stems

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mixdeck.dj.model.StemModelState
import com.mixdeck.dj.stems.StemModelManager
import com.mixdeck.dj.ui.theme.MixDeckColors

@Composable
fun StemModelSetupSheet(
    visible: Boolean,
    modelState: StemModelState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onImportUri: (Uri) -> Unit,
    onRemoveModel: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val clipboard = LocalClipboardManager.current
    val onnxPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportUri(uri)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, MixDeckColors.Divider, RoundedCornerShape(14.dp)),
            color = MixDeckColors.Surface,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("AI STEM MODEL (HTDEMUCS V4)", color = MixDeckColors.TextPrimary, fontWeight = FontWeight.Black, fontSize = 14.sp)
                Text(
                    "MixDeck uses the real 4-stem HTDemucs ONNX model (~158 MB) to separate Vocals, Drums, Bass, and Other offline on your phone.",
                    color = MixDeckColors.TextSecondary,
                    fontSize = 11.sp,
                )

                // Direct URL box (copyable for sideloading)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MixDeckColors.Background)
                        .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("DIRECT DOWNLOAD LINK", color = MixDeckColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    Text(
                        StemModelManager.MODEL_URL,
                        color = MixDeckColors.DeckA,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "TAP TO COPY LINK",
                        color = MixDeckColors.SyncGreen,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            clipboard.setText(AnnotatedString(StemModelManager.MODEL_URL))
                        },
                    )
                }

                when (modelState) {
                    is StemModelState.Ready -> {
                        val mb = modelState.sizeBytes / (1024 * 1024)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MixDeckColors.SyncGreen.copy(alpha = 0.14f))
                                .border(0.5.dp, MixDeckColors.SyncGreen, RoundedCornerShape(8.dp))
                                .padding(10.dp),
                        ) {
                            Text(
                                "✓ Ready (${mb} MB · ${if (modelState.isCustomImport) "Imported .onnx" else "Verified SHA-256"})",
                                color = MixDeckColors.SyncGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        OutlinedButton(onClick = onRemoveModel, modifier = Modifier.fillMaxWidth()) {
                            Text("Remove Model", color = MixDeckColors.KillRed, fontSize = 12.sp)
                        }
                    }
                    is StemModelState.Downloading -> {
                        val readMb = modelState.bytesRead / (1024 * 1024)
                        val totMb = modelState.totalBytes / (1024 * 1024)
                        Text("Downloading… $readMb / $totMb MB (${(modelState.progress * 100).toInt()}%)", color = MixDeckColors.DeckA, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        LinearProgressIndicator(progress = { modelState.progress }, modifier = Modifier.fillMaxWidth(), color = MixDeckColors.DeckA)
                        OutlinedButton(onClick = onCancelDownload, modifier = Modifier.fillMaxWidth()) {
                            Text("Cancel Download", color = MixDeckColors.TextPrimary, fontSize = 12.sp)
                        }
                    }
                    is StemModelState.Verifying -> {
                        Text("Verifying model integrity & tensor signature…", color = MixDeckColors.AmberWarn, fontSize = 11.sp)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = MixDeckColors.AmberWarn)
                    }
                    is StemModelState.Error -> {
                        Text(modelState.message, color = MixDeckColors.KillRed, fontSize = 11.sp)
                        Button(
                            onClick = onDownload,
                            colors = ButtonDefaults.buttonColors(containerColor = MixDeckColors.DeckA, contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Retry Download (158 MB)", fontWeight = FontWeight.Bold)
                        }
                    }
                    StemModelState.Missing -> {
                        Button(
                            onClick = onDownload,
                            colors = ButtonDefaults.buttonColors(containerColor = MixDeckColors.DeckA, contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Download Model (158 MB)", fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (modelState !is StemModelState.Downloading && modelState !is StemModelState.Verifying) {
                    OutlinedButton(
                        onClick = { onnxPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Import Local .onnx File", color = MixDeckColors.TextPrimary, fontSize = 12.sp)
                    }
                }

                Spacer(Modifier.height(2.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        "CLOSE",
                        color = MixDeckColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(onClick = onDismiss).padding(8.dp),
                    )
                }
            }
        }
    }
}
