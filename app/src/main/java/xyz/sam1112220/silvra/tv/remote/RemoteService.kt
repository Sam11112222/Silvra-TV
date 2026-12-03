package xyz.sam1112220.silvra.tv.remote

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import xyz.sam1112220.silvra.core.Silvra
import xyz.sam1112220.silvra.tv.BuildConfig
import xyz.sam1112220.silvra.tv.Features
import xyz.sam1112220.silvra.tv.R
import java.lang.ref.WeakReference

/**
 * The Kore-style remote receiver (PROTOCOL.md §2): a foreground service of type connectedDevice that runs the
 * JSON-RPC/WebSocket server and announces {@code _silvra-remote._tcp} with TXT records. Runs only while the toggle is on.
 */
class RemoteService : Service() {

    private var server: RemoteServer? = null
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()                                   // required promptly after startForegroundService()
        if (!Features.isOn(this, Features.REMOTE)) { stopSelf(); return }
        val pairing = RemotePairing(this)
        for (i in 0 until Silvra.REMOTE_PORT_TRIES) {
            val s = RemoteServer(applicationContext, pairing, Silvra.REMOTE_DEFAULT_PORT + i)
            try {
                s.startServer()
                server = s
                runningPort = Silvra.REMOTE_DEFAULT_PORT + i
                break
            } catch (e: java.io.IOException) {
                Log.w(TAG, "port ${Silvra.REMOTE_DEFAULT_PORT + i} busy")
            } catch (t: Throwable) {
                Log.w(TAG, "remote server failed: ${t.message}")
                break
            }
        }
        val s = server ?: run { stopSelf(); return }
        RemoteBridge.listener = s
        RemoteForeground.install(application, null)
        register(runningPort, pairing.deviceId())
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.remote_channel), NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mark).setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.remote_notification)).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTIFICATION_ID, n)
    }

    private fun register(port: Int, deviceId: String) {
        try {
            val m = getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m
            val info = NsdServiceInfo().apply {
                serviceName = deviceName(this@RemoteService)
                serviceType = Silvra.REMOTE_SERVICE_TYPE
                setPort(port)
                setAttribute("proto", Silvra.PROTOCOL_VERSION.toString())
                setAttribute("app", "tv")
                setAttribute("ver", BuildConfig.VERSION_NAME)
                setAttribute("id", deviceId)
                setAttribute("ws", Silvra.REMOTE_WS_PATH)
            }
            registration = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(s: NsdServiceInfo?, err: Int) { Log.w(TAG, "mDNS registration failed: $err") }
                override fun onUnregistrationFailed(s: NsdServiceInfo?, err: Int) = Unit
                override fun onServiceRegistered(s: NsdServiceInfo?) = Unit
                override fun onServiceUnregistered(s: NsdServiceInfo?) = Unit
            }.also { m.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) }
        } catch (t: Throwable) {
            registration = null
            Log.w(TAG, "mDNS unavailable: ${t.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Features.isOn(this, Features.REMOTE)) { stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }

    override fun onDestroy() {
        runningPort = -1
        RemoteBridge.listener = null
        if (!Features.isOn(this, Features.REMOTE)) RemoteForeground.uninstall(application)
        registration?.let { r -> try { nsd?.unregisterService(r) } catch (t: Throwable) { } }
        registration = null
        val s = server
        server = null
        if (s != null) Thread({ try { s.stopServer() } catch (t: Throwable) { } }, "remote-stop").start()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "RemoteService"
        private const val CHANNEL = "remote"
        private const val NOTIFICATION_ID = 47800
        @Volatile private var runningPort = -1

        fun port() = runningPort

        fun deviceName(c: Context) = c.getString(R.string.app_name) + " (" + (Build.MODEL?.trim() ?: "TV") + ")"

        /** Starts or stops the receiver to match the toggle. */
        fun sync(c: Context) {
            val i = Intent(c.applicationContext, RemoteService::class.java)
            try {
                if (Features.isOn(c, Features.REMOTE)) c.applicationContext.startForegroundService(i) else c.applicationContext.stopService(i)
            } catch (t: Throwable) {
                Log.w(TAG, "cannot change remote service state: ${t.message}")
            }
        }
    }
}

/** Shows the 6-digit pairing code (PROTOCOL.md §2.3); closes after 120 s or once paired. */
class PairCodeActivity : Activity() {
    private val h = Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        bind(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        bind(intent)
    }

    private fun bind(i: Intent) {
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF161B23.toInt())
            setPadding((40 * d).toInt(), (32 * d).toInt(), (40 * d).toInt(), (32 * d).toInt())
        }
        root.addView(TextView(this).apply { text = getString(R.string.remote_pair_title); textSize = 22f; setTextColor(0xFFE8ECF2.toInt()) })
        root.addView(TextView(this).apply { text = i.getStringExtra(EXTRA_CODE); textSize = 56f; letterSpacing = 0.2f; setTextColor(0xFF8FB4FF.toInt()) })
        val name = i.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotEmpty() } ?: getString(R.string.remote_pair_unknown)
        root.addView(TextView(this).apply { text = getString(R.string.remote_pair_message, name); textSize = 16f; setTextColor(0xFFAAB3C2.toInt()) })
        setContentView(root)
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ finish() }, 120_000)
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        if (current.get() === this) current = WeakReference(null)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_CODE = "code"
        private const val EXTRA_NAME = "name"
        private var current = WeakReference<PairCodeActivity>(null)

        fun show(c: Context, code: String, name: String) {
            try {
                c.startActivity(Intent(c, PairCodeActivity::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_NAME, name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (t: Throwable) { }
        }

        fun dismiss() { current.get()?.takeIf { !it.isFinishing }?.finish() }
    }
}
