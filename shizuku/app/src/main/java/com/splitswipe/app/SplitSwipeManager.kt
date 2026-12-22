package com.splitswipe.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.Log
import rikka.shizuku.Shizuku
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class AppStatus {
    CHECKING,
    NO_SHIZUKU,
    NO_PERMISSION,
    STOPPED,
    RUNNING,
    WORKING
}

data class SplitSwipeState(
    val status: AppStatus = AppStatus.CHECKING,
    val pid: Int = -1,
    val autoStart: Boolean = false,
    val splitPercent: Int = SplitSwipeManager.DEFAULT_SPLIT_PERCENT,
    val lastError: String? = null
)

object SplitSwipeManager {

    const val DEFAULT_SPLIT_PERCENT = 70
    const val MIN_SPLIT_PERCENT = 10
    const val MAX_SPLIT_PERCENT = 95

    private const val TAG = "SplitSwipeManager"
    private const val PREFS_NAME = "splitswipe_prefs"
    private const val KEY_AUTO_START = "auto_start"
    private const val KEY_MANUALLY_STOPPED = "manually_stopped"
    private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
    private const val KEY_SPLIT_PERCENT = "split_percent"
    private const val REQUEST_CODE_PERMISSION = 1001
    private const val SERVICE_CONNECT_TIMEOUT_SEC = 6L
    private const val IDLE_UNBIND_DELAY_MS = 8_000L
    private const val PERIODIC_RECOVERY_MS = 30_000L
    private const val PERIODIC_HEALTH_MS = 5 * 60_000L
    private const val WATCHDOG_JOB_PERIOD_MS = 15 * 60_000L

    private val SPLIT_LINE_REGEX = Regex("^SPLIT=[0-9.]+", RegexOption.MULTILINE)
    private val BOOT_RETRY_DELAYS_MS = longArrayOf(10_000L, 25_000L, 45_000L)

    private lateinit var appContext: Context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArraySet<(SplitSwipeState) -> Unit>()
    private val reloadGeneration = AtomicLong(0L)

    @Volatile
    private var initialized = false

    @Volatile
    private var currentState = SplitSwipeState()

    @Volatile
    private var userService: ISplitSwipeService? = null

    @Volatile
    private var pendingServiceFuture: CompletableFuture<ISplitSwipeService?>? = null

    @Volatile
    private var isServiceBound = false

    private val serviceLock = Any()

    private val idleUnbindRunnable = Runnable {
        if (listeners.isEmpty()) {
            executor.execute {
                if (listeners.isEmpty()) {
                    unbindUserServiceSync()
                }
            }
        }
    }

