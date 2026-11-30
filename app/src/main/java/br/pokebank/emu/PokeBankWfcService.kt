package br.pokebank.emu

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
import br.pokebank.wfc.RootRedirect
import br.pokebank.wfc.WfcServer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Preferencias do PokeBank dentro do emulador. */
object PokeBankPrefs {
    private const val FILE = "pokebank"
    fun noSsl(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("nossl", true)
    fun setNoSsl(ctx: Context, v: Boolean) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("nossl", v).apply()
    fun rootForDs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("root", false)
    fun setRootForDs(ctx: Context, v: Boolean) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("root", v).apply()

    /**
     * Aplica no codigo nativo. Desvio e NoSSL so ficam ligados enquanto o servidor estiver rodando,
     * para nao interferir quando o emulador for usado com outro servidor (ex.: Wiimmfi) ou offline.
     */
    fun applyNative(ctx: Context) {
        val on = PokeBankRuntime.running
        PokeBankNative.apply(wfc = on, noSsl = on && noSsl(ctx))
    }
}

/** Estado do servidor compartilhado entre o servico e a tela. */
object PokeBankRuntime {
    @Volatile var server: WfcServer? = null
    @Volatile var redirectActive = false
    @Volatile var lastError: String? = null
    val log = CopyOnWriteArrayList<String>()

    fun add(msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        log.add(0, "$t  $msg")
        while (log.size > 500) log.removeAt(log.size - 1)
    }

    val running: Boolean get() = server?.running == true
}

/**
 * Servico em primeiro plano com o servidor WFC do PokeBank.
 * O emulador fala com ele direto (sem root). Com a opcao de root ligada, o DS de verdade
 * tambem alcanca o servidor pelas portas 53 e 80 do celular.
 */
class PokeBankWfcService : Service() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (PokeBankRuntime.server == null) {
            val useRoot = PokeBankPrefs.rootForDs(this)
            Thread {
                try {
                    val srv = WfcServer(filesDir, PokeBankRuntime::add)
                    srv.start()
                    PokeBankRuntime.server = srv
                    PokeBankRuntime.lastError = null
                    PokeBankPrefs.applyNative(this)
                    PokeBankRuntime.add("Emulador ligado ao servidor local (sem root)")
                    if (useRoot) {
                        val (ok, out) = RootRedirect.runAsRoot(RootRedirect.enableCommands(srv.dnsPort, srv.httpPort))
                        PokeBankRuntime.redirectActive = ok
                        PokeBankRuntime.add(if (ok) "Root: portas 53 e 80 liberadas para o DS" else "Root FALHOU: $out")
                        if (!ok) PokeBankRuntime.lastError = "Root recusado: o DS de verdade nao vai achar o servidor."
                    }
                } catch (e: Exception) {
                    PokeBankRuntime.lastError = "Nao consegui iniciar: ${e.message}"
                    PokeBankRuntime.add(PokeBankRuntime.lastError!!)
                    stopSelf()
                }
            }.start()
        }
        return START_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder: Notification.Builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "PokeBank WFC", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PokeBankActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = builder.setContentTitle("PokeBank: servidor WFC ativo")
            .setContentText("Wi-Fi Club entre emulador e DS. Toque para abrir.")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, n)

        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pokebank:wfc").apply { setReferenceCounted(false); acquire() }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pokebank:wfc").apply { setReferenceCounted(false); acquire() }
    }

    override fun onDestroy() {
        val srv = PokeBankRuntime.server
        PokeBankRuntime.server = null
        runCatching { PokeBankPrefs.applyNative(this) }
        Thread {
            runCatching { srv?.stop() }
            if (PokeBankRuntime.redirectActive) {
                RootRedirect.runAsRoot(RootRedirect.disableCommands(), listAfter = false)
                PokeBankRuntime.redirectActive = false
                PokeBankRuntime.add("Root: regras removidas")
            }
            PokeBankRuntime.add("Servidor parado")
        }.start()
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "pokebank_wfc"
        const val NOTIFICATION_ID = 4710

        fun start(ctx: Context) {
            val i = Intent(ctx, PokeBankWfcService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, PokeBankWfcService::class.java)) }
    }
}
