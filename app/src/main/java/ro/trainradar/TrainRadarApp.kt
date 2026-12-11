package ro.trainradar

import android.app.Application
import org.maplibre.android.MapLibre

class TrainRadarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        L.init(this)
        MapLibre.getInstance(this)
        ro.trainradar.tracking.Notifications.createChannels(this)
    }
}
