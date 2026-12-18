package com.subaru.teyesobd.obd

interface ObdTransport {
    val displayName: String
    fun isConnected(): Boolean
    suspend fun connect(): Boolean
    suspend fun sendCommand(command: String, timeoutMs: Long = 1000L): String
    fun disconnect()
}
