package com.adbpusher.app.adb

import android.content.Context
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * RSA-ключ ADB: подпись AUTH-токена и публичный ключ для авторизации на устройстве.
 *
 * Ключ генерируется один раз и хранится в SharedPreferences приложения.
 * При первом подключении целевое устройство покажет диалог
 * "Разрешить отладку по USB?" с отпечатком — пользователь должен подтвердить.
 */
object AdbKeys {
    private const val PREFS = "adb_keys"
    private const val KEY_PRIVATE = "private_key_der"
    private const val KEY_PUBLIC = "public_key_der"

    @Volatile
    private var cached: KeyPair? = null

    fun getOrCreate(context: Context): KeyPair {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val privB64 = prefs.getString(KEY_PRIVATE, null)
            val pubB64 = prefs.getString(KEY_PUBLIC, null)

            val keyPair = if (privB64 != null && pubB64 != null) {
                try {
                    val factory = KeyFactory.getInstance("RSA")
                    val priv = factory.generatePrivate(
                        PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP))
                    )
                    val pub = factory.generatePublic(
                        X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP))
                    )
                    KeyPair(pub, priv)
                } catch (e: Exception) {
                    generateAndStore(prefs)
                }
            } else {
                generateAndStore(prefs)
            }
            cached = keyPair
            return keyPair
        }
    }

    private fun generateAndStore(prefs: android.content.SharedPreferences): KeyPair {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048)
        val pair = generator.generateKeyPair()
        prefs.edit()
            .putString(KEY_PRIVATE, Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            .putString(KEY_PUBLIC, Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
            .apply()
        return pair
    }
}