    private val periodicCheckRunnable = object : Runnable {
        override fun run() {
            if (!shouldAttemptAutoStart()) return

            if (isShizukuAlive() && hasShizukuPermission()) {
                refreshStatus(allowAutoStart = true) {
                    schedulePeriodicCheck()
                }
            } else {
                schedulePeriodicCheck()
            }
        }
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, SplitSwipeUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("splitswipe_service")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val iface = if (service != null && service.pingBinder()) {
                ISplitSwipeService.Stub.asInterface(service)
            } else {
                null
            }
            synchronized(serviceLock) {
                userService = iface
                isServiceBound = iface != null
                pendingServiceFuture?.complete(iface)
                pendingServiceFuture = null
            }
            Log.i(TAG, "UserService connected: ${iface != null}")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(serviceLock) {
                userService = null
                isServiceBound = false
                pendingServiceFuture?.complete(null)
                pendingServiceFuture = null
            }
            Log.i(TAG, "UserService disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        Log.i(TAG, "Shizuku binder received")
        handleBinderAvailable()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.w(TAG, "Shizuku binder dead")
        synchronized(serviceLock) {
            userService = null
            isServiceBound = false
            pendingServiceFuture?.complete(null)
            pendingServiceFuture = null
        }
        updateState(
            currentState.copy(
                status = AppStatus.NO_SHIZUKU,
                pid = -1,
                lastError = null
            )
        )
        schedulePeriodicCheck()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_PERMISSION) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                Log.i(TAG, "Shizuku permission result: granted=$granted")
                if (granted) {
                    refreshStatus(allowAutoStart = true)
                } else {
                    updateState(
                        currentState.copy(
                            status = AppStatus.NO_PERMISSION,
                            pid = -1,
                            lastError = null
                        )
                    )
                }
            }
        }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            initialized = true

            syncBootCount()
            currentState = currentState.copy(
                autoStart = isAutoStartEnabled(),
                splitPercent = getSplitPercent()
            )

            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)

            syncWatchdogJob()
            schedulePeriodicCheck()
            refreshStatus(allowAutoStart = true)
        }
    }

    fun addListener(listener: (SplitSwipeState) -> Unit) {
        cancelIdleUnbind()
        listeners.add(listener)
        mainHandler.post { listener(currentState) }
    }

    fun removeListener(listener: (SplitSwipeState) -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            scheduleIdleUnbind()
        }
    }

    fun getState(): SplitSwipeState = currentState

    fun isAutoStartEnabled(): Boolean =
        prefs().getBoolean(KEY_AUTO_START, false)

    fun shouldAttemptAutoStart(): Boolean =
        isAutoStartEnabled() && !isManuallyStopped()

    fun setAutoStartEnabled(enabled: Boolean) {
        prefs().edit().putBoolean(KEY_AUTO_START, enabled).apply()
        if (enabled) {
            prefs().edit().putBoolean(KEY_MANUALLY_STOPPED, false).apply()
        }
        updateState(currentState.copy(autoStart = enabled))
        syncWatchdogJob()
        schedulePeriodicCheck()
        if (enabled) {
            refreshStatus(allowAutoStart = true)
        }
    }

    fun getSplitPercent(): Int =
        prefs().getInt(KEY_SPLIT_PERCENT, DEFAULT_SPLIT_PERCENT)
            .coerceIn(MIN_SPLIT_PERCENT, MAX_SPLIT_PERCENT)

    fun setSplitPercent(percent: Int, onDone: ((SplitSwipeState) -> Unit)? = null) {
        val clamped = percent.coerceIn(MIN_SPLIT_PERCENT, MAX_SPLIT_PERCENT)
        val previous = getSplitPercent()
        prefs().edit().putInt(KEY_SPLIT_PERCENT, clamped).apply()
        updateState(currentState.copy(splitPercent = clamped))

        if (clamped == previous) {
            onDone?.let { cb -> mainHandler.post { cb(currentState) } }
            return
        }

        val myGen = reloadGeneration.incrementAndGet()
        cancelIdleUnbind()
        executor.execute {
            try {
                if (myGen != reloadGeneration.get()) return@execute

                val state = queryCurrentStateSync()
                if (state.status != AppStatus.RUNNING) {
                    updateState(state)
                    onDone?.let { cb -> mainHandler.post { cb(state) } }
                    return@execute
                }

                updateState(state.copy(status = AppStatus.WORKING, lastError = null))
                val service = getOrBindServiceSync()
                if (service == null) {
                    val errState = queryCurrentStateSync()
                    updateState(errState)
                    onDone?.let { cb -> mainHandler.post { cb(errState) } }
                    return@execute
                }

                val next = runCatching {
                    service.stopScript()
                    val installed = service.installScript(readAssetScript())
                    val started = if (installed) service.startScript() else false
                    val pid = service.getPid()
                    if (started && pid > 0) {
                        currentState.copy(status = AppStatus.RUNNING, pid = pid, lastError = null)
                    } else {
                        currentState.copy(
                            status = AppStatus.STOPPED,
                            pid = -1,
                            lastError = appContext.getString(R.string.error_start_script)
                        )
                    }
                }.getOrElse { e ->
                    Log.e(TAG, "Reload after split change failed", e)
                    invalidateService()
                    queryCurrentStateSync()
                }

                updateState(next)
                onDone?.let { cb -> mainHandler.post { cb(next) } }
            } finally {
                scheduleIdleUnbindIfNoListeners()
            }
        }
    }

    fun requestShizukuPermission(): Boolean {
        if (!isShizukuAlive()) {
            refreshStatus(allowAutoStart = false)
            return false
        }
        if (hasShizukuPermission()) {
            refreshStatus(allowAutoStart = true)
            return true
        }
        if (Shizuku.isPreV11()) {
            updateState(
                currentState.copy(
                    status = AppStatus.NO_SHIZUKU,
                    lastError = appContext.getString(R.string.error_shizuku_old)
                )
            )
            return false
        }
        Shizuku.requestPermission(REQUEST_CODE_PERMISSION)
        return true
    }

    fun refreshStatus(
        allowAutoStart: Boolean = false,
        onDone: ((SplitSwipeState) -> Unit)? = null
    ) {
        cancelIdleUnbind()
        executor.execute {
            try {
                syncBootCount()
                var state = queryCurrentStateSync()
                if (allowAutoStart && state.status == AppStatus.STOPPED && shouldAttemptAutoStart()) {
                    Log.i(TAG, "Auto-starting splitswipe.sh during status check")
                    state = startScriptSyncIfNeeded()
                } else {
                    updateState(state)
                }
                schedulePeriodicCheck()
                onDone?.let { cb -> mainHandler.post { cb(state) } }
            } finally {
                scheduleIdleUnbindIfNoListeners()
            }
        }
    }

    fun runWatchdogCheck(onDone: () -> Unit) {
        executor.execute {
            try {
                syncBootCount()
                if (shouldAttemptAutoStart() && isShizukuAlive() && hasShizukuPermission()) {
                    val state = queryCurrentStateSync()
                    if (state.status == AppStatus.STOPPED && shouldAttemptAutoStart()) {
                        Log.i(TAG, "Watchdog auto-starting splitswipe.sh")
                        startScriptSyncIfNeeded()
                    } else {
                        updateState(state)
                    }
                }
                schedulePeriodicCheck()
            } finally {
                scheduleIdleUnbindIfNoListeners()
                mainHandler.post { onDone() }
            }
        }
    }

    fun startScript(manualAction: Boolean = true, onDone: ((SplitSwipeState) -> Unit)? = null) {
        cancelIdleUnbind()
        executor.execute {
            try {
                if (manualAction) {
                    prefs().edit().putBoolean(KEY_MANUALLY_STOPPED, false).apply()
                }
                val preCheck = checkShizukuReadySync()
                if (preCheck != null) {
                    updateState(preCheck)
                    schedulePeriodicCheck()
                    onDone?.let { cb -> mainHandler.post { cb(preCheck) } }
                    return@execute
                }

                updateState(currentState.copy(status = AppStatus.WORKING, lastError = null))

                val service = getOrBindServiceSync()
                if (service == null) {
                    val errState = currentState.copy(
                        status = if (isShizukuAlive()) AppStatus.STOPPED else AppStatus.NO_SHIZUKU,
                        pid = -1,
                        lastError = appContext.getString(R.string.error_service_bind)
                    )
                    updateState(errState)
                    schedulePeriodicCheck()
                    onDone?.let { cb -> mainHandler.post { cb(errState) } }
                    return@execute
                }

                val resultState = runCatching {
                    val scriptText = readAssetScript()
                    val installed = service.installScript(scriptText)
                    if (!installed) {
                        return@runCatching currentState.copy(
                            status = AppStatus.STOPPED,
                            pid = -1,
                            lastError = appContext.getString(R.string.error_install_script)
                        )
                    }
                    val started = service.startScript()
                    val pid = service.getPid()
                    if (started && pid > 0) {
                        currentState.copy(status = AppStatus.RUNNING, pid = pid, lastError = null)
                    } else {
                        currentState.copy(
                            status = AppStatus.STOPPED,
                            pid = -1,
                            lastError = appContext.getString(R.string.error_start_script)
                        )
                    }
                }.getOrElse { e ->
                    Log.e(TAG, "startScript error", e)
                    invalidateService()
                    currentState.copy(
                        status = if (isShizukuAlive()) AppStatus.STOPPED else AppStatus.NO_SHIZUKU,
                        pid = -1,
                        lastError = e.localizedMessage
                    )
                }

                updateState(resultState)
                schedulePeriodicCheck()
                onDone?.let { cb -> mainHandler.post { cb(resultState) } }
            } finally {
                scheduleIdleUnbindIfNoListeners()
            }
        }
    }

    fun stopScript(onDone: ((SplitSwipeState) -> Unit)? = null) {
        cancelIdleUnbind()
        executor.execute {
            try {
                prefs().edit().putBoolean(KEY_MANUALLY_STOPPED, true).apply()
                cancelPeriodicCheck()

                val preCheck = checkShizukuReadySync()
                if (preCheck != null) {
                    updateState(preCheck)
                    onDone?.let { cb -> mainHandler.post { cb(preCheck) } }
                    return@execute
                }

                updateState(currentState.copy(status = AppStatus.WORKING, lastError = null))

                val service = getOrBindServiceSync()
                if (service == null) {
                    val errState = currentState.copy(
                        status = if (isShizukuAlive()) AppStatus.STOPPED else AppStatus.NO_SHIZUKU,
                        pid = -1,
                        lastError = appContext.getString(R.string.error_service_bind)
                    )
                    updateState(errState)
                    onDone?.let { cb -> mainHandler.post { cb(errState) } }
                    return@execute
                }

                val resultState = runCatching {
                    val stopped = service.stopScript()
                    val pid = service.getPid()
                    if (stopped && pid <= 0) {
                        currentState.copy(status = AppStatus.STOPPED, pid = -1, lastError = null)
                    } else {
                        currentState.copy(
                            status = AppStatus.RUNNING,
                            pid = pid,
                            lastError = appContext.getString(R.string.error_stop_script)
                        )
                    }
                }.getOrElse { e ->
                    Log.e(TAG, "stopScript error", e)
                    invalidateService()
                    currentState.copy(
                        status = if (isShizukuAlive()) AppStatus.STOPPED else AppStatus.NO_SHIZUKU,
                        pid = -1,
                        lastError = e.localizedMessage
                    )
                }

                updateState(resultState)
                onDone?.let { cb -> mainHandler.post { cb(resultState) } }
            } finally {
                scheduleIdleUnbindIfNoListeners()
            }
        }
    }

    fun toggleFromTile(onDone: ((SplitSwipeState) -> Unit)? = null) {
        cancelIdleUnbind()
        executor.execute {
            try {
                val state = queryCurrentStateSync()
                when (state.status) {
                    AppStatus.RUNNING -> {
                        prefs().edit().putBoolean(KEY_MANUALLY_STOPPED, true).apply()
                        cancelPeriodicCheck()
                        updateState(state.copy(status = AppStatus.WORKING, lastError = null))
                        val service = getOrBindServiceSync()
                        val next = if (service != null) {
                            runCatching {
                                val stopped = service.stopScript()
                                val pid = service.getPid()
                                if (stopped && pid <= 0) {
                                    state.copy(status = AppStatus.STOPPED, pid = -1, lastError = null)
                                } else {
                                    state.copy(status = AppStatus.RUNNING, pid = pid, lastError = null)
                                }
                            }.getOrElse {
                                invalidateService()
                                queryCurrentStateSync()
                            }
                        } else {
                            queryCurrentStateSync()
                        }
                        updateState(next)
                        onDone?.let { cb -> mainHandler.post { cb(next) } }
                    }

                    AppStatus.STOPPED -> {
                        prefs().edit().putBoolean(KEY_MANUALLY_STOPPED, false).apply()
                        updateState(state.copy(status = AppStatus.WORKING, lastError = null))
                        val service = getOrBindServiceSync()
                        val next = if (service != null) {
                            runCatching {
                                service.installScript(readAssetScript())
                                val started = service.startScript()
                                val pid = service.getPid()
                                if (started && pid > 0) {
                                    state.copy(status = AppStatus.RUNNING, pid = pid, lastError = null)
                                } else {
                                    state.copy(status = AppStatus.STOPPED, pid = -1, lastError = null)
                                }
                            }.getOrElse {
                                invalidateService()
                                queryCurrentStateSync()
                            }
                        } else {
                            queryCurrentStateSync()
                        }
                        updateState(next)
                        schedulePeriodicCheck()
                        onDone?.let { cb -> mainHandler.post { cb(next) } }
                    }

                    else -> {
                        updateState(state)
                        onDone?.let { cb -> mainHandler.post { cb(state) } }
                    }
                }
            } finally {
                scheduleIdleUnbindIfNoListeners()
            }
        }
    }

    fun onBootCompleted(onComplete: (() -> Unit)? = null) {
        prefs().edit().putBoolean(KEY_MANUALLY_STOPPED, false).apply()
        syncBootCount(forceUpdate = true)
        syncWatchdogJob()

        if (!isAutoStartEnabled()) {
            onComplete?.invoke()
            return
        }

        executor.execute {
            var startedOrRunning = false
            try {
                // Keep BroadcastReceiver goAsync() well below Android's 10s ANR limit
                repeat(2) { attempt ->
                    if (isShizukuAlive() && hasShizukuPermission()) {
                        val state = queryCurrentStateSync()
                        if (state.status == AppStatus.STOPPED) {
                            startScriptSyncIfNeeded()
                        } else {
                            updateState(state)
                        }
                        startedOrRunning = currentState.status == AppStatus.RUNNING
                        return@repeat
                    }
                    if (attempt == 0) {
                        Thread.sleep(1500)
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                onComplete?.invoke()
                scheduleIdleUnbindIfNoListeners()
                schedulePeriodicCheck()
            }

            if (!startedOrRunning) {
                scheduleDelayedAutoStartRetries()
            }
        }
    }

    private fun scheduleDelayedAutoStartRetries() {
        for (delayMs in BOOT_RETRY_DELAYS_MS) {
            mainHandler.postDelayed({
                if (shouldAttemptAutoStart() && isShizukuAlive() && hasShizukuPermission()) {
                    refreshStatus(allowAutoStart = true)
                }
            }, delayMs)
        }
    }

    private fun handleBinderAvailable() {
        refreshStatus(allowAutoStart = true)
    }

    private fun startScriptSyncIfNeeded(): SplitSwipeState {
        val service = getOrBindServiceSync() ?: run {
            val fallback = queryCurrentStateSync()
            updateState(fallback)
            return fallback
        }
        val next = runCatching {
            if (service.isRunning()) {
                val pid = service.getPid()
                currentState.copy(status = AppStatus.RUNNING, pid = pid, lastError = null)
            } else {
                val installed = service.installScript(readAssetScript())
                val started = if (installed) service.startScript() else false
                val pid = service.getPid()
                if (started && pid > 0) {
                    currentState.copy(status = AppStatus.RUNNING, pid = pid, lastError = null)
                } else {
                    currentState.copy(status = AppStatus.STOPPED, pid = -1, lastError = null)
                }
            }
        }.getOrElse { e ->
            Log.e(TAG, "Auto-start failed", e)
            invalidateService()
            queryCurrentStateSync()
        }
        updateState(next)
        return next
    }

    private fun queryCurrentStateSync(): SplitSwipeState {
        val preCheck = checkShizukuReadySync()
        if (preCheck != null) return preCheck

        val service = getOrBindServiceSync()
        if (service == null) {
            return SplitSwipeState(
                status = if (isShizukuAlive()) AppStatus.STOPPED else AppStatus.NO_SHIZUKU,
                pid = -1,
                autoStart = isAutoStartEnabled(),
                splitPercent = getSplitPercent(),
                lastError = if (isShizukuAlive()) appContext.getString(R.string.error_service_bind) else null
            )
        }

        return runCatching {
            val pid = service.getPid()
            SplitSwipeState(
                status = if (pid > 0) AppStatus.RUNNING else AppStatus.STOPPED,
                pid = pid,
                autoStart = isAutoStartEnabled(),
                splitPercent = getSplitPercent(),
                lastError = null
            )
        }.getOrElse { e ->
            Log.e(TAG, "queryCurrentStateSync error", e)
            invalidateService()
            SplitSwipeState(
                status = if (isShizukuAlive()) AppStatus.STOPPED else AppStatus.NO_SHIZUKU,
                pid = -1,
                autoStart = isAutoStartEnabled(),
                splitPercent = getSplitPercent(),
                lastError = e.localizedMessage
            )
        }
    }

    private fun checkShizukuReadySync(): SplitSwipeState? {
        val autoStart = isAutoStartEnabled()
        val splitPercent = getSplitPercent()
        if (!isShizukuAlive()) {
            return SplitSwipeState(
                status = AppStatus.NO_SHIZUKU,
                pid = -1,
                autoStart = autoStart,
                splitPercent = splitPercent,
                lastError = null
            )
        }
        if (Shizuku.isPreV11()) {
            return SplitSwipeState(
                status = AppStatus.NO_SHIZUKU,
                pid = -1,
                autoStart = autoStart,
                splitPercent = splitPercent,
                lastError = appContext.getString(R.string.error_shizuku_old)
            )
        }
        if (!hasShizukuPermission()) {
            return SplitSwipeState(
                status = AppStatus.NO_PERMISSION,
                pid = -1,
                autoStart = autoStart,
                splitPercent = splitPercent,
                lastError = null
            )
        }
        return null
    }

    private fun getOrBindServiceSync(): ISplitSwipeService? {
        synchronized(serviceLock) {
            val existing = userService
            if (existing != null && existing.asBinder().pingBinder()) {
                return existing
            }
            userService = null
            isServiceBound = false
        }

        if (!isShizukuAlive() || !hasShizukuPermission()) return null

        val future = synchronized(serviceLock) {
            val existingFuture = pendingServiceFuture
            if (existingFuture != null && !existingFuture.isDone) {
                existingFuture
            } else {
                CompletableFuture<ISplitSwipeService?>().also {
                    pendingServiceFuture = it
                    try {
                        Shizuku.bindUserService(userServiceArgs, serviceConnection)
                    } catch (e: Throwable) {
                        Log.e(TAG, "bindUserService failed", e)
                        pendingServiceFuture = null
                        it.complete(null)
                    }
                }
            }
        }

        return runCatching {
            future.get(SERVICE_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        }.onFailure {
            Log.w(TAG, "Timed out waiting for UserService", it)
            synchronized(serviceLock) {
                if (pendingServiceFuture === future) {
                    pendingServiceFuture = null
                }
            }
        }.getOrNull()
    }

    private fun unbindUserServiceSync() {
        val shouldUnbind = synchronized(serviceLock) {
            val bound = isServiceBound || userService != null
            userService = null
            isServiceBound = false
            pendingServiceFuture?.complete(null)
            pendingServiceFuture = null
            bound
        }
        if (shouldUnbind && isShizukuAlive()) {
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
                Log.i(TAG, "Idle UserService unbound to free memory")
            }.onFailure {
                Log.w(TAG, "unbindUserService failed", it)
            }
        }
    }

    private fun syncWatchdogJob() {
        val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        if (isAutoStartEnabled()) {
            if (scheduler.getPendingJob(SplitSwipeWatchdogJobService.JOB_ID) == null) {
                val job = JobInfo.Builder(
                    SplitSwipeWatchdogJobService.JOB_ID,
                    ComponentName(appContext, SplitSwipeWatchdogJobService::class.java)
                )
                    .setPeriodic(WATCHDOG_JOB_PERIOD_MS)
                    .setPersisted(true)
                    .build()
                scheduler.schedule(job)
                Log.i(TAG, "Scheduled periodic watchdog job (15 min)")
            }
        } else {
            scheduler.cancel(SplitSwipeWatchdogJobService.JOB_ID)
            Log.i(TAG, "Cancelled periodic watchdog job")
        }
    }

    private fun schedulePeriodicCheck() {
        mainHandler.removeCallbacks(periodicCheckRunnable)
        if (!shouldAttemptAutoStart()) return

        val delayMs = if (currentState.status == AppStatus.RUNNING) {
            PERIODIC_HEALTH_MS
        } else {
            PERIODIC_RECOVERY_MS
        }
        mainHandler.postDelayed(periodicCheckRunnable, delayMs)
    }

    private fun cancelPeriodicCheck() {
        mainHandler.removeCallbacks(periodicCheckRunnable)
    }

    private fun scheduleIdleUnbind() {
        mainHandler.removeCallbacks(idleUnbindRunnable)
        mainHandler.postDelayed(idleUnbindRunnable, IDLE_UNBIND_DELAY_MS)
    }

    private fun scheduleIdleUnbindIfNoListeners() {
        if (listeners.isEmpty()) {
            scheduleIdleUnbind()
        }
    }

    private fun cancelIdleUnbind() {
        mainHandler.removeCallbacks(idleUnbindRunnable)
    }

    private fun invalidateService() {
        synchronized(serviceLock) {
            userService = null
            isServiceBound = false
        }
    }

    private fun readAssetScript(): String {
        val raw = appContext.assets.open("splitswipe.sh").use { input ->
            input.readBytes().toString(StandardCharsets.UTF_8)
        }
        val splitValue = String.format(Locale.US, "SPLIT=%.2f", getSplitPercent() / 100.0)
        return SPLIT_LINE_REGEX.replaceFirst(raw, splitValue)
    }

    private fun isShizukuAlive(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    private fun hasShizukuPermission(): Boolean =
        runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun isManuallyStopped(): Boolean =
        prefs().getBoolean(KEY_MANUALLY_STOPPED, false)

    private fun syncBootCount(forceUpdate: Boolean = false) {
        val currentBoot = runCatching {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        if (currentBoot < 0) return

        val savedBoot = prefs().getInt(KEY_LAST_BOOT_COUNT, -1)
        if (forceUpdate || savedBoot != currentBoot) {
            prefs().edit()
                .putInt(KEY_LAST_BOOT_COUNT, currentBoot)
                .putBoolean(KEY_MANUALLY_STOPPED, false)
                .apply()
        }
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun updateState(newState: SplitSwipeState) {
        val previousStatus = currentState.status
        val updated = newState.copy(
            autoStart = isAutoStartEnabled(),
            splitPercent = getSplitPercent()
        )
        currentState = updated
        val shouldPingTile = previousStatus != updated.status &&
            updated.status != AppStatus.CHECKING &&
            updated.status != AppStatus.WORKING

        mainHandler.post {
            listeners.forEach { it(updated) }
            if (shouldPingTile) {
                requestTileUpdate()
            }
        }
    }

    private fun requestTileUpdate() {
        runCatching {
            TileService.requestListeningState(
                appContext,
                ComponentName(appContext, SplitSwipeTileService::class.java)
            )
        }
    }
}
