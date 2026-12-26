// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Checks importing the model file, remembering crashes, and spotting dark photos. */
class StorageTest {
    @get:Rule val temp = TemporaryFolder()

    private val folder by lazy { File(temp.root, "models") }
    private val store by lazy { ModelStore(listOf(folder)) }
    private val model = "LITERTLM and then some weights".toByteArray()

    private fun picked(name: String, bytes: ByteArray, size: Long? = bytes.size.toLong()) =
        PickedFile(name, size) { ByteArrayInputStream(bytes) }

    @Test
    fun `imports a model and replaces the old one`() = runBlocking {
        assertNull(store.find())
        store.import(picked("old.litertlm", model)) {}
        val percents = mutableListOf<Int>()
        store.import(picked("new.litertlm", model)) { percents += it }
        assertEquals("new.litertlm", store.find()?.name)
        assertArrayEquals(model, store.find()?.readBytes())
        assertEquals(1, folder.listFiles()?.size)
        assertEquals(100, percents.last())
    }

    @Test
    fun `rejects other files and keeps the current model`() {
        runBlocking { store.import(picked("good.litertlm", model)) {} }
        assertThrows(ModelStore.WrongFile::class.java) {
            runBlocking { store.import(picked("holiday.jpg", model)) {} }
        }
        assertThrows(ModelStore.WrongFile::class.java) {
            runBlocking { store.import(picked("fake.litertlm", "<html>".toByteArray())) {} }
        }
        assertThrows(IOException::class.java) {
            runBlocking { store.import(picked("cut.litertlm", model, size = 999)) {} }
        }
        assertThrows(ModelStore.NotEnoughSpace::class.java) {
            runBlocking { store.import(picked("huge.litertlm", model, size = Long.MAX_VALUE / 2)) {} }
        }
        assertEquals("good.litertlm", store.find()?.name)
        assertEquals(1, folder.listFiles()?.size)
    }

    @Test
    fun `avoids a risky step only after repeated crashes`() {
        val marker = File(temp.root, "folder/marker")
        // A new guard each time, as after a restart of the app.
        CrashGuard(marker, maxAttempts = 2).run { assertTrue(mayTry()); before() }
        CrashGuard(marker, maxAttempts = 2).run { assertTrue(mayTry()); before() }
        CrashGuard(marker, maxAttempts = 2).run { assertFalse(mayTry()); clear() }
        CrashGuard(marker, maxAttempts = 2).run { assertTrue(mayTry()); block() }
        assertFalse(CrashGuard(marker, maxAttempts = 2).mayTry())
    }

    @Test
    fun `recognises a covered lens`() {
        assertTrue(Brightness.isTooDark(IntArray(256) { 0xFF050505.toInt() }))
        assertFalse(Brightness.isTooDark(IntArray(256) { 0xFF404040.toInt() }))
    }
}
