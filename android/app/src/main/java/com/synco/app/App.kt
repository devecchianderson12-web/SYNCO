package com.synco.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Pal.apply(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(QuickActions.CHANNEL, "Acciones rápidas", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false); description = "Botones de SYNCO en la barra de notificaciones"
        })
        // El widget y las acciones rápidas muestran el estado de la conexión.
        Conn.onState {
            QuickActions.refresh(this)
            val ids = AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, MediaWidget::class.java))
            if (ids.isNotEmpty()) MediaWidget.update(this, AppWidgetManager.getInstance(this), ids)
        }
        Updater.cleanup(this)
    }
}
