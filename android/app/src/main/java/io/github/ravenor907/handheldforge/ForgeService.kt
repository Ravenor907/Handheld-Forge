package io.github.ravenor907.handheldforge

import android.net.Uri
import android.provider.OpenableColumns

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.ravenor907.handheldforge.core.BlockDevice
import io.github.ravenor907.handheldforge.core.CancelledException
import io.github.ravenor907.handheldforge.core.CorruptImageException
import io.github.ravenor907.handheldforge.core.Distro
import io.github.ravenor907.handheldforge.core.DriveTest
import io.github.ravenor907.handheldforge.core.ExFatFiles
import io.github.ravenor907.handheldforge.core.Ext4
import io.github.ravenor907.handheldforge.core.Fat32
import io.github.ravenor907.handheldforge.core.Ntfs
import io.github.ravenor907.handheldforge.core.LogFn
import io.github.ravenor907.handheldforge.core.StageFn
import io.github.ravenor907.handheldforge.core.WriteException
import io.github.ravenor907.handheldforge.core.DownloadException
import io.github.ravenor907.handheldforge.core.Preflight
import io.github.ravenor907.handheldforge.core.Downloader
import io.github.ravenor907.handheldforge.core.ImageKind
import io.github.ravenor907.handheldforge.core.ImageStore
import io.github.ravenor907.handheldforge.core.ImageWriter
import io.github.ravenor907.handheldforge.core.Progress
import io.github.ravenor907.handheldforge.core.Ventoy
import io.github.ravenor907.handheldforge.core.VentoyImport
import io.github.ravenor907.handheldforge.core.VentoyDrive
import io.github.ravenor907.handheldforge.core.PlainDrive
import io.github.ravenor907.handheldforge.core.Stage
import io.github.ravenor907.handheldforge.usb.UsbSticks
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import kotlin.random.Random

/** Runs download, verify, write and read-back in the foreground so the phone can sleep the screen. */
class ForgeService : Service() {
    private var worker: Thread? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val distroId = intent?.getStringExtra(EXTRA_DISTRO)
        val stickKey = intent?.getStringExtra(EXTRA_STICK)
        if (distroId == null || stickKey == null || worker != null) return START_NOT_STICKY

