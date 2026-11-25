package com.cnt.aashot

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import rikka.shizuku.Shizuku

/**
 * Quick Settings tile: one tap from anywhere (even the lock screen) captures
 * the AA car screen. The shell capture needs no activity, no projection
 * session and shows no indicator on the phone.
 */
class ShotTile : TileService() {

    override fun onStartListening() {
        qsTile?.state = Tile.STATE_INACTIVE
        qsTile?.updateTile()
    }

    override fun onClick() {
        val running = try { Shizuku.pingBinder() } catch (t: Throwable) { false }
        val granted = try {
            running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) { false }

        if (!running) {
            toast("Start Shizuku first, then open AAShot")
            openApp()
            return
        }
        if (!granted) {
            toast("Open AAShot and grant permission")
            openApp()
            return
        }

        toast("Capturing...")
        Thread {
            val saved = try {
                CaptureEngine.captureAndSave(applicationContext)
            } catch (t: Throwable) { null }
            toast(
                if (saved != null) "Saved to Pictures/AndroidAuto (display ${saved.displayId})"
                else "Capture failed: is Android Auto connected?"
            )
        }.start()
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }

    private fun toast(text: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }
}
