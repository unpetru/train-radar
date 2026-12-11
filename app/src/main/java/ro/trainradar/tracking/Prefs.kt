package ro.trainradar.tracking

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

/** User settings for alerts, battery use, look and the contact who gets my arrival time. */
data class AppSettings(
    /** Wake-up alarm this many minutes before arrival at my stop; 0 = off. */
    val alarmMinutes: Int = 10,
    /** Alert when the delay reaches this many minutes (then every +5 min); 0 = off. */
    val delayAlertMin: Int = 10,
    /** Slower GPS on long stretches far from stations. */
    val batterySaver: Boolean = true,
    /** "system", "light" or "dark". */
    val theme: String = "system",
    /** Contact told about my arrival (picked from the phone's contacts). */
    val contactName: String? = null,
    val contactPhone: String? = null,
    /** "whatsapp" (one tap on a notification) or "sms" (sent by itself). */
    val sendVia: String = SEND_WHATSAPP,
    /** Train: message the contact when the train leaves the stop before mine. */
    val trainAutoSend: Boolean = false,
    /** Car: message the contact this many minutes before arrival. */
    val carNotifyMin: Int = 15,
) {
    val hasContact: Boolean get() = !contactPhone.isNullOrBlank()

    companion object {
        const val SEND_WHATSAPP = "whatsapp"
        const val SEND_SMS = "sms"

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
                theme = p.getString("theme", "system") ?: "system",
                contactName = p.getString("contactName", null),
                contactPhone = p.getString("contactPhone", null),
                sendVia = p.getString("sendVia", SEND_WHATSAPP) ?: SEND_WHATSAPP,
                trainAutoSend = p.getBoolean("trainAutoSend", false),
                carNotifyMin = p.getInt("carNotifyMin", 15),
            )
        }

        fun save(context: Context, s: AppSettings) {
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("alarmMinutes", s.alarmMinutes)
                .putInt("delayAlertMin", s.delayAlertMin)
                .putBoolean("batterySaver", s.batterySaver)
                .putString("theme", s.theme)
                .putString("contactName", s.contactName)
                .putString("contactPhone", s.contactPhone)
                .putString("sendVia", s.sendVia)
                .putBoolean("trainAutoSend", s.trainAutoSend)
                .putInt("carNotifyMin", s.carNotifyMin)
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
            val old = load(c)
            val e = prefs(c).edit()
            // A different trip: the contact has not been told about this one yet.
            if (old == null || old.number != s.number || old.date != s.date || old.dest != s.dest) e.remove("sent")
            e.putString("number", s.number).putString("date", s.date.toString()).putInt("dest", s.dest)
                .putString("conn", s.connNumber).putString("trip", s.tripId).apply()
        }

        /** The contact was already messaged for this trip (kept if the service restarts). */
        fun contactSent(c: Context) = prefs(c).getBoolean("sent", false)

        fun markContactSent(c: Context) = prefs(c).edit().putBoolean("sent", true).apply()

        /** Loads the session's train: from Transitous' cache for international ones, else the official timetable. */
        suspend fun loadTrain(c: Context, s: Session): ro.trainradar.model.TrainTimetable? =
            if (s.tripId != null) ro.trainradar.data.TransitousRepository(c).cachedTrain(s.tripId)
            else ro.trainradar.data.TimetableRepository(c).find(s.number, s.date)

        fun setConnection(c: Context, number: String?) = prefs(c).edit().putString("conn", number).apply()

        fun clear(c: Context) = prefs(c).edit().clear().apply()
    }
}
