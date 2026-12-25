package com.noshy.seshat.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The model providers the app can talk to. Google keeps its own native path; the rest speak the
 * OpenAI-compatible shape, so one client covers Groq, Cerebras and OpenRouter.
 * Each provider has its own key, kept in the Android keystore under its own alias.
 */
object Providers {

    enum class Kind { GEMINI, OPENAI }

    data class P(
        val id: String,
        val label: String,
        val kind: Kind,
        val base: String,
        val hint: String,
        /** it can listen to a recording itself */
        val audio: Boolean
    )

    val GEMINI = P("gemini", "جوجل", Kind.GEMINI,
        "https://generativelanguage.googleapis.com/v1beta", "AIza…", true)
    val GROQ = P("groq", "Groq", Kind.OPENAI,
        "https://api.groq.com/openai/v1", "gsk_…", true)
    val CEREBRAS = P("cerebras", "Cerebras", Kind.OPENAI,
        "https://api.cerebras.ai/v1", "csk-…", false)
    val OPENROUTER = P("openrouter", "OpenRouter", Kind.OPENAI,
        "https://openrouter.ai/api/v1", "sk-or-…", false)

    val all = listOf(GEMINI, GROQ, CEREBRAS, OPENROUTER)

    fun byId(id: String?): P = all.firstOrNull { it.id == id } ?: GEMINI

    /** مفتاح جوجل: يبدأ بـAIza وطوله ٣٩ حرف */
    fun looksLikeGeminiKey(raw: String): Boolean {
        val t = raw.trim()
        if (t.length != 39 || !t.startsWith("AIza")) return false
        return t.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }

    /** مفتاح Groq: gsk_ وبعده حروف وأرقام */
    fun looksLikeGroqKey(raw: String): Boolean {
        val t = raw.trim()
        return t.startsWith("gsk_") && t.length > 20 && t.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }

    /** آخر ٤ حروف بس: المفتاح كامل مبيتعرضش ولا بيتكتب في اللوج */
    fun tail(key: String): String = "…" + key.takeLast(4)

    private const val PREFS = "seshat"
    private const val LEGACY_ALIAS = "seshat_router_key"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- keys ----------

    private fun secret(alias: String): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    private fun encrypt(alias: String, text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret(alias))
        val ct = c.doFinal(text.toByteArray())
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    private fun decrypt(alias: String, blob: String): String? = try {
        val raw = Base64.decode(blob, Base64.NO_WRAP)
        val iv = raw.copyOfRange(0, 12)
        val ct = raw.copyOfRange(12, raw.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(alias), GCMParameterSpec(128, iv))
        String(c.doFinal(ct))
    } catch (e: Exception) {
        null
    }

    private fun aliasOf(p: P) = "seshat_key_" + p.id
    private fun keyPref(p: P) = "key_" + p.id
    private fun modelPref(p: P) = "model_" + p.id

    fun saveKey(ctx: Context, p: P, key: String) {
        prefs(ctx).edit().putString(keyPref(p), encrypt(aliasOf(p), key)).apply()
    }

    /** the key of one provider, migrating the single key of older versions into Google's slot */
    fun key(ctx: Context, p: P): String? {
        prefs(ctx).getString(keyPref(p), null)?.let { return decrypt(aliasOf(p), it) }
        if (p.id != GEMINI.id) return null
        val legacy = prefs(ctx).getString("key", null) ?: return null
        val plain = decrypt(LEGACY_ALIAS, legacy) ?: return null
        prefs(ctx).edit().putString(keyPref(p), encrypt(aliasOf(p), plain)).remove("key").apply()
        Diag.crumb("key.migrated", "to" to p.id)
        return plain
    }

    fun saveModel(ctx: Context, p: P, model: String) {
        prefs(ctx).edit().putString(modelPref(p), model).apply()
    }

    fun model(ctx: Context, p: P): String {
        prefs(ctx).getString(modelPref(p), "")?.let { if (it.isNotBlank()) return it }
        if (p.id != GEMINI.id) return ""
        return prefs(ctx).getString("model", "") ?: ""
    }

    // ---------- which one answers ----------

    fun active(ctx: Context): P = byId(prefs(ctx).getString("provider", GEMINI.id))

    fun setActive(ctx: Context, p: P) {
        prefs(ctx).edit().putString("provider", p.id).apply()
        Diag.crumb("provider.active", "id" to p.id)
    }

    /** the providers that hold a key, the active one first */
    fun withKey(ctx: Context): List<P> {
        val have = all.filter { key(ctx, it) != null }
        val a = active(ctx)
        return (listOf(a).filter { it in have } + have.filter { it != a })
    }

    /**
     * The active provider answered "too many requests" or is down: move to the next one that has a
     * key, and say so in the log. Returns the provider that will answer next, or null if none.
     */
    fun switchNext(ctx: Context, from: P? = null): P? {
        val have = withKey(ctx)
        if (have.size < 2) return null
        val cur = from ?: active(ctx)
        val next = have.firstOrNull { it != cur } ?: return null
        setActive(ctx, next)
        Diag.log("provider.switch", "from" to cur.id, "to" to next.id)
        return next
    }
}
