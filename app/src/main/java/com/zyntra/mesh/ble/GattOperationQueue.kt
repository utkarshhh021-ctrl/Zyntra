package com.zyntra.mesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serializes all BluetoothGatt operations to eliminate GATT_ERROR (133) race crashes.
 * Features:
 * - Strict FIFO mutex serialization
 * - Automatic retry for GATT_ERROR (133) and GATT_CONN_TIMEOUT (8) with 200ms -> 500ms -> 1200ms backoff
 * - requestMtu(512) with graceful fallback to 23-byte ATT MTU
 * - Strict onCharacteristicWrite pacing for > 4 KB Opus audio and WebP image chunk streams
 */
class GattOperationQueue(private val scope: CoroutineScope) {

    companion object {
        const val GATT_ERROR_133 = 133
        const val GATT_CONN_TIMEOUT_8 = 8
        const val PREFERRED_MTU = 512
        const val FALLBACK_MTU = 23
        private val RETRY_BACKOFF_MS = longArrayOf(200L, 500L, 1200L)
        private const val OP_TIMEOUT_MS = 4_000L
    }

    private val mutex = Mutex()

    @Volatile
    private var pendingMtu: CompletableDeferred<Int>? = null

    @Volatile
    private var pendingServices: CompletableDeferred<Int>? = null

    @Volatile
    private var pendingCharWrite: CompletableDeferred<Int>? = null

    @Volatile
    private var pendingDescWrite: CompletableDeferred<Int>? = null

    fun onMtuChanged(mtu: Int, status: Int) {
        pendingMtu?.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else FALLBACK_MTU)
        pendingMtu = null
    }

    fun onServicesDiscovered(status: Int) {
        pendingServices?.complete(status)
        pendingServices = null
    }

    fun onCharacteristicWrite(status: Int) {
        pendingCharWrite?.complete(status)
        pendingCharWrite = null
    }

    fun onDescriptorWrite(status: Int) {
        pendingDescWrite?.complete(status)
        pendingDescWrite = null
    }

    fun cancelAllPending(reasonStatus: Int = GATT_ERROR_133) {
        pendingMtu?.complete(FALLBACK_MTU)
        pendingServices?.complete(reasonStatus)
        pendingCharWrite?.complete(reasonStatus)
        pendingDescWrite?.complete(reasonStatus)
        pendingMtu = null
        pendingServices = null
        pendingCharWrite = null
        pendingDescWrite = null
    }

    @SuppressLint("MissingPermission")
    suspend fun requestMtuWithFallback(gatt: BluetoothGatt): Int = mutex.withLock {
        val deferred = CompletableDeferred<Int>()
        pendingMtu = deferred
        val initiated = runCatching { gatt.requestMtu(PREFERRED_MTU) }.getOrDefault(false)
        if (!initiated) {
            pendingMtu = null
            return FALLBACK_MTU
        }
        val negotiated = withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() } ?: FALLBACK_MTU
        negotiated.coerceIn(FALLBACK_MTU, PREFERRED_MTU)
    }

    @SuppressLint("MissingPermission")
    suspend fun discoverServicesWithRetry(gatt: BluetoothGatt): Boolean {
        for (attempt in 0..RETRY_BACKOFF_MS.size) {
            val status = mutex.withLock {
                val deferred = CompletableDeferred<Int>()
                pendingServices = deferred
                val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
                if (!started) {
                    pendingServices = null
                    GATT_ERROR_133
                } else {
                    withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() } ?: GATT_CONN_TIMEOUT_8
                }
            }
            if (status == BluetoothGatt.GATT_SUCCESS) return true
            if (!isRetryable(status) || attempt >= RETRY_BACKOFF_MS.size) return false
            delay(RETRY_BACKOFF_MS[attempt])
        }
        return false
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    suspend fun writeDescriptorWithRetry(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray
    ): Boolean {
        for (attempt in 0..RETRY_BACKOFF_MS.size) {
            val status = mutex.withLock {
                val deferred = CompletableDeferred<Int>()
                pendingDescWrite = deferred
                val ok = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
                    } else {
                        descriptor.value = value
                        gatt.writeDescriptor(descriptor)
                    }
                }.getOrDefault(false)
                if (!ok) {
                    pendingDescWrite = null
                    GATT_ERROR_133
                } else {
                    withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() } ?: GATT_CONN_TIMEOUT_8
                }
            }
            if (status == BluetoothGatt.GATT_SUCCESS) return true
            if (!isRetryable(status) || attempt >= RETRY_BACKOFF_MS.size) return false
            delay(RETRY_BACKOFF_MS[attempt])
        }
        return false
    }

    /**
     * Strictly paces GATT writes by waiting for onCharacteristicWrite before releasing the mutex.
     * Automatically retries GATT 133 and GATT 8 with 200ms -> 500ms -> 1200ms exponential backoff.
     */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    suspend fun writeCharacteristicPaced(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        writeType: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    ): Boolean {
        for (attempt in 0..RETRY_BACKOFF_MS.size) {
            val status = mutex.withLock {
                val deferred = CompletableDeferred<Int>()
                pendingCharWrite = deferred
                val ok = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(characteristic, payload, writeType) == BluetoothGatt.GATT_SUCCESS
                    } else {
                        characteristic.writeType = writeType
                        characteristic.value = payload
                        gatt.writeCharacteristic(characteristic)
                    }
                }.getOrDefault(false)
                if (!ok) {
                    pendingCharWrite = null
                    GATT_ERROR_133
                } else {
                    withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() } ?: GATT_CONN_TIMEOUT_8
                }
            }
            if (status == BluetoothGatt.GATT_SUCCESS) return true
            if (!isRetryable(status) || attempt >= RETRY_BACKOFF_MS.size) return false
            delay(RETRY_BACKOFF_MS[attempt])
        }
        return false
    }

    fun enqueueAsync(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    fun isRetryable(status: Int): Boolean {
        return status == GATT_ERROR_133 || status == GATT_CONN_TIMEOUT_8
    }

    fun backoffForAttempt(attempt: Int): Long {
        return RETRY_BACKOFF_MS.getOrElse(attempt) { RETRY_BACKOFF_MS.last() }
    }
}
