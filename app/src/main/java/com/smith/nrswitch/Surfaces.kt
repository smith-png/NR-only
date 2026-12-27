package com.smith.nrswitch

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import kotlin.concurrent.thread

/** Behind the tile, widget and shortcut: toggle if Shizuku allows it, else the normal screens. */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wantToggle = intent.action == "toggle"
        thread {
            val result = if (wantToggle && Toggle.await(this)) runCatching { Toggle.flip(this) } else null
            runOnUiThread {
                val nr = result?.getOrNull()
                if (nr != null) {
                    toast(if (nr) "NR only" else "Back to Auto")
                } else {
                    result?.exceptionOrNull()?.let { toast("Could not switch: ${it.message}") }
                    if (!openPhoneInfo(this)) openNetworkSettings(this)
                }
                finish()
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()

    companion object {
        fun pending(c: Context): PendingIntent = PendingIntent.getActivity(
            c, 0,
            Intent(c, OpenActivity::class.java).setAction("toggle").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

class NrTile : TileService() {
    override fun onStartListening() {
        thread {
            val nr = if (Toggle.await(this)) runCatching { Toggle.isNrOnly() }.getOrNull() else null
            qsTile?.apply {
                state = if (nr == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                label = when (nr) { true -> "NR only"; false -> "Auto"; null -> "Switch" }
                updateTile()
            }
        }
    }

    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(OpenActivity.pending(this))
        } else {
            startActivityAndCollapse(
                Intent(this, OpenActivity::class.java).setAction("toggle").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

class NrWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget)
        views.setOnClickPendingIntent(R.id.root, OpenActivity.pending(context))
        manager.updateAppWidget(ids, views)
    }
}
