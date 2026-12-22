package com.coding.assistant.permissions

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class GrantService : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
        GRANT -> {
            val process = ProcessBuilder(command(data.readString().orEmpty())).redirectErrorStream(true).start()
            if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
            reply?.writeNoException()
            true
        }
        DESTROY -> exitProcess(0)
        else -> super.onTransact(code, data, reply, flags)
    }

    companion object {
        const val GRANT = IBinder.FIRST_CALL_TRANSACTION
        private const val DESTROY = 16777115

        fun command(packageName: String): List<String> =
            listOf("appops", "set", packageName, "MANAGE_EXTERNAL_STORAGE", "allow")
    }
}
