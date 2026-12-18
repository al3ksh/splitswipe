package com.splitswipe.app

import android.util.Log
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class SplitSwipeUserService : ISplitSwipeService.Stub() {

    override fun destroy() {
        Log.i(TAG, "destroy() called, exiting UserService")
        exitProcess(0)
    }

    override fun isRunning(): Boolean = getPid() > 0

    override fun getPid(): Int {
        val pidFile = File(PID_PATH)
        if (!pidFile.exists() || !pidFile.isFile) return -1
        val pid = runCatching { pidFile.readText(StandardCharsets.UTF_8).trim().toInt() }
            .getOrNull() ?: return -1
        if (pid <= 0) return -1

        val procDir = File("/proc/$pid")
        if (!procDir.exists()) return -1

        val cmdlineFile = File(procDir, "cmdline")
        val cmdline = runCatching {
            cmdlineFile.readBytes().toString(StandardCharsets.UTF_8).replace('\u0000', ' ')
        }.getOrNull()

        if (!cmdline.isNullOrBlank()) {
            return if (cmdline.contains("splitswipe.sh")) pid else -1
        }

        // Fallback if cmdline is unreadable for any reason
        val alive = runCatching {
            val proc = ProcessBuilder("kill", "-0", pid.toString())
                .redirectErrorStream(true)
                .start()
            proc.waitFor(2, TimeUnit.SECONDS) && proc.exitValue() == 0
        }.getOrDefault(false)
        return if (alive) pid else -1
    }

    override fun installScript(scriptContent: String): Boolean {
        return runCatching {
            val cmd = "cat > $SCRIPT_TMP_PATH && mv -f $SCRIPT_TMP_PATH $SCRIPT_PATH && chmod 755 $SCRIPT_PATH"
            val proc = ProcessBuilder("sh", "-c", cmd)
                .redirectError(File("/dev/null"))
                .redirectOutput(File("/dev/null"))
                .start()
            proc.outputStream.use { out ->
                out.write(scriptContent.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
            val finished = proc.waitFor(5, TimeUnit.SECONDS)
            finished && proc.exitValue() == 0 && File(SCRIPT_PATH).exists()
        }.onFailure {
            Log.e(TAG, "installScript failed", it)
        }.getOrDefault(false)
    }

    override fun startScript(): Boolean {
        if (isRunning()) return true
        return runCatching {
            val devNull = File("/dev/null")
            val cmd = "setsid sh $SCRIPT_PATH >/dev/null 2>$ERR_PATH </dev/null &"
            val proc = ProcessBuilder("sh", "-c", cmd)
                .redirectInput(devNull)
                .redirectOutput(devNull)
                .redirectError(devNull)
                .start()
            proc.waitFor(5, TimeUnit.SECONDS)

            repeat(20) {
                if (isRunning()) return true
                Thread.sleep(100)
            }
            isRunning()
        }.onFailure {
            Log.e(TAG, "startScript failed", it)
        }.getOrDefault(false)
    }

    override fun stopScript(): Boolean {
        if (!isRunning()) return true
        return runCatching {
            val devNull = File("/dev/null")
            val proc = ProcessBuilder("sh", SCRIPT_PATH, "stop")
                .redirectInput(devNull)
                .redirectOutput(devNull)
                .redirectError(devNull)
                .start()
            proc.waitFor(5, TimeUnit.SECONDS)

            repeat(15) {
                if (!isRunning()) return true
                Thread.sleep(100)
            }
            !isRunning()
        }.onFailure {
            Log.e(TAG, "stopScript failed", it)
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "SplitSwipeUserService"
        private const val SCRIPT_PATH = "/data/local/tmp/splitswipe.sh"
        private const val SCRIPT_TMP_PATH = "/data/local/tmp/splitswipe.sh.tmp"
        private const val PID_PATH = "/data/local/tmp/splitswipe.pid"
        private const val ERR_PATH = "/data/local/tmp/splitswipe.err"
    }
}
