package com.home.findit

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 应用锁：进入 App 需输入密码；开启后也可用指纹解锁。
 * 密码只保存 PBKDF2-SHA256 哈希 + 每台设备随机盐，不存明文。
 */
object AppLock {

    private const val PREFS = "app_lock"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SALT = "pass_salt"
    private const val KEY_HASH = "pass_hash"
    private const val KEY_BIOMETRIC = "biometric"

    private const val ITERATIONS = 100_000
    private const val HASH_BYTES = 32

    /** 密码最短长度 */
    const val MIN_LENGTH = 4

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_ENABLED, false)

    fun isBiometricEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_BIOMETRIC, false)

    fun setBiometricEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY_BIOMETRIC, on).apply()
    }

    fun isValidPassword(password: String): Boolean = password.length >= MIN_LENGTH

    /** 设置（或修改）密码，同时开启应用锁 */
    fun setPassword(c: Context, password: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hash(password, salt)
        prefs(c).edit()
            .putBoolean(KEY_ENABLED, true)
            .putString(KEY_SALT, b64(salt))
            .putString(KEY_HASH, b64(hash))
            .apply()
    }

    fun verify(c: Context, password: String): Boolean {
        val p = prefs(c)
        val saltB64 = p.getString(KEY_SALT, null) ?: return false
        val hashB64 = p.getString(KEY_HASH, null) ?: return false
        return try {
            val salt = unb64(saltB64)
            val expected = unb64(hashB64)
            MessageDigest.isEqual(expected, hash(password, salt))
        } catch (e: Exception) {
            false
        }
    }

    /** 关闭应用锁并清除密码（指纹开关一并清除） */
    fun disable(c: Context) {
        prefs(c).edit().clear().apply()
    }

    private fun hash(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, HASH_BYTES * 8)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun unb64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)
}
