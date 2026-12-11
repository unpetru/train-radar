package ro.trainradar.tracking

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

/** User settings for alerts and battery use. */
data class AppSettings(
    /** Wake-up alarm this many minutes before arrival at my stop; 0 = off. */
    val alarmMinutes: Int = 10,
    /** Alert when the delay reaches this many minutes (then every +5 min); 0 = off. */
    val delayAlertMin: Int = 10,
    /** Slower GPS on long stretches far from stations. */
    val batterySaver: Boolean = true,
) {
    companion object {
        private val _flow = MutableStateFlow<AppSettings?>(null)

        fun flow(context: Context): StateFlow<AppSettings?> {
            if (_flow.value == null) _flow.value = load(context)
            return _flow
        }

        fun get(context: Context): AppSettings = flow(context).value!!

        private fun load(context: Context): AppSettings {
            val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            return AppSettings(
                alarmMinutes = p.getInt("alarmMinutes", 10),
                delayAlertMin = p.getInt("delayAlertMin", 10),
                batterySaver = p.getBoolean("batterySaver", true),
            )
        }

        fun save(context: Context, s: AppSettings) {
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("alarmMinutes", s.alarmMinutes)
                .putInt("delayAlertMin", s.delayAlertMin)
                .putBoolean("batterySaver", s.batterySaver)
                .apply()
            _flow.value = s
        }
    }
}

/** The train being followed, so the app and the background service can pick it up again. */
data class Session(
    val number: String,
    val date: LocalDate,
    val dest: Int,
    val connNumber: String? = null,
    /** Set for international trains loaded from Transitous. */
    val tripId: String? = null,
) {
    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("session", Context.MODE_PRIVATE)

        fun load(c: Context): Session? {
            val p = prefs(c)
            val number = p.getString("number", null) ?: return null
            val date = p.getString("date", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
            return Session(number, date, p.getInt("dest", -1), p.getString("conn", null), p.getString("trip", null))
        }

        fun save(c: Context, s: Session) {
            prefs(c).edit().putString("number", s.number).putString("date", s.date.toString()).putInt("dest", s.dest)
                .putString("conn", s.connNumber).putString("trip", s.tripId).apply()
        }

        /** Loads the session's train: from Transitous' cache for international ones, else the official timetable. */
        suspend fun loadTrain(c: Context, s: Session): ro.trainradar.model.TrainTimetable? =
            if (s.tripId != null) ro.trainradar.data.TransitousRepository(c).cachedTrain(s.tripId)
            else ro.trainradar.data.TimetableRepository(c).find(s.number, s.date)

        fun setConnection(c: Context, number: String?) = prefs(c).edit().putString("conn", number).apply()

        fun clear(c: Context) = prefs(c).edit().clear().apply()
    }
}
