package tech.bimacreative.pacetara.wear

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private val Orange = Color(0xFFFF6B2C)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Lari yang belum diterima HP dikirim ulang setiap aplikasi dibuka.
        lifecycleScope.launch { RunSync.pushAll(applicationContext) }
        setContent { MaterialTheme { RunScreen() } }
    }
}

@Composable
private fun RunScreen() {
    val ctx = LocalContext.current
    val s by RunService.state.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var confirming by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            message = null
            RunService.send(ctx, RunService.ACTION_START)
        } else {
            message = "Izin lokasi dibutuhkan untuk merekam rute"
        }
    }

    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                s.status == RunStatus.IDLE -> {
                    Text("PaceTara", fontWeight = FontWeight.Bold, color = Orange)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            confirming = false
                            permissions.launch(
                                buildList {
                                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    add(heartRatePermission)
                                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                                }.toTypedArray(),
                            )
                        },
                        modifier = Modifier.padding(4.dp),
                        colors = ButtonDefaults.buttonColors(backgroundColor = Orange),
                    ) { Text("Mulai") }
                    val pending = remember(now) { RunSync.pendingDir(ctx).list()?.count { it.endsWith(".json") } ?: 0 }
                    val note = message ?: if (pending > 0) "$pending lari menunggu HP tersambung" else "Lari terunggah lewat aplikasi PaceTara di HP"
                    Spacer(Modifier.height(6.dp))
                    Text(note, fontSize = 11.sp, textAlign = TextAlign.Center)
                }
                confirming -> {
                    Text("Simpan lari?", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { confirming = false; RunService.send(ctx, RunService.ACTION_DISCARD) }, colors = ButtonDefaults.secondaryButtonColors()) {
                            Text("Buang", fontSize = 11.sp)
                        }
                        Button(onClick = { confirming = false }, colors = ButtonDefaults.secondaryButtonColors()) {
                            Text("Batal", fontSize = 11.sp)
                        }
                        Button(onClick = { confirming = false; RunService.send(ctx, RunService.ACTION_SAVE) }, colors = ButtonDefaults.buttonColors(backgroundColor = Orange)) {
                            Text("Simpan", fontSize = 11.sp)
                        }
                    }
                }
                else -> {
                    val activeS = s.activeNow(now) / 1000
                    Text(duration(activeS), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text(String.format(Locale.US, "%.2f km", s.distanceM / 1000), fontSize = 18.sp)
                    Text(
                        "${pace(activeS, s.distanceM)} /km · ${s.heartRate?.let { "$it bpm" } ?: "-- bpm"}",
                        fontSize = 12.sp,
                    )
                    if (s.status == RunStatus.PAUSED) Text("Dijeda", fontSize = 11.sp, color = Orange)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (s.status == RunStatus.RUNNING) {
                            Button(onClick = { RunService.send(ctx, RunService.ACTION_PAUSE) }, colors = ButtonDefaults.secondaryButtonColors()) {
                                Text("Jeda", fontSize = 11.sp)
                            }
                        } else {
                            Button(onClick = { RunService.send(ctx, RunService.ACTION_RESUME) }, colors = ButtonDefaults.buttonColors(backgroundColor = Orange)) {
                                Text("Lanjut", fontSize = 11.sp)
                            }
                        }
                        Button(
                            onClick = {
                                RunService.send(ctx, RunService.ACTION_PAUSE)
                                confirming = true
                            },
                            colors = ButtonDefaults.secondaryButtonColors(),
                        ) { Text("Selesai", fontSize = 11.sp) }
                    }
                }
            }
        }
    }
}

private fun duration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

/** Pace rata-rata; kosong sampai 100 m pertama (sama dengan HP). */
private fun pace(activeS: Long, distanceM: Double): String {
    if (distanceM < 100 || activeS <= 0) return "--:--"
    val secPerKm = (activeS / (distanceM / 1000)).toLong()
    return String.format(Locale.US, "%d:%02d", secPerKm / 60, secPerKm % 60)
}
