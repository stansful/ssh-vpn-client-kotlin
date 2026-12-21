package com.stansful.sshvpnclient.vpn

import android.os.ParcelFileDescriptor
import com.jcraft.jsch.Session
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException

class Tun2SocksManager {
    private val lifecycleLock = Any()
    private val transportOperationLock = Any()

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    private var isTransportPaused: Boolean = false

    @Volatile
    private var forwarder: KotlinTunForwarder? = null

    private var activeOwner: Any? = null
    private var activeRunToken: Any? = null
    private val degradationReason = AtomicReference<String?>(null)

    fun start(
        owner: Any,
        lease: VpnRuntimeLease,
        vpnInterface: ParcelFileDescriptor,
        sshSession: Session,
        enableUdpForwarding: Boolean,
        dnsOverHttps: Boolean = false,
        maxActiveTcpSessions: Int = DEFAULT_MAX_ACTIVE_TCP_SESSIONS,
        sshChannelWindowBytes: Int = DEFAULT_SSH_CHANNEL_WINDOW_BYTES,
        maxPendingUploadBytesPerFlow: Int = DEFAULT_MAX_PENDING_UPLOAD_BYTES_PER_FLOW,
        tunWriteQueueCapacity: Int = DEFAULT_TUN_WRITE_QUEUE_CAPACITY,
        outboundPacketPoolCapacity: Int = DEFAULT_OUTBOUND_PACKET_POOL_CAPACITY,
        onTransportSuspect: () -> Unit = {},
        onTransportStall: (active: Boolean) -> Unit = {},
        onNewFlow: () -> Unit = {},
        log: (String) -> Unit,
    ) {
        start(
            owner = owner,
            lease = lease,
            vpnInterface = vpnInterface,
            sshSession = sshSession,
            enableUdpForwarding = enableUdpForwarding,
            dnsOverHttps = dnsOverHttps,
            tunMtu = VpnTunnelMode.SSH.mtu,
            sshChannelWindowBytes = sshChannelWindowBytes,
            maxPendingUploadBytesPerFlow = maxPendingUploadBytesPerFlow,
            tunWriteQueueCapacity = tunWriteQueueCapacity,
            outboundPacketPoolCapacity = outboundPacketPoolCapacity,
            maxActiveTcpSessions = maxActiveTcpSessions,
            onTransportSuspect = onTransportSuspect,
            onTransportStall = onTransportStall,
            onNewFlow = onNewFlow,
            log = log,
        )
    }

    fun start(
        owner: Any,
        lease: VpnRuntimeLease,
        vpnInterface: ParcelFileDescriptor,
        sshSession: Session,
        enableUdpForwarding: Boolean,
        dnsOverHttps: Boolean = false,
        tunMtu: Int,
        sshChannelWindowBytes: Int,
        maxPendingUploadBytesPerFlow: Int = DEFAULT_MAX_PENDING_UPLOAD_BYTES_PER_FLOW,
        tunWriteQueueCapacity: Int = DEFAULT_TUN_WRITE_QUEUE_CAPACITY,
        outboundPacketPoolCapacity: Int = DEFAULT_OUTBOUND_PACKET_POOL_CAPACITY,
        maxActiveTcpSessions: Int = DEFAULT_MAX_ACTIVE_TCP_SESSIONS,
        onTransportSuspect: () -> Unit = {},
        onTransportStall: (active: Boolean) -> Unit = {},
        onNewFlow: () -> Unit = {},
        log: (String) -> Unit,
    ) {
        require(lease.owner === owner) { "TUN owner must match runtime lease" }
        lease.requireCurrent {
            synchronized(transportOperationLock) {
                synchronized(lifecycleLock) {
                if (activeOwner != null && activeOwner !== owner) {
                    throw VpnConnectionException("TUN runtime belongs to another service instance")
                }
                stopLocked(awaitTermination = true)
                degradationReason.set(null)
                check(vpnInterface.fileDescriptor.valid()) { "VPN interface is not valid" }
                check(sshSession.isConnected) { "SSH session is not connected" }

                if (enableUdpForwarding) {
                    log(
                        "UDP forwarding requested; SSH carries TCP, DNS UDP/53 and VoIP reflector " +
                            "UDP relayed over the reflector TCP transport",
                    )
                }

                val runToken = Any()
                val nextForwarder = KotlinTunForwarder(
                    vpnInterface = vpnInterface,
                    sshSession = sshSession,
                    log = log,
                    onDegraded = { reason, transportGeneration ->
                        val accepted = synchronized(lifecycleLock) {
                            activeRunToken === runToken &&
                                !isTransportPaused &&
                                forwarder?.isDegradationSignalCurrent(transportGeneration) == true &&
                                degradationReason.compareAndSet(null, reason)
                        }
                        if (accepted) {
                            log("Kotlin TUN forwarding degradation detected: $reason")
                        }
                    },
                    // Only a hint that traffic is waiting on a dead transport: the service still
                    // decides, it just does not have to wait for its next poll to look. No lock is
                    // taken here - the caller is the TUN read thread, and stop() waits for it.
                    onTransportSuspect = onTransportSuspect,
                    onTransportStall = onTransportStall,
                    onNewFlow = onNewFlow,
                    config = TunForwarderConfig(
                        tunMtu = tunMtu,
                        sshChannelWindowBytes = sshChannelWindowBytes,
                        maxPendingUploadBytesPerFlow = maxPendingUploadBytesPerFlow,
                        tunWriteQueueCapacity = tunWriteQueueCapacity,
                        outboundPacketPoolCapacity = outboundPacketPoolCapacity,
                        maxActiveTcpSessions = maxActiveTcpSessions,
                        dnsOverHttps = dnsOverHttps,
                    ),
                )
                forwarder = nextForwarder
                activeOwner = owner
                activeRunToken = runToken
                isRunning = true
                isTransportPaused = false
                try {
                    nextForwarder.start(
                        onStopped = { reason ->
                            val unexpectedStop = synchronized(lifecycleLock) {
                                if (activeRunToken !== runToken || forwarder !== nextForwarder || !isRunning) {
                                    false
                                } else {
                                    isRunning = false
                                    isTransportPaused = false
                                    activeOwner = null
                                    activeRunToken = null
                                    forwarder = null
                                    degradationReason.set(null)
                                    true
                                }
                            }
                            if (unexpectedStop) {
                                log("Kotlin TUN forwarding engine stopped unexpectedly: $reason")
                            }
                        },
                    )
                } catch (error: Exception) {
                    if (activeRunToken === runToken && forwarder === nextForwarder) {
                        stopLocked(awaitTermination = false)
                    }
                    throw error
                }
                if (!lease.isCurrent()) {
                    stopLocked(awaitTermination = false)
                    throw CancellationException("TUN runtime lease was superseded")
                }
                log("Kotlin TUN forwarding engine started")
                }
            }
        }
    }

