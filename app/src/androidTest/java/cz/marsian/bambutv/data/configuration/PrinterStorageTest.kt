package cz.marsian.bambutv.data.configuration

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PrinterStorageTest {
    private val config = PrinterConfiguration("127.0.0.1", "TVTEST123", "synthetic-code")

    @Test
    fun actualDataStoreAndKeystorePersistUpdateDeleteAndRecover() = runBlocking {
        // Isolate the test file and key from the application's saved printer.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val path = File(context.noBackupFilesDir, "printer-test-${UUID.randomUUID()}.preferences_pb")
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "bambutv-test-${UUID.randomUUID()}"
        val keys = AndroidCredentialKeys(alias)
        var job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { path }
            val cipher = keys.cipher()
            val repository = DataStorePrinterConfigurationRepository(store, cipher)
            assertFalse(cipher.encrypt(config) == cipher.encrypt(config))
            assertNull(repository.load())
            repository.save(config)
            assertEquals(config, repository.load())
            assertFalse(path.readBytes().toString(Charsets.ISO_8859_1).contains(config.accessCode))

            val updated = config.copy(serial = "TVTEST456", accessCode = "updated-synthetic-code")
            repository.save(updated)
            expectError<IllegalArgumentException> { repository.save(updated.copy(host = "bad..host")) }
            job.cancelAndJoin()
            job = Job()
            val reopened = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { path }
            val afterRestart = DataStorePrinterConfigurationRepository(reopened, keys.cipher())
            assertEquals(updated, afterRestart.load())

            reopened.edit { it[stringPreferencesKey("printer_serial")] = config.serial }
            expectError<InvalidStoredConfiguration> { afterRestart.load() }
            afterRestart.save(updated)
            keyStore.deleteEntry(alias)
            expectError<StoredCredentialUnavailable> { afterRestart.load() }
            assertFalse(keyStore.containsAlias(alias))

            afterRestart.save(config)
            assertEquals(config, afterRestart.load())
            afterRestart.delete()
            assertNull(afterRestart.load())
        } finally {
            job.cancelAndJoin()
            path.delete()
            keyStore.deleteEntry(alias)
        }
    }

    private suspend inline fun <reified T : Exception> expectError(crossinline action: suspend () -> Unit) {
        try {
            action()
            fail("Expected ${T::class.java.simpleName}")
        } catch (error: Exception) {
            if (error !is T) throw error
        }
    }
}
