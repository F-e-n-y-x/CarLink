package com.carlink.app.update

import android.app.Application
import com.carlink.app.ui.UiPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * The updater's flow with fakes for GitHub, the verifier's inspector and the installer. Every
 * fake answers at once and the dispatcher is Unconfined, so each call runs to its end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class UpdateControllerTest {
    @get:Rule val temp = TemporaryFolder()

    private val hour = 60 * 60 * 1000L
    private var now = 1_760_000_000_000L
    private val apkBytes = "the new CarLink"
    private var release = UpdatePolicyTest.release("v1.1.0")
    private var outcome: CheckOutcome = CheckOutcome.Newer(release)
    private var checks = 0
    private var facts: ApkFacts? = ApkFacts(Updates.RELEASE_PACKAGE, 10100L, setOf(ReleaseKey.normalized))
    private var checksum: String? = null
    private var downloadFails = false
    private val installer = FakeInstaller()
    private val prefs = MemoryPrefs()
    private lateinit var downloadDir: File

    private val http = object : UpdateHttp {
        override fun getText(url: String, accept: String?): HttpText =
            HttpText(200, checksum ?: JavaSha256.sha256Hex(apkBytes.toByteArray()) + "  CarLink-1.1.0.apk")

        override fun download(url: String, destination: File, isCancelled: () -> Boolean, onProgress: (Long, Long?) -> Unit) {
            if (downloadFails) throw IOException("connection reset")
            destination.parentFile!!.mkdirs()
            destination.writeText(apkBytes)
            onProgress(apkBytes.length.toLong(), apkBytes.length.toLong())
        }
    }

    private var quiet: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    private fun controller(
        supported: Boolean = true,
        prefs: UpdatePrefs = this.prefs,
        http: UpdateHttp = this.http,
        io: CoroutineContext = Dispatchers.Unconfined,
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        log: (String) -> Unit = {},
        awaitSessionQuiet: suspend () -> Unit = { quiet?.await() },
    ): UpdateController {
        downloadDir = File(temp.root, "updates")
        return UpdateController(
            scope = scope, io = io,
            source = { checks++; outcome }, http = http,
            verifier = UpdateVerifier(JavaSha256, { facts }, Updates.RELEASE_PACKAGE, 10000L),
            installer = installer, prefs = prefs, current = AppVersion(1, 0, 0), supported = supported,
            downloadDir = downloadDir, clock = { now }, log = log, awaitSessionQuiet = awaitSessionQuiet,
        )
    }

    /**
     * Cancel, then "Download & install" at once: the cancelled attempt's thread stays blocked in a
     * read and only later gives up, deleting its partial file. It must not take the new attempt's
     * file with it.
     */
    @Test fun aCancelledDownloadFinishingLateLeavesTheNextAttemptsFileAlone() {
        val firstStarted = CountDownLatch(1)
        val firstMayEnd = CountDownLatch(1)
        val firstEnded = CountDownLatch(1)
        val secondWaiting = CountDownLatch(1)
        val calls = AtomicInteger()
        val slowHttp = object : UpdateHttp {
            override fun getText(url: String, accept: String?) = http.getText(url, accept)
            override fun download(url: String, destination: File, isCancelled: () -> Boolean, onProgress: (Long, Long?) -> Unit) {
                if (calls.incrementAndGet() == 1) {
                    destination.writeText("the new Car")
                    firstStarted.countDown()
                    // Blocked in input.read() until the server's next bytes (or the read timeout).
                    firstMayEnd.await(10, TimeUnit.SECONDS)
                    // UrlConnectionHttp deletes the partial file whenever a download ends badly.
                    destination.delete()
                    throw DownloadCancelledException()
                }
                http.download(url, destination, isCancelled, onProgress)
            }
        }
        val gate = CompletableDeferred<Unit>()
        val io = Executors.newCachedThreadPool().asCoroutineDispatcher()
        try {
            val c = controller(
                http = slowHttp, io = io,
                log = { if (it == "download cancelled") firstEnded.countDown() },
                awaitSessionQuiet = { secondWaiting.countDown(); gate.await() },
            )
            c.checkNow()
            val checked = System.currentTimeMillis() + 10_000
            while (c.state.value == UpdateState.Checking && System.currentTimeMillis() < checked) Thread.sleep(10)
            assertEquals(UpdateState.Available(release), c.state.value)
            c.download()
            assertTrue(firstStarted.await(10, TimeUnit.SECONDS))
            c.cancel()
            assertEquals(UpdateState.Available(release), c.state.value)
            c.download()
            assertTrue("the second attempt is verified and waits to install", secondWaiting.await(10, TimeUnit.SECONDS))
            firstMayEnd.countDown()
            assertTrue(firstEnded.await(10, TimeUnit.SECONDS))
            gate.complete(Unit)
            val deadline = System.currentTimeMillis() + 10_000
            while (installer.installed.isEmpty() && c.state.value !is UpdateState.Failed &&
                System.currentTimeMillis() < deadline
            ) Thread.sleep(10)
            assertEquals(UpdateState.Installing(release), c.state.value)
            assertEquals(apkBytes, installer.installed.single())
        } finally {
            io.close()
        }
    }

    /**
     * The real UrlConnectionHttp only checks for Cancel between reads, so a cancelled attempt
     * blocked in a read usually ends with the read timeout. Run on one thread, like MainScope().
     */
    @Test fun aCancelledDownloadEndingInAReadTimeoutLeavesTheNextAttemptAlone() =
        staleAttemptEnds(inChecksum = false)

    /** The same for an attempt cancelled while the checksum fetch is blocked in its read. */
    @Test fun aCancelledChecksumFetchEndingInAReadTimeoutLeavesTheNextAttemptAlone() =
        staleAttemptEnds(inChecksum = true)

    private fun staleAttemptEnds(inChecksum: Boolean) {
        val firstStarted = CountDownLatch(1)
        val firstMayEnd = CountDownLatch(1)
        val firstEnded = CountDownLatch(1)
        val secondWaiting = CountDownLatch(1)
        val calls = AtomicInteger()
        fun blockThenTimeOut() {
            firstStarted.countDown()
            firstMayEnd.await(10, TimeUnit.SECONDS)
            throw SocketTimeoutException("Read timed out")
        }
        val slowHttp = object : UpdateHttp {
            override fun getText(url: String, accept: String?): HttpText {
                if (inChecksum && calls.incrementAndGet() == 1) blockThenTimeOut()
                return http.getText(url, accept)
            }
            override fun download(url: String, destination: File, isCancelled: () -> Boolean, onProgress: (Long, Long?) -> Unit) {
                if (!inChecksum && calls.incrementAndGet() == 1) {
                    destination.writeText("the new Car")
                    // UrlConnectionHttp deletes the partial file whenever a download ends badly.
                    try { blockThenTimeOut() } finally { destination.delete() }
                }
                http.download(url, destination, isCancelled, onProgress)
            }
        }
        val gate = CompletableDeferred<Unit>()
        val io = Executors.newCachedThreadPool().asCoroutineDispatcher()
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        fun <T> onMain(block: () -> T): T = runBlocking(main) { block() }
        try {
            val c = controller(
                http = slowHttp, io = io, scope = CoroutineScope(main),
                log = { if (it == "download cancelled") firstEnded.countDown() },
                awaitSessionQuiet = { secondWaiting.countDown(); gate.await() },
            )
            onMain { c.checkNow() }
            val checked = System.currentTimeMillis() + 10_000
            while (c.state.value == UpdateState.Checking && System.currentTimeMillis() < checked) Thread.sleep(10)
            assertEquals(UpdateState.Available(release), c.state.value)
            onMain { c.download() }
            assertTrue(firstStarted.await(10, TimeUnit.SECONDS))
            onMain { c.cancel() }
            assertEquals(UpdateState.Available(release), c.state.value)
            onMain { c.download() }
            assertTrue("the second attempt is verified and waits to install", secondWaiting.await(10, TimeUnit.SECONDS))
            firstMayEnd.countDown()
            assertTrue("the stale attempt ends as cancelled", firstEnded.await(10, TimeUnit.SECONDS))
            assertFalse(c.state.value is UpdateState.Failed)
            gate.complete(Unit)
            val deadline = System.currentTimeMillis() + 10_000
            while (installer.installed.isEmpty() && c.state.value !is UpdateState.Failed &&
                System.currentTimeMillis() < deadline
            ) Thread.sleep(10)
            assertEquals(UpdateState.Installing(release), c.state.value)
            assertEquals(apkBytes, installer.installed.single())
        } finally {
            firstMayEnd.countDown()
            io.close()
            main.close()
        }
    }

    /** Home resumes many times while the permitted install waits for the session to end: one install. */
    @Test fun resumingHomeAgainStartsNoSecondInstall() {
        quiet = CompletableDeferred()
        installer.allowed = false
        val c = controller()
        c.checkNow()
        c.download()
        assertEquals(UpdateState.NeedsPermission(release), c.state.value)
        installer.allowed = true
        repeat(3) { c.maybeAutoCheck(sessionQuiet = false) }
        quiet!!.complete(Unit)
        assertEquals(UpdateState.Installing(release), c.state.value)
        assertEquals(1, installer.installed.size)
    }

    /** Cancel reaches the install that waits for the session to end, however often Home resumed. */
    @Test fun cancelStopsTheInstallWaitingForTheSession() {
        quiet = CompletableDeferred()
        installer.allowed = false
        val c = controller()
        c.checkNow()
        c.download()
        installer.allowed = true
        repeat(3) { c.maybeAutoCheck(sessionQuiet = false) }
        c.cancel()
        assertEquals(UpdateState.Available(release), c.state.value)
        quiet!!.complete(Unit)
        assertEquals("nothing installs and nothing fails after Cancel", UpdateState.Available(release), c.state.value)
        assertTrue(installer.installed.isEmpty())
    }

    @Test fun installWaitsUntilNoSessionRuns() {
        quiet = kotlinx.coroutines.CompletableDeferred()
        val c = controller()
        c.checkNow()
        c.download()
        assertTrue("nothing installs over a projection", installer.installed.isEmpty())
        quiet!!.complete(Unit)
        assertEquals(UpdateState.Installing(release), c.state.value)
        assertEquals(apkBytes, installer.installed.single())
    }

    @Test fun noAutomaticCheckDuringASession() {
        val c = controller()
        assertFalse(c.maybeAutoCheck(sessionQuiet = false))
        assertEquals(0, checks)
        assertEquals(UpdateState.Idle, c.state.value)
        assertTrue(c.maybeAutoCheck(sessionQuiet = true))
        assertEquals(UpdateState.Available(release), c.state.value)
    }

    @Test fun automaticCheckWaitsSixHoursAfterLater() {
        val c = controller()
        c.maybeAutoCheck(true)
        c.later()
        assertEquals(UpdateState.Idle, c.state.value)
        now += 5 * hour
        assertFalse(c.maybeAutoCheck(true))
        now += 1 * hour
        assertTrue(c.maybeAutoCheck(true))
        assertEquals(2, checks)
        assertEquals(UpdateState.Available(release), c.state.value)
    }

    @Test fun debugBuildsAndTheSwitchStopChecks() {
        assertFalse(controller(supported = false).maybeAutoCheck(true))
        controller(supported = false).checkNow()
        prefs.autoCheckUpdates = false
        assertFalse(controller().maybeAutoCheck(true))
        assertEquals(0, checks)
    }

    @Test fun theReportSheetLearnsOfANewerVersionAndCanOfferIt() {
        val c = controller()
        c.refreshNewer()
        assertEquals("a quiet check: no dialog", UpdateState.Idle, c.state.value)
        assertEquals(release, c.newer.value)
        c.refreshNewer()
        assertEquals("known already: no second request", 1, checks)
        c.offerNewer()
        assertEquals(UpdateState.Available(release), c.state.value)
        // Ignored for the automatic dialog, still named on the report sheet.
        c.ignore()
        assertEquals(release, c.newer.value)
        assertNull(controller(supported = false).also { it.refreshNewer() }.newer.value)
    }

    @Test fun aCheckWithoutAnAnswerIsTriedAgainSoon() {
        val c = controller()
        outcome = CheckOutcome.Failed("no internet yet")
        assertTrue(c.maybeAutoCheck(true))
        assertEquals("not a check", 0L, prefs.lastUpdateCheckMillis)
        assertEquals(0L, c.lastCheck.value)
        now += 4 * 60_000L
        assertFalse(c.maybeAutoCheck(true))
        now += 60_000L
        outcome = CheckOutcome.RateLimited
        assertTrue(c.maybeAutoCheck(true))
        now += hour - 1
        assertFalse("GitHub asked to wait", c.maybeAutoCheck(true))
        now += 1
        outcome = CheckOutcome.UpToDate
        assertTrue(c.maybeAutoCheck(true))
        assertEquals(now, prefs.lastUpdateCheckMillis)
        now += 5 * hour
        assertFalse("answered: six hours", c.maybeAutoCheck(true))
        now += hour
        assertTrue(c.maybeAutoCheck(true))
    }

    @Test fun aCheckBeforeTheNetworkIsUpIsRepeatedOnceItIs() {
        val c = controller()
        outcome = CheckOutcome.Failed("unknown host")
        assertTrue(c.maybeAutoCheck(true, online = false))
        now += 30 * 60_000L
        assertFalse("still no network", c.maybeAutoCheck(true, online = false))
        assertTrue("the network is up", c.maybeAutoCheck(true, online = true))
        assertFalse("that one failed too: five minutes", c.maybeAutoCheck(true, online = true))
        now += hour
        outcome = CheckOutcome.UpToDate
        assertTrue("internet Android knows nothing of", c.maybeAutoCheck(true, online = false))
        assertEquals(now, prefs.lastUpdateCheckMillis)
    }

    @Test fun anAnswerThatCameAfterLeavingAboutDoesNotStopTheChecks() {
        val c = controller()
        for (late in listOf(CheckOutcome.UpToDate, CheckOutcome.Failed("timeout"))) {
            outcome = late
            c.checkNow()
            now += 7 * hour
            assertTrue("$late", c.maybeAutoCheck(true))
            assertEquals(UpdateState.Idle, c.state.value)
            now += 7 * hour
        }
    }

    @Test fun aBetaFoundEarlierIsNotOfferedOnStable() {
        val c = controller()
        c.setTestVersions(true)
        c.refreshNewer()
        assertEquals(release, c.newer.value)
        c.setTestVersions(false)
        assertFalse(prefs.testVersions)
        assertNull(c.newer.value)
        c.offerNewer()
        assertEquals(UpdateState.Idle, c.state.value)
    }

    @Test fun changingTheChannelClearsTheAnswerAndBetaIsCheckedSoon() {
        val c = controller()
        outcome = CheckOutcome.UpToDate
        c.checkNow()
        assertEquals(UpdateState.UpToDate, c.state.value)
        c.setTestVersions(false)
        assertEquals("the same channel changes nothing", UpdateState.UpToDate, c.state.value)
        c.setTestVersions(true)
        assertEquals(UpdateState.Idle, c.state.value)
        assertTrue("the next automatic check is due at once", c.maybeAutoCheck(true))
    }

    @Test fun aCheckOfTheOtherChannelNeverAnswers() {
        val queue = ArrayDeque<Runnable>()
        val io = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
        }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
        val c = controller(io = io)
        c.setTestVersions(true)
        c.checkNow()
        assertEquals(UpdateState.Checking, c.state.value)
        c.setTestVersions(false)
        runAll()
        assertEquals(UpdateState.Idle, c.state.value)
        assertNull(c.newer.value)
        outcome = CheckOutcome.UpToDate
        c.checkNow()
        runAll()
        assertEquals("a new check works", UpdateState.UpToDate, c.state.value)
    }

    @Test fun changingTheChannelLeavesAnInstallWaitingForTheSessionAlone() {
        val c = controller()
        c.checkNow()
        quiet = kotlinx.coroutines.CompletableDeferred()
        c.download()
        c.setTestVersions(true)
        quiet!!.complete(Unit)
        assertEquals(1, installer.installed.size)
    }

    @Test fun ignoredVersionIsNotOfferedAgainButANewerOneIs() {
        val c = controller()
        c.maybeAutoCheck(true)
        c.ignore()
        assertEquals("v1.1.0", prefs.ignoredUpdateTag)
        now += 7 * hour
        c.maybeAutoCheck(true)
        assertEquals(UpdateState.Idle, c.state.value)
        release = UpdatePolicyTest.release("v1.2.0")
        outcome = CheckOutcome.Newer(release)
        now += 7 * hour
        c.maybeAutoCheck(true)
        assertEquals(UpdateState.Available(release), c.state.value)
    }

    @Test fun ignoredVersionPersistsInUiPreferences() {
        val app = RuntimeEnvironment.getApplication()
        val c = controller(prefs = UiPreferences(app))
        c.checkNow()
        c.ignore()
        val reopened = UiPreferences(app)
        assertEquals("v1.1.0", reopened.ignoredUpdateTag)
        assertEquals(now, reopened.lastUpdateCheckMillis)
        assertTrue("on by default", reopened.autoCheckUpdates)
        // A fresh start within six hours stays quiet; the ignored tag stays silent after that.
        assertFalse(controller(prefs = reopened).maybeAutoCheck(true))
        now += 7 * hour
        val later = controller(prefs = UiPreferences(app))
        assertTrue(later.maybeAutoCheck(true))
        assertEquals(UpdateState.Idle, later.state.value)
    }

    @Test fun manualCheckAnswers() {
        val c = controller()
        outcome = CheckOutcome.UpToDate
        c.checkNow()
        assertEquals(UpdateState.UpToDate, c.state.value)
        c.dismiss()
        outcome = CheckOutcome.RateLimited
        c.checkNow()
        assertEquals(UpdateState.CheckFailed(rateLimited = true), c.state.value)
        c.dismiss()
        outcome = CheckOutcome.Failed("offline")
        c.checkNow()
        assertEquals(UpdateState.CheckFailed(rateLimited = false), c.state.value)
    }

    @Test fun automaticFailuresStaySilent() {
        outcome = CheckOutcome.RateLimited
        val c = controller()
        c.maybeAutoCheck(true)
        assertEquals(UpdateState.Idle, c.state.value)
    }

    @Test fun downloadVerifyAndInstall() {
        val c = controller()
        c.checkNow()
        c.download()
        assertEquals(UpdateState.Installing(release), c.state.value)
        assertEquals(apkBytes, installer.installed.single())
        assertEquals("the checked APK stays until Android answers", 1, downloadDir.listFiles()!!.size)
        c.onInstallStatus(InstallStatus.WaitingForUser)
        assertEquals(UpdateState.Installing(release), c.state.value)
        c.onInstallStatus(InstallStatus.Aborted)
        assertEquals(UpdateError.INSTALL_CANCELLED, (c.state.value as UpdateState.Failed).error)
        assertTrue(c.state.value.offersManualInstall)
        c.dismiss()
        assertTrue("closing the failure deletes it", downloadDir.listFiles().isNullOrEmpty())
    }

    @Test fun aSuccessfulInstallDeletesTheApk() {
        val c = controller()
        c.checkNow()
        c.download()
        c.onInstallStatus(InstallStatus.Success)
        assertEquals(UpdateState.Idle, c.state.value)
        assertTrue(downloadDir.listFiles().isNullOrEmpty())
    }

    @Test fun anInstallScreenThatNeverComesCanBeInstalledByHand() {
        val c = controller()
        c.checkNow()
        c.download()
        assertTrue(c.state.value.offersManualInstall)
        c.installManually()
        assertEquals(apkBytes, installer.openedManually.single().readText())
        assertEquals("Installing stays up", UpdateState.Installing(release), c.state.value)
    }

    @Test fun aFailedInstallKeepsTheCheckedApkForAManualInstall() {
        installer.installFails = true
        val c = controller()
        c.checkNow()
        c.download()
        assertEquals(UpdateError.INSTALL, (c.state.value as UpdateState.Failed).error)
        c.installManually()
        assertEquals(apkBytes, installer.openedManually.single().readText())
    }

    @Test fun noAppForTheManualInstallIsAFailureThatKeepsTheApk() {
        installer.viewerExists = false
        val c = controller()
        c.checkNow()
        c.download()
        c.installManually()
        val failed = c.state.value as UpdateState.Failed
        assertEquals(UpdateError.INSTALL, failed.error)
        assertEquals(1, downloadDir.listFiles()!!.size)
    }

    @Test fun noManualInstallAfterAFailedCheck() {
        facts = facts!!.copy(signerSha256 = setOf("f".repeat(64)))
        val c = assertFailure(UpdateError.WRONG_SIGNER)
        assertFalse(c.state.value.offersManualInstall)
        c.installManually()
        assertTrue(installer.openedManually.isEmpty())
    }

    @Test fun askForInstallPermissionThenContinue() {
        installer.allowed = false
        val c = controller()
        c.checkNow()
        c.download()
        assertEquals(UpdateState.NeedsPermission(release), c.state.value)
        c.openInstallPermission()
        assertTrue(installer.openedSettings)
        // Back on Home without allowing it: still waiting.
        c.maybeAutoCheck(true)
        assertEquals(UpdateState.NeedsPermission(release), c.state.value)
        installer.allowed = true
        c.maybeAutoCheck(true)
        assertEquals(UpdateState.Installing(release), c.state.value)
        assertEquals(1, installer.installed.size)
    }

    @Test fun checksumMismatchDeletesTheFile() {
        checksum = "0".repeat(64)
        assertFailure(UpdateError.CHECKSUM_MISMATCH)
    }

    /** Releases after 1.1.0 have no `.sha256` for most APKs: GitHub's digest is used and nothing is fetched. */
    private fun useDigest(hex: String) {
        checksum = "Not Found"
        release = release.copy(checksumUrl = null, sha256 = hex)
        outcome = CheckOutcome.Newer(release)
    }

    @Test fun gitHubsDigestIsEnoughToInstall() {
        useDigest(JavaSha256.sha256Hex(apkBytes.toByteArray()))
        val c = controller()
        c.checkNow()
        c.download()
        assertEquals(UpdateState.Installing(release), c.state.value)
        assertEquals(1, installer.installed.size)
    }

    /** The universal APK keeps its `.sha256` for old copies; the digest wins, so that file is not even read. */
    @Test fun theDigestWinsOverTheChecksumFile() {
        checksum = "0".repeat(64)
        release = release.copy(sha256 = JavaSha256.sha256Hex(apkBytes.toByteArray()))
        outcome = CheckOutcome.Newer(release)
        val c = controller()
        c.checkNow()
        c.download()
        assertEquals(UpdateState.Installing(release), c.state.value)
    }

    @Test fun wrongDigestDeletesTheFile() {
        useDigest("0".repeat(64))
        assertFailure(UpdateError.CHECKSUM_MISMATCH)
    }

    @Test fun missingChecksumFails() {
        checksum = "Not Found"
        assertFailure(UpdateError.CHECKSUM_MISSING)
    }

    @Test fun wrongSignerDeletesTheFile() {
        facts = facts!!.copy(signerSha256 = setOf("f".repeat(64)))
        assertFailure(UpdateError.WRONG_SIGNER)
    }

    @Test fun olderApkDeletesTheFile() {
        facts = facts!!.copy(versionCode = 10000L)
        assertFailure(UpdateError.NOT_NEWER)
    }

    @Test fun networkFailureCanBeRetried() {
        downloadFails = true
        val c = assertFailure(UpdateError.DOWNLOAD)
        assertTrue(UpdateError.DOWNLOAD.canRetry)
        downloadFails = false
        c.download()
        assertEquals(UpdateState.Installing(release), c.state.value)
    }

    @Test fun staleDownloadsAreRemovedAtStart() {
        val stale = File(temp.root, "updates/CarLink-0.9.0.apk").apply { parentFile!!.mkdirs(); writeText("old") }
        controller()
        assertFalse(stale.exists())
    }

    private fun assertFailure(error: UpdateError): UpdateController {
        val c = controller()
        c.checkNow()
        c.download()
        val failed = c.state.value as UpdateState.Failed
        assertEquals(error, failed.error)
        assertTrue("no APK left behind", downloadDir.listFiles().isNullOrEmpty())
        assertTrue(installer.installed.isEmpty())
        return c
    }

    private class MemoryPrefs : UpdatePrefs {
        override var autoCheckUpdates = true
        override var testVersions = false
        override var ignoredUpdateTag: String? = null
        override var lastUpdateCheckMillis = 0L
    }

    private class FakeInstaller : UpdateInstaller {
        var allowed = true
        var openedSettings = false
        var installFails = false
        var viewerExists = true
        val installed: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        val openedManually = mutableListOf<File>()
        override fun canInstall() = allowed
        override fun openInstallPermissionSettings() { openedSettings = true }
        override fun install(file: File) {
            if (installFails) throw IOException("session refused")
            installed += file.readText()
        }
        override fun openForManualInstall(file: File): Boolean = viewerExists.also { if (it) openedManually += file }
    }
}
