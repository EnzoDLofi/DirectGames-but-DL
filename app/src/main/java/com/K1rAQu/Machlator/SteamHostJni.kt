package com.K1rAQu.Machlator

/** The JNI side of libmlr_steamhost.so, in a process of its own (stores/MacSteam.kt loads it). */
object SteamHostJni {
    @JvmStatic external fun run(libDir: String, home: String, caFile: String, account: String, token: String, steamId: Long,
                                appId: Int, statusPath: String, logPath: String): Int
    @JvmStatic external fun stop()
    @JvmStatic external fun setLog(logPath: String)
}
