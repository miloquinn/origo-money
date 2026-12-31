package xin.origo.money

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private val roots = listOf("https://money.origo.xin/assets/android/", "https://github.com/miloquinn/origo-money/releases/download/")
    private val bytes = ByteArray(100_000) { (it % 251).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifest(edit: JSONObject.() -> Unit = {}) = JSONObject()
        .put("version_code", 36).put("version_name", "1.11.0").put("min_sdk", 26).put("size", bytes.size)
        .put("sha256", hash).put("cert", "a".repeat(64))
        .put("urls", JSONArray(listOf(roots[0] + "a.apk", roots[1] + "v1.11.0/a.apk")))
        .put("notes", JSONArray(listOf("应用内更新：不用再去网页下载", " "))).apply(edit).toString()

    private fun release() = AppRelease.parse(manifest(), roots)!!

    @Test fun 读出版本地址和说明() {
        val r = release()
        assertEquals(36, r.code)
        assertEquals("1.11.0 (36)", r.label)
        assertEquals(2, r.urls.size)
        assertEquals(1, r.notes.size)
    }

    @Test fun 只接受指定目录里的下载地址() {
        fun urls(vararg u: String) = AppRelease.parse(manifest { put("urls", JSONArray(u.toList())) }, roots)
        assertNull(urls("https://example.com/a.apk"))
        assertNull(urls("http://money.origo.xin/assets/android/a.apk"))
        assertNull(urls("https://money.origo.xin.example.com/assets/android/a.apk"))
        assertNull(urls(roots[0] + "../../a.apk"))
        assertEquals(1, urls("https://example.com/a.apk", roots[0] + "a.apk")!!.urls.size)
    }

    @Test fun 残缺的清单不算数() {
        assertNull(AppRelease.parse("<html>", roots))
        assertNull(AppRelease.parse("{}", roots))
        assertNull(AppRelease.parse(manifest { put("sha256", "123") }, roots))
        assertNull(AppRelease.parse(manifest { put("cert", "") }, roots))
        assertNull(AppRelease.parse(manifest { put("size", 0) }, roots))
        assertNull(AppRelease.parse(manifest { put("size", AppRelease.MAX_SIZE + 1) }, roots))
        assertNotNull(AppRelease.parse(manifest { remove("min_sdk") }, roots))
    }

    @Test fun 下载内容要逐字节对上() {
        val out = ByteArrayOutputStream()
        var last = 0f
        UpdatePolicy.copy(ByteArrayInputStream(bytes), out, release()) { last = it }
        assertArrayEquals(bytes, out.toByteArray())
        assertEquals(1f, last)
        fun fails(body: ByteArray) = assertThrows(IOException::class.java) { UpdatePolicy.copy(ByteArrayInputStream(body), ByteArrayOutputStream(), release()) {} }
        fails(bytes.copyOf(bytes.size - 1))
        fails(bytes + 1)
        fails(bytes.clone().also { it[9] = 0 })
    }

    @Test fun 每天只自动查一次() {
        val day = UpdatePolicy.DAY_MS
        assertTrue(UpdatePolicy.due(day * 100, 0))
        assertFalse(UpdatePolicy.due(day * 100, day * 100 - 1))
        assertTrue(UpdatePolicy.due(day * 101, day * 100))
        assertTrue(UpdatePolicy.due(day * 99, day * 100))
    }
}
