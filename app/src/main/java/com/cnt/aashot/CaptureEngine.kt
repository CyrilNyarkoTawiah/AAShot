package com.cnt.aashot

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures the Android Auto car screen via Shizuku (shell uid) and saves the
 * PNG into Pictures/AndroidAuto.
 *
 * Build-specific reality (S23 Ultra, One UI / Android 16, verified 25 Nov 2026):
 * `screencap -d <logical id>` REJECTS ids 0/1/2 ("Display Id '0' is not valid").
 * This build's -d only accepts 64-bit stable display ids from
 * `dumpsys SurfaceFlinger --display-id`. So the engine does not guess ids at
 * all: `screencap -a` captures EVERY active display (physical and virtual) in
 * one call into /data/local/tmp (shell's own scratch), each file is read back
 * and validated, and the folder is cleaned up. The car screen is landscape,
 * the phone screen is portrait, which separates them cleanly.
 */
object CaptureEngine {

    const val FOLDER = "Pictures/AndroidAuto"
    private const val TMP_DIR = "/data/local/tmp/aashot"

    data class Snapshot(val shizukuRunning: Boolean, val hasPermission: Boolean, val displayCount: Int)

    data class Saved(val label: String, val uri: Uri, val width: Int, val height: Int, val png: ByteArray)

    fun status(): Snapshot {
        val running = try { Shizuku.pingBinder() } catch (t: Throwable) { false }
        val granted = try {
            running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) { false }
        return Snapshot(running, granted, if (granted) displayLines().size else 0)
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

    /**
     * Stable display ids from SurfaceFlinger, one line per display, e.g.
     * `Display 4630947093241269891 (HWC display 0): port=131 pnpId=QCM ...`.
     * Virtual displays (the AA car screen) appear here too while connected.
     */
    fun displayLines(): List<String> =
        runShell("dumpsys SurfaceFlinger --display-id").orEmpty()
            .lines()
            .filter { it.startsWith("Display ") }

    private fun isPng(b: ByteArray): Boolean = b.size > 1000 &&
        b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() &&
        b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()

    /** Reject garbage captures: must decode, be screen-sized and not pure black. */
    private fun plausible(bm: Bitmap): Boolean {
        if (bm.width < 600 || bm.height < 240) return false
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
        return lit > px.size / 100 // >1% lit pixels rejects the all-black failed frame
    }

    /**
     * One pass: `screencap -a` writes one PNG per active display into
     * /data/local/tmp/aashot, we cat each back over Shizuku, then clean up.
     * Returns (filename, png bytes) pairs; the filename suffix identifies the
     * display (e.g. shot_4630947093241269891.png).
     */
    fun bulkCapture(): List<Pair<String, ByteArray>> {
        runShell("rm -rf $TMP_DIR && mkdir -p $TMP_DIR")
        runShell("screencap -a $TMP_DIR/shot.png")
        val listing = runShell("ls $TMP_DIR").orEmpty()
        val shots = mutableListOf<Pair<String, ByteArray>>()
        for (line in listing.lines()) {
            val name = line.trim()
            if (!name.endsWith(".png")) continue
            val png = execBytes(arrayOf("cat", "$TMP_DIR/$name")) ?: continue
            if (isPng(png)) shots += name to png
        }
        runShell("rm -rf $TMP_DIR")
        return shots
    }

    /**
     * Capture the car screen and save it. Skips portrait images (the phone's
     * own screen); the car screen is always landscape.
     */
    fun captureAndSave(context: Context): Saved? {
        for ((name, png) in bulkCapture()) {
            val bm = BitmapFactory.decodeByteArray(png, 0, png.size) ?: continue
            if (!plausible(bm)) continue
            if (bm.width <= bm.height) continue // portrait = the phone's own screen
            val uri = savePng(context, png, mediaName(name)) ?: return null
            return Saved(name, uri, bm.width, bm.height, png)
        }
        return null
    }

    /** Diagnostic: capture every active display and save all usable ones. */
    fun scanAll(context: Context): List<Saved> {
        val found = mutableListOf<Saved>()
        for ((name, png) in bulkCapture()) {
            val bm = BitmapFactory.decodeByteArray(png, 0, png.size) ?: continue
            if (!plausible(bm)) continue
            val uri = savePng(context, png, mediaName(name)) ?: continue
            found += Saved(name, uri, bm.width, bm.height, png)
        }
        return found
    }

    /** AAShot_20261125_143000_shot_4630947093241269891.png style names. */
    private fun mediaName(tempFile: String): String =
        "AAShot_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) +
            "_" + tempFile.removeSuffix(".png")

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
