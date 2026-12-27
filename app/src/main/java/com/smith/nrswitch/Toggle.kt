package com.smith.nrswitch

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import rikka.shizuku.Shizuku

object Toggle {
    private const val NR = 1L shl 19

    // Names Android prints, in network type order: the position is the bit number.
    private val NAMES = listOf(
        "GPRS", "EDGE", "UMTS", "CDMA", "CDMA - EvDo rev. 0", "CDMA - EvDo rev. A", "CDMA - 1xRTT",
        "HSDPA", "HSUPA", "HSPA", "iDEN", "CDMA - EvDo rev. B", "LTE", "CDMA - eHRPD", "HSPA+",
        "GSM", "TD_SCDMA", "IWLAN", "LTE_CA", "NR",
    )

    fun installed(c: Context) =
        runCatching { c.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0) }.isSuccess

    fun running() = Build.VERSION.SDK_INT >= 31 && runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun ready() = running() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Shizuku connects a moment after a cold start. Call off the main thread. */
    fun await(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 31 && installed(c)) {
            repeat(15) { if (!running()) Thread.sleep(100) }
        }
        return ready()
    }

    private fun slot(): Int =
        if (Build.VERSION.SDK_INT >= 29) {
            SubscriptionManager.getSlotIndex(SubscriptionManager.getDefaultDataSubscriptionId())
        } else -1

    private fun run(action: String, slot: Int, vararg extra: String): String {
        val args = mutableListOf("cmd", "phone", "$action-allowed-network-types-for-users")
        if (slot >= 0) args += listOf("-s", slot.toString())
        args += extra
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        )
        method.isAccessible = true
        val p = method.invoke(null, args.toTypedArray(), null, null) as Process
        val out = p.inputStream.bufferedReader().readText().trim()
        val err = p.errorStream.bufferedReader().readText().trim()
        check(p.waitFor() == 0) { err.ifEmpty { out } }
        return out
    }

    /** Null if any part is unrecognised, so we never save a setting we cannot restore exactly. */
    private fun parse(text: String): Long? {
        if (text.matches(Regex("[01]{1,62}"))) return text.toLong(2)
        var mask = 0L
        for (name in text.split("|")) {
            val bit = NAMES.indexOf(name.trim())
            if (bit < 0) return null
            mask = mask or (1L shl bit)
        }
        return mask
    }

    private fun read(slot: Int) = checkNotNull(parse(run("get", slot))) { "Unrecognised network setting" }

    fun isNrOnly(): Boolean = read(slot()) == NR

    /** Flips the mode and returns true if the phone is now on NR only. */
    fun flip(c: Context): Boolean {
        val s = slot()
        val prefs = c.getSharedPreferences("mode", Context.MODE_PRIVATE)
        val now = read(s)
        val target = if (now == NR) {
            prefs.getLong("auto$s", -1L).also { check(it > 0) { "No saved Auto setting. Set it in Phone info once" } }
        } else {
            prefs.edit().putLong("auto$s", now).commit()
            NR
        }
        val result = run("set", s, java.lang.Long.toBinaryString(target))
        check("completed" in result) { result }
        return target == NR
    }
}
