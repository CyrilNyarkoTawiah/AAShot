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
 * Runs screencap with shell privileges (via Shizuku) against the Android Auto
 * virtual display and saves the PNG into Pictures/AndroidAuto.
 *
 * Why this works: while wired AA is running, the AA app (gearhead) renders the
 * car screen on a phone-side virtual display and streams it to the head unit.
 * `screencap -d <id> -p` run as shell reads that display directly, and the AA
 * display itself is not FLAG_SECURE (proven with adb proof screenshots on this
 * exact phone/car combo: S23 Ultra, AA 18.1, 2026 Civic).
 */
object CaptureEngine {

    const val FOLDER = "Pictures/AndroidAuto"

    data class Snapshot(val shizukuRunning: Boolean, val hasPermission: Boolean, val aaDisplayId: Int?)

    data class Saved(val displayId: Int, val uri: Uri, val width: Int, val height: Int, val png: ByteArray)

    fun status(): Snapshot {
        val running = try { Shizuku.pingBinder() } catch (t: Throwable) { false }
        val granted = try {
            running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) { false }
        return Snapshot(running, granted, if (granted) findAaDisplayId() else null)
    }

    /** The Shizuku service binder (shell-uid remote). Every call can throw RemoteException. */
    private fun shizukuService(): IShizukuService? {
        val binder = Shizuku.getBinder() ?: return null
        return IShizukuService.Stub.asInterface(ShizukuBinderWrapper(binder))
    }

    /** Run a shell command via Shizuku (shell uid 2000); returns stdout+stderr merged. */
    fun runShell(cmd: String): String? = try {
        val svc = shizukuService() ?: return null
        val p = svc.newProcess(arrayOf("sh", "-c", "$cmd 2>&1"), null, null)
        val out = ParcelFileDescriptor.AutoCloseInputStream(p.inputStream).readBytes().toString(Charsets.UTF_8)
        p.waitFor()
        out.trim().ifEmpty { null }
    } catch (t: Throwable) {
        null
    }

    /**
     * screencap one display to PNG bytes. Always `-p` (raw framebuffer would be
     * a garbage dump), stderr drained on a side thread so it can never wedge
     * the stdout read.
     */
    fun capture(displayId: Int): ByteArray? = try {
        val svc = shizukuService() ?: return null
        val p = svc.newProcess(arrayOf("screencap", "-d", displayId.toString(), "-p"), null, null)
        Thread {
            ParcelFileDescriptor.AutoCloseInputStream(p.errorStream).readBytes()
        }.apply { isDaemon = true }.start()
        val png = ParcelFileDescriptor.AutoCloseInputStream(p.inputStream).readBytes()
        p.waitFor()
        val isPng = png.size > 1000 &&
            png[0] == 0x89.toByte() && png[1] == 'P'.code.toByte() &&
            png[2] == 'N'.code.toByte() && png[3] == 'G'.code.toByte()
        if (isPng) png else null
    } catch (t: Throwable) {
        null
    }

    /**
     * Find the AA virtual display id from `dumpsys display`. Virtual displays
     * appear as uniqueId="virtual:<ownerPackage>,<ownerUid>,<displayId>".
     * Falls back to an ownerPackageName hit nearby a display-id token.
     */
    fun findAaDisplayId(): Int? {
        val dump = runShell("dumpsys display") ?: return null
        Regex("virtual:com\\.google\\.android\\.projection\\.gearhead,\\d+,(\\d+)")
            .findAll(dump)
            .forEach { return it.groupValues[1].toInt() }
        val m = Regex("ownerPackageName=com\\.google\\.android\\.projection\\.gearhead").find(dump)
        if (m != null) {
            val around = dump.substring(
                (m.range.first - 600).coerceAtLeast(0),
                (m.range.last + 600).coerceAtMost(dump.length)
            )
            Regex("(?:mDisplayId|displayId)\\s*[=:]\\s*(\\d+)").findAll(around)
                .forEach { return it.groupValues[1].toInt() }
        }
        return null
    }

    /** Reject failed/garbage captures: must decode, be screen-sized and not pure black. */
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

    /**
     * Capture the car screen and save it. Tries, in order: an explicit id,
     * the gearhead display from dumpsys, the last id that worked, then a
     * brute-force sweep of small display ids. Every candidate is validated
     * before it is saved, so the wrong display never reaches Photos.
     */
    fun captureAndSave(context: Context, explicitId: Int? = null): Saved? {
        val remembered = prefs(context).getInt("display", -1).takeIf { it > 0 }
        val candidates = buildList {
            explicitId?.let(::add)
            findAaDisplayId()?.let(::add)
            remembered?.let(::add)
            addAll(listOf(2, 3, 4, 5, 6, 1))
        }.distinct()

        for (id in candidates) {
            val png = capture(id) ?: continue
            val bm = BitmapFactory.decodeByteArray(png, 0, png.size) ?: continue
            if (!plausible(bm)) continue
            prefs(context).edit().putInt("display", id).apply()
            val uri = savePng(context, png, stamp(id)) ?: return null
            return Saved(id, uri, bm.width, bm.height, png)
        }
        return null
    }

    /** Diagnostic: capture every display 0..maxId and save the usable ones. */
    fun scanAll(context: Context, maxId: Int = 6): List<Saved> {
        val found = mutableListOf<Saved>()
        for (id in 0..maxId) {
            val png = capture(id) ?: continue
            val bm = BitmapFactory.decodeByteArray(png, 0, png.size) ?: continue
            if (!plausible(bm)) continue
            val uri = savePng(context, png, stamp(id)) ?: continue
            found += Saved(id, uri, bm.width, bm.height, png)
        }
        return found
    }

    private fun stamp(id: Int): String =
        "AAShot_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_d" + id

    private fun prefs(context: Context) = context.getSharedPreferences("aashot", Context.MODE_PRIVATE)
}
