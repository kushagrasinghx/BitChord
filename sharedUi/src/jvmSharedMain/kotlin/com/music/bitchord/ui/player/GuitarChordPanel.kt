package com.music.azmusic.ui.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.util.Locale

/** An honest, offline ChordPro notebook, not an invented automatic chord lookup. */
@Composable
internal fun GuitarChordPanel(trackKey: String) {
    val id = Locale.getDefault().language == "id"
    var open by rememberSaveable(trackKey) { mutableStateOf(false) }
    var chart by rememberSaveable(trackKey) { mutableStateOf("") }
    var shift by rememberSaveable(trackKey) { mutableIntStateOf(0) }
    var editing by rememberSaveable(trackKey) { mutableStateOf(true) }
    TextButton(onClick = { open = true }) {
        Text(if (id) "Chord gitar · Transpose" else "Guitar chords · Transpose")
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(if (id) "Chord gitar" else "Guitar chords") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Text(
                        if (id) "Catatan manual sesi ini, bukan chord otomatis. Tempel format ChordPro: [C]Lirik [Am]lagu. Simpan salinan sebelum mengganti lagu."
                        else "Manual session notes, not automatic chords. Paste ChordPro: [C]Your [Am]lyrics. Keep a copy before changing tracks.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (editing) {
                        OutlinedTextField(
                            value = chart,
                            onValueChange = { chart = it.take(20_000) },
                            label = { Text("ChordPro") },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 280.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        )
                    } else {
                        SelectionChart(chart, shift, id)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { shift = (shift - 1).coerceAtLeast(-12) }, enabled = shift > -12) { Text("−") }
                        TextButton(onClick = { shift = 0 }) { Text("${if (shift > 0) "+" else ""}$shift st · Reset") }
                        TextButton(onClick = { shift = (shift + 1).coerceAtMost(12) }, enabled = shift < 12) { Text("+") }
                    }
                    Text(if (id) "Transpose hanya mengubah chord, bukan audio. Capo: pilih fret sendiri."
                        else "Transpose changes chord symbols, not audio. Capo: choose your own fret.", style = MaterialTheme.typography.bodySmall)
                }
            },
            dismissButton = {
                TextButton(onClick = { editing = !editing }) {
                    Text(if (editing) { if (id) "Lihat chord" else "Preview" } else { if (id) "Edit" else "Edit" })
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(if (id) "Selesai" else "Done") } },
        )
    }
}

@Composable
private fun SelectionChart(chart: String, shift: Int, id: Boolean) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(
            text = remember(chart, shift, id) {
                if (chart.isBlank()) { if (id) "Belum ada chord. Tambahkan melalui Edit." else "No chords yet. Add some using Edit." }
                else transposeChordPro(chart, shift)
            },
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(vertical = 16.dp),
        )
    }
}
