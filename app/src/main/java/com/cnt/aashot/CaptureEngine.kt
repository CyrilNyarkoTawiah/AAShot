package com.cnt.aashot

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Captures the Android Auto car screen via Shizuku (shell uid) and saves the
 * PNG into Pictures/AndroidAuto.
 *
 * Build-specific reality (S23 Ultra, One UI / Android 16, verified 25 Nov 2026):
 * `screencap -d` REJECTS small logical ids ("Display Id '0' is not valid"); it
 * accepts the 64-bit STABLE ids listed by `dumpsys SurfaceFlinger --display-id`.
 * So: parse that list, screencap each non-primary display by stable id, and
 * keep the landscape one (the car screen). Every attempt is logged and
 * reported to the UI so a failed car test is diagnosable without adb.
 */
object CaptureEngine {

    const val FOLDER = "Pictures/AndroidAuto"
    private const val TAG = "AAShot"

    data class Snapshot(val shizukuRunning: Boolean, val hasPermission: Boolean, val displayCount: Int)

    data class Saved(val label: String, val uri: Uri, val width: Int, val height: Int)

    /** One capture attempt, always reported to the UI verbatim. */
    data class Attempt(val label: String, val verdict: String)

    fun status(): Snapshot {
        val running = try { Shizuku.pingBinder() } catch (t: Throwable) { false }
        val granted = try {
            running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) { false }
        return Snapshot(running, granted, if (granted) displays().size else 0)
    }

    /** The Shizuku service binder (shell-uid remote). Every call can throw RemoteException. */
    private fun shizukuService(): IShizukuService? {
        val binder = Shizuku.getBinder() ?: return null
        return IShizukuService.Stub.asInterface(ShizukuBinderWrapper(binder))
    }

    /**
     * Run a shell command via Shizuku; returns stdout+stderr merged.
     * null = the exec itself failed; "" = success with no output.
     */
    fun runShell(cmd: String): String? = try {
        val svc = shizukuService() ?: return null
        val p = svc.newProcess(arrayOf("sh", "-c", "$cmd 2>&1"), null, null)
        val out = ParcelFileDescriptor.AutoCloseInputStream(p.inputStream).readBytes().toString(Charsets.UTF_8)
        p.waitFor()
        out.trim()
    } catch (t: Throwable) {
        null
    }

    /** Exec a command and return raw stdout bytes (stderr drained separately, never merged). */
    private fun execBytes(argv: Array<String>): ByteArray? = try {
        val svc = shizukuService() ?: return null
        val p = svc.newProcess(argv, null, null)
        Thread { ParcelFileDescriptor.AutoCloseInputStream(p.errorStream).readBytes() }
            .apply { isDaemon = true }.start()
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(p.inputStream).readBytes()
        p.waitFor()
        bytes
    } catch (t: Throwable) {
        null
    }

    data class DisplayInfo(val stableId: String, val label: String, val isPrimary: Boolean)

    /**
     * Every display SurfaceFlinger knows about, e.g.
     * `Display 4630947093241269891 (HWC display 0): port=131 ...`.
     * The built-in screen is the "(HWC display 0)" entry; virtual displays
     * (the AA car screen) appear here while connected.
     * The id is kept as a STRING: stable ids are unsigned 64-bit values that
     * overflow both Int and signed Long when parsed numerically
     * (e.g. 11529215046507066639 > Long.MAX_VALUE). screencap accepts the
     * string form directly.
     */
    fun displays(): List<DisplayInfo> =
        runShell("dumpsys SurfaceFlinger --display-id").orEmpty()
            .lines()
            .filter { it.startsWith("Display ") }
            .mapNotNull { line ->
                val m = Regex("Display (\\d+) \\(([^)]*)\\)").find(line) ?: return@mapNotNull null
                val label = m.groupValues[2].trim().ifEmpty { "?" }
                DisplayInfo(m.groupValues[1], label, label.contains("HWC display 0"))
            }

    /** screencap one display by its stable id (string form of the unsigned 64-bit value). */
    private fun captureDisplay(stableId: String): ByteArray? =
        execBytes(arrayOf("screencap", "-d", stableId, "-p"))

    private fun isPng(b: ByteArray): Boolean = b.size > 1000 &&
        b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() &&
        b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()

