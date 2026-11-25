package com.cnt.aashot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private data class ScanRow(val thumb: Bitmap, val ratio: Float, val note: String)

    private data class Ui(
        val running: Boolean = false,
        val granted: Boolean = false,
        val displays: Int = 0,
        val busy: Boolean = false,
        val msg: String? = null,
        val last: ScanRow? = null,
        val scans: List<ScanRow> = emptyList()
    )

    private val ui = mutableStateOf(Ui())

    // Survives activity recreation so a capture never dies on a rotate.
    private companion object {
        val main = Handler(Looper.getMainLooper())
        val exec = Executors.newSingleThreadExecutor()
    }

    private val onReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val onDead = Shizuku.OnBinderDeadListener { refresh() }
    private val onPerm = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addBinderReceivedListenerSticky(onReceived)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPerm)
        setContent { App() }
        refresh()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(onPerm)
        Shizuku.removeBinderDeadListener(onDead)
        Shizuku.removeBinderReceivedListener(onReceived)
    }

    private fun refresh() {
        exec.execute {
            val snap = try {
                CaptureEngine.status()
            } catch (t: Throwable) {
                CaptureEngine.Snapshot(false, false, 0)
            }
            main.post {
                ui.value = ui.value.copy(
                    running = snap.shizukuRunning,
                    granted = snap.hasPermission,
                    displays = snap.displayCount
                )
            }
        }
    }

    private fun capture() {
        if (ui.value.busy) return
        ui.value = ui.value.copy(busy = true, msg = "Capturing...")
        exec.execute {
            val result = try {
                CaptureEngine.captureAndSave(applicationContext)
            } catch (t: Throwable) {
                null to listOf(CaptureEngine.Attempt("error", t.message ?: "unknown error"))
            }
            main.post {
                val (saved, attempts) = result
                val row = saved?.let { s ->
                    thumbFromUri(applicationContext, s.uri, 720)?.let { t ->
                        ScanRow(t, s.width.toFloat() / s.height, "Saved ${s.width}x${s.height} from ${s.label}")
                    }
                }
                ui.value = ui.value.copy(
                    busy = false,
                    last = row,
                    msg = attempts.joinToString("\n") { "[${it.label}] ${it.verdict}" }
                )
                refresh()
            }
        }
    }

    private fun scan() {
        if (ui.value.busy) return
        ui.value = ui.value.copy(busy = true, msg = "Capturing every display (a few seconds)...")
        exec.execute {
            val result = try {
                CaptureEngine.scanAll(applicationContext)
            } catch (t: Throwable) {
                emptyList<CaptureEngine.Saved>() to listOf(CaptureEngine.Attempt("error", t.message ?: "unknown error"))
            }
            main.post {
                val (savedList, attempts) = result
                val rows = savedList.mapNotNull { s ->
                    thumbFromUri(applicationContext, s.uri, 360)?.let { t ->
                        ScanRow(t, s.width.toFloat() / s.height, "${s.width}x${s.height} from ${s.label}")
                    }
                }
                ui.value = ui.value.copy(
                    busy = false,
                    scans = rows,
                    msg = attempts.joinToString("\n") { "[${it.label}] ${it.verdict}" }
                )
                refresh()
            }
        }
    }

    private fun thumbFromUri(context: Context, uri: Uri, targetW: Int): Bitmap? = try {
        context.contentResolver.openInputStream(uri)?.use { ins ->
            BitmapFactory.decodeStream(ins)?.let { downscale(it, targetW) }
        }
    } catch (t: Throwable) {
        null
    }

    private fun downscale(bm: Bitmap?, targetW: Int): Bitmap {
        if (bm == null) return Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        if (bm.width <= targetW) return bm
        val h = (bm.height.toLong() * targetW / bm.width).toInt()
        return Bitmap.createScaledBitmap(bm, targetW, h, true)
    }

    @Suppress("FunctionName")
    @Composable
    private fun App() {
        MaterialTheme(colorScheme = darkColorScheme()) {
            Surface(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("AAShot", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Screenshots of the Android Auto car screen",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Card {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusLine(
                                ok = ui.value.running,
                                okText = "Shizuku running",
                                badText = "Shizuku not running"
                            )
                            StatusLine(
                                ok = ui.value.granted,
                                okText = "Permission granted",
                                badText = "Permission not granted"
                            )
                            Text(
                                "Displays: ${ui.value.displays}" + if (ui.value.displays > 1) " (car screen connected)" else " (phone only; connect Android Auto in the car)",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (ui.value.running && !ui.value.granted) {
                                Button(
                                    onClick = { try { Shizuku.requestPermission(7) } catch (t: Throwable) { refresh() } },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Grant Shizuku permission") }
                            }
                        }
                    }

                    Button(
                        enabled = ui.value.granted && !ui.value.busy,
                        onClick = { capture() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                    ) {
                        if (ui.value.busy) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Text("Capture car screen", fontSize = 17.sp)
                    }

                    ui.value.msg?.let {
                        Text(it, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    ui.value.last?.let { ShotRow(it) }

                    if (ui.value.granted) {
                        OutlinedButton(
                            enabled = !ui.value.busy,
                            onClick = { scan() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Scan every display (diagnostic)") }
                        for (row in ui.value.scans) ShotRow(row)
                    }

                    Text(
                        "Setup: start Shizuku, then tap Grant. " +
                            "In the car: plug in so Android Auto starts, then tap Capture. " +
                            "Shots land in Photos under Pictures/AndroidAuto. " +
                            "After a phone reboot: re-enable Wireless debugging in Developer options and start Shizuku again.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    @Suppress("FunctionName")
    @Composable
    private fun StatusLine(ok: Boolean, okText: String, badText: String) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).background(if (ok) Color(0xFF4ADE80) else Color(0xFFF87171), RoundedCornerShape(5.dp)))
            Text(if (ok) okText else badText, fontSize = 15.sp)
        }
    }

    @Suppress("FunctionName")
    @Composable
    private fun ShotRow(row: ScanRow) {
        Card {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Image(
                    bitmap = row.thumb.asImageBitmap(),
                    contentDescription = "AAShot screenshot: ${row.note}",
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(row.ratio)
                        .background(Color(0xFF111111), RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.FillWidth
                )
                Spacer(Modifier.height(8.dp))
                Text(row.note, fontSize = 13.sp)
            }
        }
    }
}
