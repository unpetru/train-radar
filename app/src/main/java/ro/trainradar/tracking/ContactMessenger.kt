package ro.trainradar.tracking

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import android.util.Log
import ro.trainradar.Format
import ro.trainradar.L
import ro.trainradar.R

/**
 * Tells the chosen contact when I arrive.
 *
 * SMS goes out by itself. WhatsApp does not let any app send messages on its own, so for WhatsApp
 * a notification opens the contact's chat with the message already written: one tap, then Send.
 */
object ContactMessenger {

    enum class Result { SMS_SENT, WHATSAPP_READY, NO_CONTACT, FAILED }

    /** Digits with country code, no "+" ("0722 123 456" → "40722123456"). Romanian numbers by default. */
    fun international(phone: String): String? {
        val p = phone.filter { it.isDigit() || it == '+' }
        val digits = when {
            p.startsWith("+") -> p.drop(1)
            p.startsWith("00") -> p.drop(2)
            p.startsWith("0") -> "40" + p.drop(1)
            else -> p
        }.filter { it.isDigit() }
        return digits.takeIf { it.length >= 8 }
    }

    /** SMS pieces: 160/153 characters in plain GSM text, 70/67 with diacritics or emoji (UCS-2). */
    fun smsParts(text: String): List<String> {
        val plain = text.all { it.code < 128 }
        val single = if (plain) 160 else 70
        if (text.length <= single) return listOf(text)
        return text.chunked(if (plain) 153 else 67)
    }

    fun whatsAppUri(phone: String, text: String): Uri? =
        international(phone)?.let { Uri.parse("https://wa.me/$it?text=" + Uri.encode(text)) }

    // ---------- messages ----------

    /** "I left Videle on IR 1836. I'll be at București Nord around 22:11 (in about 52 min)." */
    fun trainText(t: Tracking, penultimateName: String, nowSec: Long): String {
        val trip = t.trip
        val dest = t.train.points[t.destIndex]
        val eta = trip.destEstEpoch
        val left = Format.duration((eta - nowSec).coerceAtLeast(0))
        val base = L.s(R.string.msg_train, penultimateName, t.train.title, dest.name, Format.time(eta), left)
        val late = trip.delaySec ?: 0
        return if (late >= 120) base + " " + L.s(R.string.msg_train_late, Format.delay(late)) else base
    }

    fun carText(destName: String, etaEpoch: Long, remainingM: Double?, nowSec: Long): String =
        L.s(
            R.string.msg_car, destName, Format.time(etaEpoch),
            Format.duration((etaEpoch - nowSec).coerceAtLeast(0)), Format.km(remainingM),
        )

    // ---------- sending ----------

    fun send(ctx: Context, s: AppSettings, text: String): Result {
        val phone = s.contactPhone?.takeIf { it.isNotBlank() } ?: return Result.NO_CONTACT
        if (s.sendVia == AppSettings.SEND_SMS &&
            ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        ) {
            return try {
                val sms = ctx.getSystemService(SmsManager::class.java)
                val to = international(phone)?.let { "+$it" } ?: phone
                // Split it ourselves: divideMessage() needs READ_PHONE_STATE on recent Android.
                val parts = smsParts(text)
                if (parts.size == 1) sms.sendTextMessage(to, null, parts[0], null, null)
                else sms.sendMultipartTextMessage(to, null, ArrayList(parts), null, null)
                notify(ctx, L.s(R.string.contact_sms_sent, s.contactName ?: phone), text, null)
                Result.SMS_SENT
            } catch (e: Exception) {
                Log.w("ContactMessenger", "SMS failed", e)
                whatsApp(ctx, s, phone, text, L.s(R.string.contact_sms_failed))
            }
        }
        // WhatsApp chosen, or SMS chosen without the permission: one-tap WhatsApp.
        return whatsApp(ctx, s, phone, text, null)
    }

    private fun whatsApp(ctx: Context, s: AppSettings, phone: String, text: String, note: String?): Result {
        val uri = whatsAppUri(phone, text) ?: return Result.FAILED
        val open = PendingIntent.getActivity(
            ctx, 40, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = L.s(R.string.contact_whatsapp_ready, s.contactName ?: phone)
        notify(ctx, title, listOfNotNull(note, text).joinToString("\n"), open)
        return Result.WHATSAPP_READY
    }

    private fun notify(ctx: Context, title: String, text: String, tap: PendingIntent?) {
        val b = Notification.Builder(ctx, Notifications.CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            // Its own group: otherwise Android bundles it with the delay alerts and a tap opens the app instead.
            .setGroup("contact-message")
            .setAutoCancel(true)
        if (tap != null) {
            b.setContentIntent(tap)
            b.addAction(Notification.Action.Builder(null, L.s(R.string.contact_open_whatsapp), tap).build())
        }
        ctx.getSystemService(NotificationManager::class.java).notify(Notifications.ID_CONTACT, b.build())
    }
}
