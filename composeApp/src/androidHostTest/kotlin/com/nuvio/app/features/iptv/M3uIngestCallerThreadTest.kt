package com.nuvio.app.features.iptv

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.content.IptvContentDbDriver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/**
 * TUVORA-ANDROID-PHONE-F: "Refresh now" and the scheduled refresh call the import from Main, and the last rows were
 * saved with runBlocking on that caller, so a busy database froze the app. The caller's thread must stay free.
 */
class M3uIngestCallerThreadTest {

    private val ui = Executors.newSingleThreadExecutor()
    private val databaseHeld = CountDownLatch(1)
    private val releaseDatabase = CountDownLatch(1)

    private val transport = object : IptvTransport {
        override suspend fun getText(url: String, dnsProvider: String?): String = error("not used")

        override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
            "#EXTM3U\n#EXTINF:-1 group-title=\"News\",BBC One\nhttp://panel.test/live/1.ts".lines().forEach(onLine)
            // Another writer takes the database just before the last rows are saved.
            thread(isDaemon = true) {
                runBlocking { IptvContentDb.gate.withLock { databaseHeld.countDown(); releaseDatabase.await(20, TimeUnit.SECONDS) } }
            }
            databaseHeld.await(5, TimeUnit.SECONDS)
        }
    }

    @BeforeTest
    fun setUp() {
        IptvTransport.current = transport
        IptvContentDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
    }

    @AfterTest
    fun tearDown() {
        releaseDatabase.countDown()
        IptvTransport.current = IptvTransport.Platform
        ui.shutdown()
    }

    @Test
    fun `an import waiting on the database leaves the caller's thread free`() = runBlocking {
        val acc = XtreamAccount(
            id = "caller-thread-${kotlin.random.Random.nextLong()}", name = "P", baseUrl = "http://panel.test/list.m3u",
            username = "", password = "", sourceType = SOURCE_TYPE_M3U_URL,
        )
        val import = async(ui.asCoroutineDispatcher()) { M3UClient.ingest(acc) }
        assertTrue(databaseHeld.await(10, TimeUnit.SECONDS), "the import reached its last save")

        // Long enough for the import to reach the save it is about to wait on.
        Thread.sleep(300)
        val drew = CountDownLatch(1)
        ui.execute { drew.countDown() }

        assertTrue(drew.await(3, TimeUnit.SECONDS), "the caller's thread was blocked by the import")
        releaseDatabase.countDown()
        assertTrue(import.await().isSuccess, "the import still lands")
    }
}
