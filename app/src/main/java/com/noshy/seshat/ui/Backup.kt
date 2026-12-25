package com.noshy.seshat.ui

import android.content.Context
import com.noshy.seshat.BuildConfig

/**
 * النسخ الاحتياطي على درايف المستخدم (مساحة التطبيق المخفية drive.appdata): الشاتات والجروبات
 * والذاكرة — مش الملفات. مفيش سيرفر ومفيش قاعدة بيانات عندنا.
 *
 * الحالة الحالية: الهيكل جاهز، والدخول محتاج معرّف عميل جوجل (GOOGLE_WEB_CLIENT_ID).
 * لحد ما القيمة توصل، الزرار بيبان معطّل وبيقول السبب — ومفيش أي نسخ بيحصل.
 */
object Backup {

    /** معرّف العميل من مكان واحد: BuildConfig */
    fun configured(): Boolean = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    fun signedIn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("drive_signed_in", false) && configured()

    fun lastBackup(ctx: Context): Long = prefs(ctx).getLong("drive_last", 0L)

    fun summary(ctx: Context): String {
        if (!configured()) return "الدخول بجوجل لسه مش مفعّل — محتاج معرّف العميل من أحمد."
        if (!signedIn(ctx)) return "مش داخل بحساب جوجل."
        val last = lastBackup(ctx)
        return if (last == 0L) "داخل بحساب جوجل، ولسه مفيش نسخة."
        else "داخل بحساب جوجل. آخر نسخة: " + java.text.SimpleDateFormat("d MMM، HH:mm",
            java.util.Locale("ar", "EG")).format(java.util.Date(last))
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("seshat", Context.MODE_PRIVATE)
}