        ensureChannel()
        goForeground()
        val file = intent.getStringExtra(EXTRA_URI)?.let { Uri.parse(it) }
        worker = Thread({
            when {
                distroId == FORMAT_ID || distroId == VENTOY_ID -> runTool(distroId, stickKey, intent.getBooleanExtra(EXTRA_SECURE_BOOT, true))
                distroId == IMPORT_ID -> runImport(intent.getStringArrayListExtra(EXTRA_URIS).orEmpty().map { Uri.parse(it) }, stickKey)
                distroId == TEST_ID -> runTest(stickKey)
                distroId == BIOS_ID -> runBios(
                    intent.getStringExtra(EXTRA_FORMAT).orEmpty(),
                    file, intent.getStringExtra(EXTRA_NAME).orEmpty(), stickKey, intent.getLongExtra(EXTRA_BYTES, -1L),
                )
                distroId == CHECK_ID -> runCheck(intent.getStringExtra(EXTRA_CHECK_DISTRO), file, stickKey)
                file != null -> runFile(file, stickKey)
                else -> run(distroId, stickKey)
            }
        }, "forge").also { it.start() }
        return START_NOT_STICKY
    }

    /**
     * "Connected device" has no time limit and fits a job that drives a USB stick; the
     * "data sync" type Android 15 caps at 6 hours a day is only the fallback.
     */
    private fun goForeground() {
        val n = notification("Starting", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ServiceCompat.startForeground(this, NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                return
            } catch (e: Exception) {
                Jobs.log("Running as a data sync service (${e.javaClass.simpleName})")
            }
            ServiceCompat.startForeground(this, NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ServiceCompat.startForeground(this, NOTIFY_ID, n, 0)
        }
    }

    /** Android 15 calls this when a data sync service hits its daily limit; stop cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Jobs.cancel("Android stopped the job because it ran too long in the background. Keep the app open and try again.")
    }

    /** Writes a file the person picked (an ISO or disk image), byte for byte, then reads it back. */
    private fun runFile(uri: Uri, stickKey: String) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:write")
        wake.acquire(4 * 60 * 60 * 1000L)
        try {
            val (name, size) = describeFile(this, uri)
            if (size <= 0) throw IOException("Couldn't read the size of $name. Copy it to the phone's storage and try again.")
            // Judge the file by its contents; the name and Android's type can't be trusted.
            val kind = sniffFile(this, uri)
            if (!kind.writable) throw IOException("$name is a ${kind.label} file, which can't be written yet. Unpack it first.")
            Jobs.log("$name: ${kind.label}")
            val sticks = UsbSticks(this)
            val device = sticks.device(stickKey) ?: throw IOException("The USB drive was unplugged.")
            val stage = { st: Stage, d: Long, t: Long ->
                Jobs.progress(st, d, t)
                maybeNotify(st, d, t)
            }
            Jobs.log("Writing $name (%.1f GB)".format(size / 1e9))
            sticks.open(device).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                logDrive(s)
                if (!kind.compressed && s.disk.sizeBytes < size) throw IOException("This drive is too small for $name.")
                try {
                    ImageWriter.writeStream(
                        { contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open $name") },
                        size, ImageKind.decoder(kind), s.disk, null, stage, Jobs::log, { Jobs.cancelRequested },
                        verify = !Labs.skipCheck(this),
                    )
                } catch (e: CorruptImageException) {
                    throw IOException("$name is damaged or isn't a compressed disk image. Download it again.")
                }
            }
            Jobs.finish(Outcome.OK, "")
            done("$name is on the drive")
        } catch (e: CancelledException) {
            Jobs.finish(Outcome.CANCELLED, listOfNotNull(Jobs.cancelReason, "The drive is unfinished, so write it again before booting from it.").joinToString(" "))
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            Jobs.finish(Outcome.ERROR, e.message ?: e.javaClass.simpleName)
            done("The drive wasn't finished")
        } finally {
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    /** Format drive (plain exFAT) or install Ventoy. */
    private fun runTool(tool: String, stickKey: String, secureBoot: Boolean) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:write")
        wake.acquire(60 * 60 * 1000L)
        try {
            val sticks = UsbSticks(this)
            val stage = { st: Stage, d: Long, t: Long ->
                Jobs.progress(st, d, t)
                maybeNotify(st, d, t)
            }
            val cancel = { Jobs.cancelRequested }
            val ventoy = if (tool == VENTOY_ID) {
                val dl = Downloader(isoDir(this), readKey = { "" }, userAgent = "HandheldForge-Android/${BuildConfigCompat.versionName(this)}")
                Ventoy.fetchLatest(dl, File(isoDir(this), ImageStore.VENTOY), stage, Jobs::log, cancel)
            } else {
                null
            }
            val device = sticks.device(stickKey) ?: throw IOException("The USB drive was unplugged.")
            sticks.open(device).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                logDrive(s)
                if (ventoy != null) {
                    Ventoy.install(s.disk, ventoy.second, stage, Jobs::log, cancel, secureBoot = secureBoot)
                } else {
                    PlainDrive.format(s.disk, stage = stage, log = Jobs::log, cancel = cancel)
                }
            }
            if (ventoy != null) {
                // Ventoy's download has done its job once it's on the drive (unless it's kept).
                val store = Storage.store(this)
                val dir = File(isoDir(this), ImageStore.VENTOY)
                store.used(ImageStore.VENTOY, dir)
                store.afterWrite(ImageStore.VENTOY, dir).takeIf { it > 0 }?.let {
                    val note = ImageStore.freedNote(it, "the Ventoy download now that it's installed")
                    Jobs.log(note)
                    Storage.noteFromJob(this, note)
                }
            }
            Jobs.finish(
                Outcome.OK, ventoy?.first?.version ?: "",
                if (ventoy != null) setOf(if (secureBoot) FLAG_SB_ON else FLAG_SB_OFF) else emptySet(),
            )
            done(if (ventoy != null) "Ventoy ${ventoy.first.version} is installed" else "The drive is formatted")
        } catch (e: CancelledException) {
            Jobs.finish(Outcome.CANCELLED, "Stopped. The drive is unfinished; run it again before using the drive.")
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            Jobs.finish(Outcome.ERROR, e.message ?: e.javaClass.simpleName)
            done("The drive wasn't finished")
        } finally {
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    /**
     * Format drive as [formatName]: empty ([uri] null), or holding a file or everything in a zip (a
     * BIOS update, say). exFAT with no file is [runTool]'s.
     */
    private fun runBios(formatName: String, uri: Uri?, newName: String, stickKey: String, expectedBytes: Long) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:write")
        // As long as an import: a big file on a slow stick takes hours.
        wake.acquire(4 * 60 * 60 * 1000L)
        var erased = false
        try {
            val stage = { st: Stage, d: Long, t: Long ->
                Jobs.progress(st, d, t)
                maybeNotify(st, d, t)
            }
            val format = DriveFormat.valueOf(formatName)
            val (picked, size) = if (uri == null) "" to -1L else describeFile(this, uri)
            val sticks = UsbSticks(this)
            val result = BiosJob.run(
                uri?.let { u -> { contentResolver.openInputStream(u) ?: throw IOException("Couldn't open $picked") } },
                newName.ifBlank { picked }, size, cacheDir, expectedBytes,
                { use ->
                    val device = sticks.device(stickKey) ?: throw IOException("The USB drive was unplugged.")
                    sticks.open(device).use { s ->
                        s.disk.onNote = { Jobs.log(it) }
                        logDrive(s)
                        use(s.disk)
                    }
                },
                stage, Jobs::log, { Jobs.cancelRequested }, verify = !Labs.skipCheck(this), onErase = { erased = true }, format = format,
            )
            Jobs.finish(
                Outcome.OK, result.names.joinToString("\n"),
                setOfNotNull(FLAG_BIOS, format.name, FLAG_RELEASED.takeIf { result.released }),
            )
            done("The drive is formatted")
        } catch (e: CancelledException) {
            Jobs.finish(
                Outcome.CANCELLED,
                listOfNotNull(Jobs.cancelReason, BiosJob.driveState(erased)).joinToString(" "),
                setOf(FLAG_BIOS),
            )
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            Jobs.finish(Outcome.ERROR, BiosJob.failure(e.message ?: e.javaClass.simpleName, erased), setOf(FLAG_BIOS))
            done("The drive wasn't finished")
        } finally {
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    /** Copies picked images onto a Ventoy drive's image partition (nothing is erased). */
    private fun runImport(uris: List<Uri>, stickKey: String) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:write")
        wake.acquire(4 * 60 * 60 * 1000L)
        try {
            if (uris.isEmpty()) throw IOException("No files were picked.")
            val stage = { st: Stage, d: Long, t: Long ->
                Jobs.progress(st, d, t)
                maybeNotify(st, d, t)
            }
            val cancel = { Jobs.cancelRequested }
            val sources = uris.map { u ->
                val (name, size) = describeFile(this, u)
                if (size < 0) throw IOException("Couldn't read the size of $name. Copy it to the phone's storage and try again.")
                VentoyImport.Source(name, size) { contentResolver.openInputStream(u) ?: throw IOException("Couldn't open $name") }
            }
            // Learn what each file is first (a quick look at its start), so a file that can't be added stops it early.
            val plans = sources.map { src ->
                VentoyImport.plan(src).also {
                    Jobs.log(
                        "${src.name}: ${it.content.label}, " + if (it.unpacks) {
                            "unpacked once, straight onto the drive, as ${it.targetName}"
                        } else {
                            "%.2f GB, copied as ${it.targetName}".format(it.targetSize / 1e9)
                        },
                    )
                    if (!it.bootable) Jobs.log("Note: Ventoy lists only .iso, .img, .wim, .vhd, .vhdx, .efi and .vtoy files, so ${it.targetName} won't show in its menu")
                }
            }
            val device = UsbSticks(this).device(stickKey) ?: throw IOException("The USB drive was unplugged.")
            val added = UsbSticks(this).open(device).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                val vd = VentoyDrive.detect(s.disk) ?: throw IOException("This drive doesn't have Ventoy on it any more.")
                val vol = vd.openData(s.disk)
                Jobs.log("Ventoy partition: %.1f GB free".format(vol.freeBytes / 1e9))
                VentoyImport.run(vol, plans, stage, Jobs::log, cancel, verify = !Labs.skipCheck(this))
            }
            Jobs.finish(Outcome.OK, added.joinToString("\n"), setOf(FLAG_IMPORT))
            done(if (added.size == 1) "${added[0]} is on the Ventoy drive" else "${added.size} images are on the Ventoy drive")
        } catch (e: CancelledException) {
            Jobs.finish(
                Outcome.CANCELLED,
                "Stopped. Files already copied are on the drive; the one being copied wasn't added.", setOf(FLAG_IMPORT),
            )
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            Jobs.finish(Outcome.ERROR, e.message ?: e.javaClass.simpleName, setOf(FLAG_IMPORT))
            done("The images weren't added")
        } finally {
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun run(distroId: String, stickKey: String) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:write")
        wake.acquire(4 * 60 * 60 * 1000L)
        // Keeps Wi-Fi at full speed with the screen off; without it some phones throttle or drop it.
        @Suppress("DEPRECATION")
        val wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HandheldForge:download")
            .apply { setReferenceCounted(false) }
        try {
            wifi.acquire()
        } catch (e: Exception) {
            Jobs.log("No Wi-Fi lock: ${e.message}")
        }
        try {
            val distro = catalog(this).first { it.id == distroId }
            val sticks = UsbSticks(this)
            val cancel = { Jobs.cancelRequested }
            val stage = { s: Stage, d: Long, t: Long ->
                Jobs.progress(s, d, t)
                maybeNotify(s, d, t)
            }

            // Check the stick before spending time on a big download.
            val device = sticks.device(stickKey) ?: throw IOException("The USB drive was unplugged.")
            sticks.open(device).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                logDrive(s)
                if (s.disk.sizeBytes < distro.minDriveBytes) {
                    throw IOException("This drive is too small. ${distro.name} needs ${distro.minDriveGb} GB or more.")
                }
            }

            val downloader = Downloader(
                isoDir(this),
                readKey = { path -> assets.open(path).bufferedReader().use { it.readText() } },
                userAgent = "HandheldForge-Android/${BuildConfigCompat.versionName(this)}",
            )
            val img = downloader.prepare(distro, stage, Jobs::log, cancel, stream = Labs.streamWrite(this))
            if (cancel()) throw CancelledException()
            val live = img.live
            val store = Storage.store(this)
            val saved = File(isoDir(this), img.source.filename)
            store.used(distro.id, saved)
            val notes = mutableListOf<String>()
            // A new version replaces the old one once it's verified: never two copies of one system.
            fun dropOlder() = store.replaceOlder(distro.id, saved).takeIf { it > 0 }?.let {
                notes += ImageStore.freedNote(it, "the older ${distro.name} image")
            }
            if (live == null) dropOlder()

            val again = sticks.device(stickKey)
                ?: throw IOException("The USB drive was unplugged during the download. Plug it back in and try again.")
            sticks.open(again).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                logDrive(s)
                try {
                    // Compressed disk images have no published checksum: bzip2's block CRCs and
                    // gzip's CRC catch a damaged download. bzip2 unpacks on every core.
                    val decode = decoderFor(distro)
                    val open = live?.let { l -> { l.open() } } ?: { img.file.inputStream() }
                    val rawSize = live?.total ?: img.file.length()
                    if (decode == null && s.disk.sizeBytes < rawSize) throw WriteException("This drive is too small for the image.")
                    ImageWriter.writeStream(
                        open, rawSize, decode ?: { it }, s.disk,
                        // A live download is checked once it's all in, below.
                        if (decode == null && live == null) img.sha256 else null,
                        stage, Jobs::log, cancel, verify = !Labs.skipCheck(this),
                    )
                    live?.finish(Jobs::log)
                    if (live != null) dropOlder()
                } catch (e: CorruptImageException) {
                    Jobs.log(e.message ?: "")
                    img.file.delete() // fetch a fresh copy next time
                    throw IOException("The download was corrupted, so it was deleted. Try again.")
                }
            }
            // The drive is made, so the download has done its job (unless it's kept).
            store.afterWrite(distro.id, saved).takeIf { it > 0 }?.let {
                notes += ImageStore.freedNote(it, "the downloaded image now that the drive is made")
            }
            notes.forEach(Jobs::log)
            notes.lastOrNull()?.let { Storage.noteFromJob(this, it) }
            Jobs.finish(Outcome.OK, notes.joinToString("\n"))
            done("${distro.name} is ready to boot")
        } catch (e: CancelledException) {
            val wasWriting = (Jobs.state.value as? JobState.Running)?.stage?.let { it >= Stage.WRITE } == true
            Jobs.finish(
                Outcome.CANCELLED,
                listOfNotNull(
                    Jobs.cancelReason,
                    if (wasWriting) {
                        "The drive is unfinished, so create it again before booting from it."
                    } else {
                        "Download paused. It picks up where it left off next time."
                    },
                ).joinToString(" "),
            )
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            val networkError = e is java.net.SocketException || e is java.net.SocketTimeoutException ||
                e is java.net.UnknownHostException || e is javax.net.ssl.SSLException ||
                e.message == "Connection closed early" ||
                (e is DownloadException && e.message?.startsWith("Couldn't reach") == true)
            Jobs.finish(Outcome.ERROR, Preflight.explain(e.message ?: e.javaClass.simpleName, Jobs.leftDuringJob, networkError))
            done("The drive wasn't finished")
        } finally {
            if (wifi.isHeld) wifi.release()
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notification(text: String, done: Long, total: Long): Notification {
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .setProgress(100, pct, total <= 0)
            .build()
    }

    private fun maybeNotify(s: Stage, d: Long, t: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify < 1000) return
        lastNotify = now
        // The same overall percentage and step as the app's screen.
        val job = Jobs.state.value as? JobState.Running ?: return
        val pct = (job.fraction * 100).toInt().coerceIn(0, 100)
        val text = "$pct%  " + Progress.describe(s, d, t, 0, job.distro, local = job.local).first
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, notification(text, pct.toLong(), 100))
    }

    private fun done(text: String) {
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, n)
    }

    private fun logDrive(s: io.github.ravenor907.handheldforge.usb.OpenStick) {
        Jobs.log("Drive: ${s.disk.name}, ${"%.1f".format(s.disk.sizeBytes / 1e9)} GB, connected at ${s.link}")
    }

    /** Labs: measures a drive's real speed and capacity (erases it), then formats it for normal use. */
    private fun runTest(stickKey: String) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:test")
        wake.acquire(4 * 60 * 60 * 1000L)
        try {
            val stage = { st: Stage, d: Long, t: Long ->
                Jobs.progress(st, d, t)
                maybeNotify(st, d, t)
            }
            val cancel = { Jobs.cancelRequested }
            val sticks = UsbSticks(this)
            val device = sticks.device(stickKey) ?: throw IOException("The USB drive was unplugged.")
            val report = sticks.open(device).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                logDrive(s)
                val r = DriveTest.run(s.disk, stage, Jobs::log, cancel)
                r.lines().forEach { Jobs.log(it) }
                Jobs.log("Formatting the drive so it's usable again")
                PlainDrive.format(s.disk, stage = { _, _, _ -> }, log = Jobs::log, cancel = cancel)
                r to s.link
            }
            val (r, link) = report
            val flags = setOf(FLAG_TEST) + if (r.fake || r.failing) setOf(FLAG_TEST_BAD) else emptySet()
            Jobs.finish(Outcome.OK, (r.lines() + "Connected at $link").joinToString("\n"), flags)
            done(if (r.fake || r.failing) "This drive failed the test" else "Drive test done")
        } catch (e: CancelledException) {
            Jobs.finish(Outcome.CANCELLED, "Stopped. The drive holds test data now; use Format drive to make it usable.", setOf(FLAG_TEST))
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            Jobs.finish(Outcome.ERROR, e.message ?: e.javaClass.simpleName, setOf(FLAG_TEST))
            done("The test didn't finish")
        } finally {
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    /** Labs: compares a drive with the image it was made from, writing nothing. */
    private fun runCheck(distroId: String?, uri: Uri?, stickKey: String) {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandheldForge:check")
        wake.acquire(4 * 60 * 60 * 1000L)
        var what = "the image"
        try {
            val stage = { st: Stage, d: Long, t: Long ->
                Jobs.progress(st, d, t)
                maybeNotify(st, d, t)
            }
            val cancel = { Jobs.cancelRequested }
            val (open, rawSize, decode) = if (uri != null) {
                val (name, size) = describeFile(this, uri)
                what = name
                val kind = sniffFile(this, uri)
                if (!kind.writable) throw IOException("$name is a ${kind.label} file, which can't be read here.")
                Triple({ contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open $name") }, size, ImageKind.decoder(kind))
            } else {
                val distro = catalog(this).first { it.id == distroId }
                what = distro.name
                val downloader = Downloader(
                    isoDir(this),
                    readKey = { path -> assets.open(path).bufferedReader().use { it.readText() } },
                    userAgent = "HandheldForge-Android/${BuildConfigCompat.versionName(this)}",
                )
                val img = downloader.prepare(distro, stage, Jobs::log, cancel)
                val store = Storage.store(this)
                store.used(distro.id, img.file)
                store.replaceOlder(distro.id, img.file).takeIf { it > 0 }?.let {
                    Jobs.log(ImageStore.freedNote(it, "the older ${distro.name} image"))
                }
                Triple({ img.file.inputStream() }, img.file.length(), decoderFor(distro) ?: { it })
            }
            val sticks = UsbSticks(this)
            val device = sticks.device(stickKey) ?: throw IOException("The USB drive was unplugged.")
            val diff = sticks.open(device).use { s ->
                s.disk.onNote = { Jobs.log(it) }
                logDrive(s)
                Jobs.log("Comparing the drive with $what")
                ImageWriter.compare(open, rawSize, decode, s.disk, stage, Jobs::log, cancel)
            }
            if (diff == null) {
                Jobs.finish(Outcome.OK, "Every byte of $what matches what's on the drive.", setOf(FLAG_CHECK))
                done("The drive matches $what")
            } else {
                Jobs.finish(
                    Outcome.ERROR,
                    "The drive doesn't match $what: they differ from %.2f GB in. Create the drive again. ".format(diff / 1e9) +
                        "(If $what has been updated since the drive was made, a difference is expected.)",
                    setOf(FLAG_CHECK),
                )
                done("The drive doesn't match")
            }
        } catch (e: CancelledException) {
            Jobs.finish(Outcome.CANCELLED, "Stopped. Nothing on the drive was changed.", setOf(FLAG_CHECK))
            done("Stopped")
        } catch (e: Exception) {
            Jobs.log("${e.javaClass.simpleName}: ${e.message}")
            Jobs.finish(Outcome.ERROR, e.message ?: e.javaClass.simpleName, setOf(FLAG_CHECK))
            done("The check didn't finish")
        } finally {
            if (wake.isHeld) wake.release()
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    companion object {
        const val TEST_ID = "drive-test"
        const val CHECK_ID = "drive-check"
        const val EXTRA_CHECK_DISTRO = "checkDistro"
        const val FLAG_TEST = "drive-test"
        const val FLAG_TEST_BAD = "drive-test-bad"
        const val FLAG_CHECK = "drive-check"

        /** How a catalog system's image is unpacked while writing; null for an ISO written as it is. */
        fun decoderFor(distro: Distro): ((java.io.InputStream) -> java.io.InputStream)? = when (distro.format) {
            "raw-bz2" -> ImageKind.decoder(ImageKind.BZIP2)
            "raw-gz" -> ImageKind.decoder(ImageKind.GZIP)
            else -> null
        }

        /** Labs: test a drive's speed and capacity (erases it). */
        fun startTest(context: Context, stickKey: String, stickLabel: String) {
            Jobs.begin("Drive test", stickLabel, local = true)
            ContextCompat.startForegroundService(
                context,
                Intent(context, ForgeService::class.java).putExtra(EXTRA_DISTRO, TEST_ID).putExtra(EXTRA_STICK, stickKey),
            )
        }

        /** Labs: compare a drive with a catalog system's image or a picked file. */
        fun startCheck(context: Context, name: String, distroId: String?, uri: Uri?, stickKey: String, stickLabel: String) {
            Jobs.begin("Check against $name", stickLabel, local = uri != null)
            val i = Intent(context, ForgeService::class.java).putExtra(EXTRA_DISTRO, CHECK_ID).putExtra(EXTRA_STICK, stickKey)
            if (distroId != null) i.putExtra(EXTRA_CHECK_DISTRO, distroId)
            if (uri != null) i.putExtra(EXTRA_URI, uri.toString()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ContextCompat.startForegroundService(context, i)
        }

        const val BIOS_ID = "bios-drive"
        const val FORMAT_NAME = "Format drive"
        const val FLAG_BIOS = "bios"
        /** The formatted drive was let go of cleanly, so it can be unplugged. */
        const val FLAG_RELEASED = "released"
        const val EXTRA_NAME = "name"
        const val EXTRA_BYTES = "bytes"
        const val EXTRA_FORMAT = "format"

        /**
         * Format as [format] (erases the drive), then copy [uri] onto it unless it's null. [name] is what a
         * single file is called there, [driveBytes] the size of the drive that was confirmed (null:
         * unknown, so the job refuses).
         */
        internal fun startBios(
            context: Context, format: DriveFormat, uri: Uri?, name: String, stickKey: String, stickLabel: String, driveBytes: Long?,
        ) {
            Jobs.begin(FORMAT_NAME, stickLabel, local = true)
            val i = Intent(context, ForgeService::class.java)
                .putExtra(EXTRA_DISTRO, BIOS_ID)
                .putExtra(EXTRA_FORMAT, format.name)
                .putExtra(EXTRA_STICK, stickKey)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_BYTES, driveBytes ?: -1L)
            if (uri != null) i.putExtra(EXTRA_URI, uri.toString()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ContextCompat.startForegroundService(context, i)
        }

        const val EXTRA_DISTRO = "distro"
        const val EXTRA_STICK = "stick"
        const val EXTRA_URI = "uri"
        const val CUSTOM_ID = "custom-file"
        const val FORMAT_ID = "format-drive"
        const val VENTOY_ID = "ventoy"
        const val IMPORT_ID = "ventoy-import"
        const val EXTRA_SECURE_BOOT = "secureBoot"
        const val EXTRA_URIS = "uris"
        const val FLAG_SB_ON = "secureboot-on"
        const val FLAG_SB_OFF = "secureboot-off"
        const val FLAG_IMPORT = "import"

        /** Add images to a Ventoy drive. Local job: no download steps. */
        fun startImport(context: Context, uris: List<Uri>, stickKey: String, stickLabel: String) {
            Jobs.begin(if (uris.size == 1) "1 image" else "${uris.size} images", stickLabel, local = true)
            val i = Intent(context, ForgeService::class.java)
                .putExtra(EXTRA_DISTRO, IMPORT_ID)
                .putExtra(EXTRA_STICK, stickKey)
                .putStringArrayListExtra(EXTRA_URIS, ArrayList(uris.map { it.toString() }))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ContextCompat.startForegroundService(context, i)
        }

        /** Format drive or Ventoy. Ventoy downloads its latest release first; formatting is local. */
        fun startTool(context: Context, tool: String, name: String, stickKey: String, stickLabel: String, secureBoot: Boolean = true) {
            Jobs.begin(name, stickLabel, local = tool == FORMAT_ID)
            val i = Intent(context, ForgeService::class.java)
                .putExtra(EXTRA_DISTRO, tool)
                .putExtra(EXTRA_STICK, stickKey)
                .putExtra(EXTRA_SECURE_BOOT, secureBoot)
            ContextCompat.startForegroundService(context, i)
        }

        /**
         * Every file is pickable. Phones label ISOs and images inconsistently (and greyed-out
         * files can't be tapped), so the file's own bytes decide what it is, not its type.
         */
        val PICK_TYPES = arrayOf("*/*")

        /** Reads the start of a picked file to see what kind of image it is. */
        fun sniffFile(context: Context, uri: Uri): ImageKind {
            val head = ByteArray(ImageKind.SNIFF_BYTES)
            var n = 0
            context.contentResolver.openInputStream(uri)?.use { input ->
                while (n < head.size) {
                    val r = input.read(head, n, head.size - n)
                    if (r < 0) break
                    n += r
                }
            } ?: throw IOException("Couldn't open the file")
            return ImageKind.sniff(head.copyOf(n))
        }

        /** (display name, size in bytes) of a picked file. */
        fun describeFile(context: Context, uri: Uri): Pair<String, Long> {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            var size = -1L
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
            return name to size
        }

        fun startFile(context: Context, uri: Uri, name: String, stickKey: String, stickLabel: String) {
            Jobs.begin(name, stickLabel, local = true)
            val i = Intent(context, ForgeService::class.java)
                .putExtra(EXTRA_DISTRO, CUSTOM_ID)
                .putExtra(EXTRA_STICK, stickKey)
                .putExtra(EXTRA_URI, uri.toString())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ContextCompat.startForegroundService(context, i)
        }
        private const val CHANNEL = "forge"
        private const val NOTIFY_ID = 1

        fun start(context: Context, distro: Distro, stickKey: String, stickLabel: String) {
            Jobs.begin(distro.name, stickLabel)
            val i = Intent(context, ForgeService::class.java)
                .putExtra(EXTRA_DISTRO, distro.id)
                .putExtra(EXTRA_STICK, stickKey)
            ContextCompat.startForegroundService(context, i)
        }

        /** The regular systems, then any experimental ones (hidden until unlocked; see [Labs]). */
        fun catalog(context: Context): List<Distro> {
            val lists = CatalogStore.lists(context)
            return lists.main + Labs.mark(lists.labs, lists.main.map { it.id }.toSet())
        }

        fun bootMenu(context: Context): List<String> = CatalogStore.lists(context).bootMenu

        fun isoDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "iso")
    }
}

/** The Format drive job with a format or file of its own, apart from Android so it can be tested with a file as the drive. */
internal object BiosJob {
    /** [released]: the drive was closed cleanly after writing, so it's safe to unplug. */
    class Done(val names: List<String>, val released: Boolean)

    /** What the confirm screen shows about the picked file. */
    class Look(val zip: Boolean, val names: List<String>)

    /**
     * The picked file as the writer wants it; no sources when [open] is null (no file). A zip (known by
     * its content) is first copied into [cache], read from there and deleted when [block] ends, however
     * it ends.
     */
    private fun <T> withSources(
        open: (() -> InputStream)?,
        name: String,
        size: Long,
        cache: File,
        cancel: () -> Boolean,
        block: (Fat32.Sources, Boolean) -> T,
    ): T {
        if (open == null) return block(Fat32.Sources(emptyList(), emptyList()), false)
        val head = ByteArray(4)
        open().use { input ->
            var n = 0
            while (n < head.size) {
                val r = input.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
        }
        if (!head.contentEquals(byteArrayOf(0x50, 0x4B, 3, 4))) {
            if (size < 0) throw IOException("Couldn't read the size of $name. Copy it to the phone's storage and try again.")
            return block(Fat32.Sources(listOf(name to size), listOf(open)), false)
        }
        val copy = File.createTempFile("bios", ".zip", cache)
        try {
            open().use { input ->
                copy.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel()) throw CancelledException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            return block(Fat32.sourcesFor(copy), true)
        } finally {
            copy.delete()
        }
    }

    /** The names that will be on the drive, and what writes it. Refusals come from here, before any write. */
    private class Planned(val names: List<String>, val write: (BlockDevice, StageFn, LogFn, () -> Boolean, Boolean) -> Unit)

    private fun plan(format: DriveFormat, s: Fat32.Sources, driveBytes: Long, sector: Int): Planned = when (format) {
        DriveFormat.EXFAT -> ExFatFiles.plan(driveBytes, sector, s.files).let { kept ->
            Planned(kept.map { it.name }) { dev, stage, log, cancel, verify ->
                ExFatFiles.write(dev, kept, s.openers, stage, log, cancel, verify)
            }
        }
        DriveFormat.FAT32 -> Fat32.plan(driveBytes, sector, s.files, Random.nextInt(), Random.nextInt(), LocalDateTime.now()).let { p ->
            Planned(p.files.map { it.name }) { dev, stage, log, cancel, verify ->
                Fat32.write(dev, p, s.openers, stage, log, cancel, verify)
            }
        }
        // NTFS and ext4 would only leave a name of their own out, after the erase: refused instead.
        DriveFormat.NTFS -> s.files.forEach { Ntfs.refuseName(it.first) }.let {
            Ntfs.plan(driveBytes, sector, s.files, SecureRandom().nextLong(), Instant.now())
        }.let { p ->
            Planned(p.files.map { it.name }) { dev, stage, log, cancel, verify ->
                Ntfs.write(dev, p, s.openers, stage, log, cancel, verify)
            }
        }
        DriveFormat.EXT4 -> s.files.forEach { (raw, _) ->
            val name = Fat32.clean(raw)
            require(!name.equals("lost+found", ignoreCase = true)) { "ext4 keeps the name $name for itself. Give the file another name." }
        }.let {
            Ext4.plan(driveBytes, sector, s.files, UUID.randomUUID(), Instant.now())
        }.let { p ->
            Planned(p.files.map { it.name }) { dev, stage, log, cancel, verify ->
                Ext4.write(dev, p, s.openers, stage, log, cancel, verify)
            }
        }
    }

    /** Before asking to erase: what would go on the drive. A file that can't be used or doesn't fit is refused. */
    fun look(
        open: () -> InputStream,
        name: String,
        size: Long,
        cache: File,
        driveBytes: Long?,
        format: DriveFormat = DriveFormat.FAT32,
    ): Look = withSources(open, name, size, cache, { false }) { s, zip ->
        // The drive's sector size isn't known here; the job plans again with the real one.
        Look(zip, driveBytes?.let { d -> plan(format, s, d, 512).names } ?: s.files.map { it.first })
    }

    /** Why [format] can't be made on a drive of this size at all, file or no file; null when it can, or the size is unknown. */
    fun refusal(format: DriveFormat, driveBytes: Long?): String? = driveBytes?.let { bytes ->
        try {
            plan(format, Fat32.Sources(emptyList(), emptyList()), bytes, 512)
            null
        } catch (e: Exception) {
            e.message ?: "This drive can't be set up."
        }
    }

    /** What a job that stopped or failed left behind. */
    fun driveState(erased: Boolean): String =
        if (erased) "The drive is unfinished, so make it again before using it." else "The drive wasn't changed."

    /** An error's message, then what it left behind. */
    fun failure(message: String, erased: Boolean): String = "${message.trimEnd('.')}. ${driveState(erased)}"

    /** The first six names, so a zip with many files doesn't fill the screen. */
    fun shortNames(names: List<String>): String =
        names.take(6).joinToString(", ") + if (names.size > 6) " and ${names.size - 6} more" else ""

    /**
     * Makes the drive, empty when [open] is null. [withDrive] opens it, runs what it's given and lets
     * the drive go again.
     */
    fun run(
        open: (() -> InputStream)?,
        name: String,
        size: Long,
        cache: File,
        /** The size of the drive the confirm screen showed; -1 when it wasn't known. */
        expectedBytes: Long,
        withDrive: ((BlockDevice) -> Unit) -> Unit,
        stage: StageFn,
        log: LogFn,
        cancel: () -> Boolean,
        verify: Boolean,
        /** Called as the drive is about to change. */
        onErase: () -> Unit = {},
        format: DriveFormat = DriveFormat.FAT32,
    ): Done = withSources(open, name, size, cache, cancel) { s, _ ->
        var names: List<String>? = null
        var released = true
        try {
            withDrive { dev ->
                // The drive is found again by its USB port, so it may have been swapped since the confirm screen.
                if (dev.sizeBytes != expectedBytes) {
                    throw IOException("This isn't the drive you confirmed. Check the drive and start again.")
                }
                val p = plan(format, s, dev.sizeBytes, dev.blockSize)
                val watched = object : BlockDevice by dev {
                    override fun write(lba: Long, blocks: Int, buf: ByteArray, offset: Int) {
                        onErase()
                        dev.write(lba, blocks, buf, offset)
                    }
                }
                p.write(watched, stage, log, cancel, verify)
                names = p.names
            }
        } catch (e: Exception) {
            if (names == null) throw e
            log("The drive wasn't let go of cleanly: ${e.message}")
            released = false
        }
        Done(checkNotNull(names), released)
    }
}

/** InputStream.readNBytes needs Android 13; this works everywhere. */
/** Version name without generating BuildConfig. */
object BuildConfigCompat {
    fun versionName(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}