    /** Returns null when usable, otherwise the fraction of lit pixels (0.0 = all black). */
    private fun blackFraction(bm: Bitmap): Double {
        val w = 64
        val h = (64.0 * bm.height / bm.width).toInt().coerceIn(8, 128)
        val small = Bitmap.createScaledBitmap(bm, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        var lit = 0
        for (c in px) {
            val lum = (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)
            if (lum > 30) lit++
        }
        return 1.0 - lit.toDouble() / px.size
    }

    /**
     * Capture every display once, report each verdict, then save ONE composite
     * image shaped like the physical car screen: the largest landscape display
     * (AA main content) on top, plus every wide bar-like strip (AA's own bottom
     * bar, ~10:1 aspect, e.g. 800x80) stacked underneath and width-normalized.
     * The car presents the main area and the AA bar as SEPARATE virtual
     * displays, so stitching is what makes the shot match the full screen.
     */
    fun captureAndSave(context: Context): Pair<Saved?, List<Attempt>> {
        val attempts = mutableListOf<Attempt>()
        var bestArea = -1L
        var bestDisplay: DisplayInfo? = null
        var bestBm: Bitmap? = null
        val strips = mutableListOf<Pair<DisplayInfo, Bitmap>>()
        for (d in displays()) {
            val png = captureDisplay(d.stableId)
            if (png == null || !isPng(png)) {
                attempts += Attempt(d.label, "capture failed (no PNG; screencap refused this display)")
                Log.i(TAG, "display ${d.stableId} ${d.label}: screencap failed")
                continue
            }
            val bm = BitmapFactory.decodeByteArray(png, 0, png.size)
            if (bm == null) {
                attempts += Attempt(d.label, "capture returned garbage (could not decode)")
                Log.i(TAG, "display ${d.stableId} ${d.label}: decode failed")
                continue
            }
            val black = blackFraction(bm)
            if (black > 0.99) {
                attempts += Attempt(d.label, "${bm.width}x${bm.height} but ALL BLACK (secure display?)")
                Log.i(TAG, "display ${d.stableId} ${d.label}: black ${"%.2f".format(black)}")
                continue
            }
            if (bm.width <= bm.height) {
                attempts += Attempt(d.label, "${bm.width}x${bm.height} portrait (phone screen, skipped)")
                Log.i(TAG, "display ${d.stableId} ${d.label}: portrait, skipped")
                continue
            }
            val isBar = bm.width >= bm.height * 4
            if (isBar) {
                strips += d to bm
                attempts += Attempt(d.label, "${bm.width}x${bm.height} (AA bar, stitching below)")
                Log.i(TAG, "display ${d.stableId} ${d.label}: bar ${bm.width}x${bm.height}, will stitch")
            } else {
                val area = bm.width.toLong() * bm.height
                if (area > bestArea) {
                    bestArea = area
                    bestDisplay = d
                    bestBm = bm
                    attempts += Attempt(d.label, "${bm.width}x${bm.height} (main display)")
                } else {
                    attempts += Attempt(d.label, "${bm.width}x${bm.height} (smaller than the main display, skipped)")
                }
                Log.i(TAG, "display ${d.stableId} ${d.label}: candidate ${bm.width}x${bm.height}")
            }
        }
        if (bestDisplay == null && strips.isNotEmpty()) {
            // No main display this session; save the biggest bar alone.
            val i = strips.indices.maxBy { strips[it].second.width.toLong() * strips[it].second.height }
            val (d, bm) = strips.removeAt(i)
            bestDisplay = d
            bestBm = bm
        }
        val d = bestDisplay ?: return null to attempts
        val bm = bestBm!!

        var compW = bm.width
        var compH = bm.height
        val scaled = strips.map { (sd, sb) ->
            val sh = (sb.height.toDouble() * compW / sb.width).roundToInt().coerceAtLeast(1)
            Triple(sd, Bitmap.createScaledBitmap(sb, compW, sh, true), sh)
        }
        compH += scaled.sumOf { it.third }
        val outPng: ByteArray = if (scaled.isEmpty()) {
            // Nothing to stitch; keep the raw PNG bytes.
            captureDisplay(d.stableId) ?: run {
                val bos = ByteArrayOutputStream()
                bm.compress(Bitmap.CompressFormat.PNG, 100, bos)
                bos.toByteArray()
            }
        } else {
            val composite = Bitmap.createBitmap(compW, compH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(composite)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bm, 0f, 0f, null)
            var y = bm.height
            for ((_, sb, _) in scaled) {
                canvas.drawBitmap(sb, 0f, y.toFloat(), null)
                y += sb.height
            }
            val bos = ByteArrayOutputStream()
            composite.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
        val uri = savePng(context, outPng, mediaName(uiLabel(d)))
        if (uri == null) {
            attempts += Attempt(d.label, "capture OK but saving to Photos failed")
            return null to attempts
        }
        val note = if (scaled.isEmpty()) "" else " (bar stitched)"
        attempts += Attempt(d.label, "SAVED ${compW}x${compH}$note to Pictures/AndroidAuto")
        Log.i(TAG, "display ${d.stableId} ${d.label}: saved ${compW}x${compH}$note")
        return Saved(uiLabel(d), uri, compW, compH) to attempts
    }

    /**
     * Diagnostic: capture every display and save every usable one (portrait
     * phone-screen shots included, so you can see what each display holds).
     */
    fun scanAll(context: Context): Pair<List<Saved>, List<Attempt>> {
        val saved = mutableListOf<Saved>()
        val attempts = mutableListOf<Attempt>()
        for (d in displays()) {
            val png = captureDisplay(d.stableId)
            if (png == null || !isPng(png)) {
                attempts += Attempt(d.label, "capture failed")
                continue
            }
            val bm = BitmapFactory.decodeByteArray(png, 0, png.size)
            if (bm == null) {
                attempts += Attempt(d.label, "garbage capture")
                continue
            }
            val black = blackFraction(bm)
            if (black > 0.99) {
                attempts += Attempt(d.label, "${bm.width}x${bm.height} ALL BLACK (secure display?)")
                continue
            }
            val uri = savePng(context, png, mediaName(uiLabel(d)))
            if (uri == null) {
                attempts += Attempt(d.label, "save failed")
                continue
            }
            attempts += Attempt(d.label, "${bm.width}x${bm.height} saved")
            saved += Saved(uiLabel(d), uri, bm.width, bm.height)
        }
        return saved to attempts
    }

    /** Distinguishing name: labels repeat ("Virtual display" x3 in the car), so append the id tail. */
    private fun uiLabel(d: DisplayInfo): String = "${d.label}_${d.stableId.takeLast(4)}"

    /** Short, sortable file name: AAShot_20261125_153000_(HWC display 0).png style. */
    private fun mediaName(label: String): String {
        val safe = label.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(40)
        return "AAShot_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_" + safe
    }

    fun savePng(context: Context, png: ByteArray, name: String): Uri? {
        val resolver = context.contentResolver
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        resolver.openOutputStream(uri)?.use { it.write(png) } ?: return null
        resolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null)
        return uri
    }
}
