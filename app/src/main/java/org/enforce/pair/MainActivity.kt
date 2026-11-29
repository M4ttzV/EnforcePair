package org.enforce.pair

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val RETRY_DELAY_MS = 2500L
    }

    private lateinit var themedContext: Context
    private lateinit var rootLayout: LinearLayout
    private lateinit var targetNameInput: EditText
    private lateinit var actionButton: MaterialButton
    private lateinit var statusCard: MaterialCardView
    private lateinit var statusTitleView: TextView
    private lateinit var statusDetailView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var logTextView: TextView
    private lateinit var logScrollView: ScrollView

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var a2dpProxy: BluetoothA2dp? = null
    private var headsetProxy: BluetoothHeadset? = null

    @Volatile
    private var isRunning = false
    private var attemptCount = 0
    private var targetQuery = ""
    private var isReceiverRegistered = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private fun Int.dp(): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        this.toFloat(),
        resources.displayMetrics
    ).toInt()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            beginRecursiveForceConnect()
        } else {
            appendLog("Permissões Bluetooth negadas pelo usuário.")
            Toast.makeText(this, "Permissões Bluetooth são obrigatórias.", Toast.LENGTH_LONG).show()
        }
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (bluetoothAdapter?.isEnabled == true) {
            beginRecursiveForceConnect()
        } else {
            appendLog("Bluetooth permaneceu desligado.")
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = proxy as BluetoothA2dp
                BluetoothProfile.HEADSET -> headsetProxy = proxy as BluetoothHeadset
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = null
                BluetoothProfile.HEADSET -> headsetProxy = null
            }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            if (!isRunning) return

            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }

                    if (device != null && matchesTarget(device)) {
                        appendLog("Encontrado no scan: ${safeDeviceName(device)} [${device.address}]")
                        if (bluetoothAdapter?.isDiscovering == true) {
                            bluetoothAdapter?.cancelDiscovery()
                        }
                        forceConnectDevice(device)
                    }
                }

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }

                    if (device != null && matchesTarget(device)) {
                        onDeviceConnectedSuccess(device)
                    }
                }

                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    if (isRunning) {
                        appendLog("Ciclo de scan finalizado. Agendando próxima tentativa...")
                        scheduleNextRecursiveCycle()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivitiesIfAvailable(application)
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        themedContext = ContextThemeWrapper(
            this,
            com.google.android.material.R.style.Theme_Material3_DynamicColors_DayNight
        )

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = btManager?.adapter

        setupUi()
        setupProfileProxies()
    }

    private fun setupProfileProxies() {
        val adapter = bluetoothAdapter ?: return
        try {
            adapter.getProfileProxy(this, profileListener, BluetoothProfile.A2DP)
            adapter.getProfileProxy(this, profileListener, BluetoothProfile.HEADSET)
        } catch (_: Exception) {
        }
    }

    private fun setupUi() {
        val bgColor = MaterialColors.getColor(themedContext, android.R.attr.colorBackground, Color.WHITE)
        val onBgColor = MaterialColors.getColor(themedContext, com.google.android.material.R.attr.colorOnBackground, Color.BLACK)
        val primaryColor = MaterialColors.getColor(themedContext, com.google.android.material.R.attr.colorPrimary, Color.DKGRAY)
        val surfaceVariantColor = MaterialColors.getColor(themedContext, com.google.android.material.R.attr.colorSurfaceVariant, 0xFFE7E0EC.toInt())
        val onSurfaceVariantColor = MaterialColors.getColor(themedContext, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)

        rootLayout = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            setPadding(20.dp(), 16.dp(), 20.dp(), 16.dp())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val titleView = TextView(themedContext).apply {
            text = "EnforcePair"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onBgColor)
        }
        rootLayout.addView(titleView)

        val subtitleView = TextView(themedContext).apply {
            text = "Busca recursiva + disparo forçado de perfis"
            textSize = 13f
            setTextColor(primaryColor)
            setPadding(0, 2.dp(), 0, 18.dp())
        }
        rootLayout.addView(subtitleView)

        val savedTarget = getSharedPreferences("bt_forcer_prefs", Context.MODE_PRIVATE)
            .getString("last_target", "") ?: ""

        targetNameInput = EditText(themedContext).apply {
            hint = "Nome do dispositivo (ex: JBL, Buds, Soundbar)"
            setText(savedTarget)
            textSize = 16f
            setTextColor(onBgColor)
            setHintTextColor(onSurfaceVariantColor)
            isSingleLine = true
            setPadding(16.dp(), 14.dp(), 16.dp(), 14.dp())
            background = GradientDrawable().apply {
                setColor(surfaceVariantColor)
                cornerRadius = 16.dp().toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootLayout.addView(targetNameInput)
        actionButton = MaterialButton(themedContext).apply {
            text = "Iniciar Busca Recursiva"
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                52.dp()
            ).apply {
                topMargin = 14.dp()
            }
            setOnClickListener {
                if (isRunning) {
                    stopRecursiveForceConnect("Interrompido pelo usuário.")
                } else {
                    validateAndStart()
                }
            }
        }
        rootLayout.addView(actionButton)
        statusCard = MaterialCardView(themedContext).apply {
            radius = 16.dp().toFloat()
            cardElevation = 1.dp().toFloat()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 16.dp()
            }
        }
        val cardInner = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(), 14.dp(), 16.dp(), 14.dp())
        }
        statusTitleView = TextView(themedContext).apply {
            text = "Pronto para iniciar"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onBgColor)
        }
        cardInner.addView(statusTitleView)
        statusDetailView = TextView(themedContext).apply {
            text = "Digite parte do nome do dispositivo pareado ou visível."
            textSize = 13f
            setTextColor(onSurfaceVariantColor)
            setPadding(0, 4.dp(), 0, 0)
        }
        cardInner.addView(statusDetailView)
        progressBar = ProgressBar(
            themedContext,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 10.dp()
            }
        }
        cardInner.addView(progressBar)
        statusCard.addView(cardInner)
        rootLayout.addView(statusCard)
        val logLabel = TextView(themedContext).apply {
            text = "Log de tentativas"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onSurfaceVariantColor)
            setPadding(2.dp(), 16.dp(), 0, 6.dp())
        }
        rootLayout.addView(logLabel)
        logScrollView = ScrollView(themedContext).apply {
            background = GradientDrawable().apply {
                setColor(surfaceVariantColor)
                cornerRadius = 14.dp().toFloat()
            }
            setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        logTextView = TextView(themedContext).apply {
            text = "Aguardando comando...\n"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(onBgColor)
        }
        logScrollView.addView(logTextView)
        rootLayout.addView(logScrollView)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            rootLayout.setPadding(20.dp(), sysBars.top + 16.dp(), 20.dp(), sysBars.bottom + 16.dp())
            insets
        }
        setContentView(rootLayout)
    }
    private fun validateAndStart() {
        val raw = targetNameInput.text?.toString()?.trim() ?: ""
        if (raw.isEmpty()) {
            Toast.makeText(this, "Informe o nome do dispositivo.", Toast.LENGTH_SHORT).show()
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null) {
            Toast.makeText(this, "Este aparelho não possui Bluetooth.", Toast.LENGTH_LONG).show()
            return
        }
        targetQuery = raw
        getSharedPreferences("bt_forcer_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("last_target", raw)
            .apply()
        if (!hasBluetoothPermissions()) {
            requestBluetoothPermissions()
            return
        }
        if (!adapter.isEnabled) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        beginRecursiveForceConnect()
    }
    private fun hasBluetoothPermissions(): Boolean {
        val scanGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED
        val connectGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        return scanGranted && connectGranted
    }
    private fun requestBluetoothPermissions() {
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        )
    }
    private fun beginRecursiveForceConnect() {
        isRunning = true
        attemptCount = 0
        registerBtReceiverIfNeeded()
        actionButton.text = "Parar Busca"
        progressBar.visibility = View.VISIBLE
        logTextView.text = ""
        appendLog("Iniciando busca recursiva por '$targetQuery'...")
        executeRecursiveStep()
    }
    @SuppressLint("MissingPermission")
    private fun executeRecursiveStep() {
        if (!isRunning) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) {
            stopRecursiveForceConnect("Bluetooth foi desligado.")
            return
        }
        attemptCount++
        mainHandler.post {
            statusTitleView.text = "Tentativa #$attemptCount em andamento..."
            statusDetailView.text = "Procurando '$targetQuery' em pareados e rádio..."
        }
        val bonded = adapter.bondedDevices
        var matchedBonded: BluetoothDevice? = null
        if (bonded != null) {
            for (device in bonded) {
                if (matchesTarget(device)) {
                    matchedBonded = device
                    break
                }
            }
        }
        if (matchedBonded != null) {
            appendLog("Tentativa #$attemptCount: Pareado encontrado -> ${safeDeviceName(matchedBonded)} [${matchedBonded.address}]")
            if (isDeviceAlreadyConnected(matchedBonded)) {
                onDeviceConnectedSuccess(matchedBonded)
                return
            }
            forceConnectDevice(matchedBonded)
        } else {
            appendLog("Tentativa #$attemptCount: Não achado nos pareados. Varrendo rádio...")
        }
        try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
            val started = adapter.startDiscovery()
            if (!started) {
                appendLog("Aviso: startDiscovery() retornou false. Reagendando...")
                scheduleNextRecursiveCycle()
            }
        } catch (err: Exception) {
            appendLog("Erro no scan: ${err.message}")
            scheduleNextRecursiveCycle()
        }
    }
    private fun scheduleNextRecursiveCycle() {
        mainHandler.removeCallbacksAndMessages(null)
        if (!isRunning) return
        mainHandler.postDelayed({
            executeRecursiveStep()
        }, RETRY_DELAY_MS)
    }
    @SuppressLint("MissingPermission")
    private fun forceConnectDevice(device: BluetoothDevice) {
        if (!isRunning) return
        mainHandler.post {
            statusTitleView.text = "Forçando conexão (#$attemptCount)..."
            statusDetailView.text = "${safeDeviceName(device)} (${device.address})"
        }
        if (device.bondState == BluetoothDevice.BOND_NONE) {
            appendLog("Dispositivo não pareado. Solicitando createBond()...")
            try {
                device.createBond()
            } catch (_: Exception) {
            }
        }
        tryConnectProfileProxy(a2dpProxy, device, "A2DP")
        tryConnectProfileProxy(headsetProxy, device, "Headset/HFP")
        executor.execute {
            try {
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket.connect()
                socket.close()
                appendLog("Socket SPP acordado com sucesso.")
            } catch (_: Exception) {
            }
            mainHandler.postDelayed({
                if (isRunning && isDeviceAlreadyConnected(device)) {
                    onDeviceConnectedSuccess(device)
                }
            }, 1800L)
        }
    }
    private fun tryConnectProfileProxy(proxy: BluetoothProfile?, device: BluetoothDevice, label: String) {
        if (proxy == null) return
        try {
            val connectMethod = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
            connectMethod.isAccessible = true
            val invoked = connectMethod.invoke(proxy, device) as? Boolean ?: false
            appendLog("Disparo $label.connect(): $invoked")
        } catch (err: Exception) {
            appendLog("Perfil $label indisponível: ${err.cause?.message ?: err.message}")
        }
    }
    private fun isDeviceAlreadyConnected(device: BluetoothDevice): Boolean {
        val a2dpState = try {
            a2dpProxy?.getConnectionState(device) ?: BluetoothProfile.STATE_DISCONNECTED
        } catch (_: Exception) {
            BluetoothProfile.STATE_DISCONNECTED
        }
        val hfpState = try {
            headsetProxy?.getConnectionState(device) ?: BluetoothProfile.STATE_DISCONNECTED
        } catch (_: Exception) {
            BluetoothProfile.STATE_DISCONNECTED
        }
        val aclConnected = try {
            val isConnectedMethod = device.javaClass.getMethod("isConnected")
            isConnectedMethod.invoke(device) as? Boolean ?: false
        } catch (_: Exception) {
            false
        }
        return a2dpState == BluetoothProfile.STATE_CONNECTED ||
                hfpState == BluetoothProfile.STATE_CONNECTED ||
                aclConnected
    }
    @SuppressLint("MissingPermission")
    private fun onDeviceConnectedSuccess(device: BluetoothDevice) {
        if (!isRunning) return
        val name = safeDeviceName(device)
        appendLog("CONECTADO com sucesso a $name [${device.address}] na tentativa #$attemptCount!")
        stopRecursiveForceConnect("Conectado a $name!", success = true)
    }
    @SuppressLint("MissingPermission")
    private fun stopRecursiveForceConnect(statusMessage: String, success: Boolean = false) {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        try {
            if (bluetoothAdapter?.isDiscovering == true) {
                bluetoothAdapter?.cancelDiscovery()
            }
        } catch (_: Exception) {
        }
        mainHandler.post {
            progressBar.visibility = View.GONE
            actionButton.text = "Iniciar Busca Recursiva"
            statusTitleView.text = if (success) "Conectado!" else "Parado"
            statusDetailView.text = statusMessage
        }
    }
    @SuppressLint("MissingPermission")
    private fun matchesTarget(device: BluetoothDevice): Boolean {
        val name = safeDeviceName(device)
        if (name.isEmpty()) return false
        return name.contains(targetQuery, ignoreCase = true)
    }
    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String {
        return try {
            device.name ?: ""
        } catch (_: Exception) {
            ""
        }
    }
    private fun appendLog(msg: String) {
        val stamp = timeFormat.format(Date())
        mainHandler.post {
            logTextView.append("[$stamp] $msg\n")
            logScrollView.post {
                logScrollView.fullScroll(View.FOCUS_DOWN)
            }
        }
    }
    private fun registerBtReceiverIfNeeded() {
        if (isReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(btReceiver, filter)
        }
        isReceiverRegistered = true
    }
    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(btReceiver)
            } catch (ex: Exception) {
            }
            isReceiverRegistered = false
        }
        try {
            a2dpProxy?.let { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
            headsetProxy?.let { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        } catch (ex: Exception) {
        }
        executor.shutdownNow()
    }
}