    fun stop(owner: Any) {
        stop(owner = owner, awaitTermination = true)
    }

    fun stop(owner: Any, awaitTermination: Boolean) {
        synchronized(transportOperationLock) {
            synchronized(lifecycleLock) {
                if (activeOwner !== owner) return
                stopLocked(awaitTermination)
            }
        }
    }

    private fun stopLocked(awaitTermination: Boolean) {
        val activeForwarder = forwarder
        forwarder = null
        activeOwner = null
        activeRunToken = null
        val wasRunning = isRunning
        isRunning = false
        isTransportPaused = false
        activeForwarder?.stop()
        if (wasRunning && awaitTermination) {
            activeForwarder?.awaitStopped(STOP_WAIT_MS)
        }
        degradationReason.set(null)
    }

    fun pauseSshTransport(owner: Any) {
        synchronized(transportOperationLock) {
            val activeForwarder = synchronized(lifecycleLock) {
                if (activeOwner !== owner || isTransportPaused) return
                // Publish paused before touching session locks so a concurrent terminal writer
                // failure cannot feed a stale degradation signal back into this lifecycle.
                isTransportPaused = true
                degradationReason.set(null)
                forwarder
            }
            // resetAndClose may wait for a busy per-flow sender/TUN queue. Never hold lifecycleLock
            // here: failForwarder/onStopped also need it to publish their terminal state.
            activeForwarder?.pauseSshTransport()
        }
    }

    fun resumeSshTransport(owner: Any, sshSession: Session) {
        synchronized(transportOperationLock) {
            val activeForwarder = synchronized(lifecycleLock) {
                check(activeOwner === owner) { "TUN forwarding belongs to another service instance" }
                check(isRunning) { "TUN forwarding is not running" }
                checkNotNull(forwarder) { "TUN forwarder is unavailable" }
            }
            activeForwarder.resumeSshTransport(sshSession)
            synchronized(lifecycleLock) {
                check(activeOwner === owner && forwarder === activeForwarder && isRunning) {
                    "TUN forwarding changed during SSH resume"
                }
                degradationReason.set(null)
                isTransportPaused = false
            }
        }
    }

    fun activeTcpSessionCount(owner: Any): Int {
        return synchronized(lifecycleLock) {
            if (activeOwner !== owner || !isRunning) return@synchronized 0
            forwarder?.activeTcpSessionCount() ?: 0
        }
    }

    fun consumeDegradationReason(owner: Any): String? {
        return synchronized(lifecycleLock) {
            if (activeOwner !== owner) return@synchronized null
            degradationReason.getAndSet(null)
        }
    }

    fun isRunning(owner: Any): Boolean {
        return synchronized(lifecycleLock) { activeOwner === owner && isRunning }
    }

    private companion object {
        const val STOP_WAIT_MS = 2_000L
        const val DEFAULT_SSH_CHANNEL_WINDOW_BYTES = 4 * 1024 * 1024
        const val DEFAULT_MAX_PENDING_UPLOAD_BYTES_PER_FLOW = 512 * 1024
        const val DEFAULT_TUN_WRITE_QUEUE_CAPACITY = 256
        const val DEFAULT_OUTBOUND_PACKET_POOL_CAPACITY = 64
        const val DEFAULT_MAX_ACTIVE_TCP_SESSIONS = 128
    }
}
