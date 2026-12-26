package com.naaammme.bbspace.infra.crypto

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.edit
import androidx.core.content.getSystemService
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.UserAgentBuilder
import datacenter.hakase.protobuf.AndroidDeviceInfoOuterClass
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

class DeviceInfoCollector(context: Context, private val deviceIdentity: DeviceIdentity) {
    @SuppressLint("SdCardPath")
    enum class ClientApp(
        val appId: String,
        val version: String,
        val build: String,
        val mobiApp: String,
        val packageName: String
    ) {
        ANDROID(
            appId = BiliConstants.APP_ID.toString(),
            version = BiliConstants.VERSION,
            build = BiliConstants.BUILD_STR,
            mobiApp = BiliConstants.MOBI_APP,
            packageName = "tv.danmaku.bili"
        ),
        ANDROID_HD(
            appId = BiliConstants.APP_ID_HD.toString(),
            version = BiliConstants.VERSION_HD,
            build = BiliConstants.BUILD_STR_HD,
            mobiApp = BiliConstants.MOBI_APP_HD,
            packageName = "tv.danmaku.bilibilihd"
        );

        val filesPath: String
            get() = "/data/user/0/$packageName/files"
    }

    @SuppressLint("PrivateApi")
    companion object {
        private const val DEFAULT_OAID = "00000000-0000-0000-0000-000000000000"
        private const val PREF_SENSOR_LIGHT_INTENSITY = "sensor_light_intensity"
        private const val PREF_SENSOR_DEVICE_ANGLE = "sensor_device_angle"
        private const val PREF_SENSOR_LAST_DUMP_TS = "sensor_last_dump_ts"
        private const val SENSOR_SAMPLE_TIMEOUT_MS = 3_000L
        private const val SENSOR_SAMPLE_INTERVAL_MS = 60_000L

        private val systemPropertiesGetMethod by lazy {
            runCatching {
                Class.forName("android.os.SystemProperties")
                    .getMethod("get", String::class.java, String::class.java)
            }.getOrNull()
        }

        private fun readCpuInfo(): Map<String, String> {
            val fields = linkedMapOf<String, String>()
            runCatching {
                File("/proc/cpuinfo").useLines { lines ->
                    lines.forEach { rawLine ->
                        val line = rawLine.trim()
                        val sep = line.indexOf(':')
                        if (sep > 0) {
                            val key = line.substring(0, sep).trim().lowercase(Locale.ROOT)
                            val value = line.substring(sep + 1).trim()
                            if (key != "processor" || value.toIntOrNull() == null) {
                                fields[key] = value
                            }
                        }
                    }
                }
            }
            return fields
        }

        private fun resolveCpuVendor(cpu: Map<String, String>): String {
            val vendorId = cpu["vendor_id"].orEmpty()
            if (vendorId.isNotEmpty()) return vendorId
            val implementer = cpu["cpu implementer"].orEmpty()
            return when (implementer.lowercase(Locale.ROOT)) {
                "0x41" -> "ARM"
                "0x44" -> "DEC"
                "0x51" -> "Qualcomm"
                "0x56" -> "Marvell"
                "0x4d" -> "Moto"
                "0x69" -> "Intel"
                else -> "Unknown$implementer"
            }
        }

        private fun resolveCpuHardware(cpu: Map<String, String>): String {
            cpu["hardware"]?.takeIf { it.isNotEmpty() }?.let { return it }
            val modelName = cpu["model name"].orEmpty()
            if (cpu["vendor_id"] == "GenuineIntel" && modelName.isNotEmpty()) return modelName
            return Build.HARDWARE.orEmpty().ifEmpty { "Unknown" }
        }

        private fun abiToArch(abi: String?): String = when {
            abi.isNullOrEmpty() -> "Unknown"
            abi.startsWith("arm64") -> "ARM64"
            abi.startsWith("arm") -> "ARM"
            abi == "x86_64" -> "X86_64"
            abi == "x86" -> "X86"
            abi.startsWith("mips") -> "MIPS"
            else -> "Unknown"
        }

        @Suppress("DEPRECATION")
        private fun buildSysMap(cpu: Map<String, String>): Map<String, String> {
            return mapOf(
                "serial" to runCatching { Build.SERIAL.orEmpty() }.getOrDefault(""),
                "device" to Build.DEVICE.orEmpty(),
                "display" to Build.DISPLAY.orEmpty(),
                "cpu_abi" to Build.CPU_ABI.orEmpty(),
                "cpu_abi2" to Build.CPU_ABI2.orEmpty(),
                "manufacturer" to Build.MANUFACTURER.orEmpty(),
                "hardware" to Build.HARDWARE.orEmpty(),
                "product" to Build.PRODUCT.orEmpty(),
                "fingerprint" to Build.FINGERPRINT.orEmpty(),
                "cpu_abi_list" to Build.SUPPORTED_ABIS.joinToString(","),
                "cpu_model_name" to cpu["model name"].orEmpty(),
                "cpu_processor" to cpu["processor"].orEmpty(),
                "cpu_hardware" to resolveCpuHardware(cpu),
                "cpu_abi_libc" to abiToArch(Build.SUPPORTED_32_BIT_ABIS.firstOrNull()),
                "cpu_abi_libc64" to abiToArch(Build.SUPPORTED_64_BIT_ABIS.firstOrNull()),
                "cpu_features" to cpu["features"].orEmpty()
            )
        }

        private fun readUiVersion(): String {
            val brand = Build.BRAND.orEmpty().lowercase(Locale.ROOT)
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
            fun matches(vararg names: String) = names.any { it in brand || it in manufacturer }

            val isHuawei = matches("huawei")
            val propKey = when {
                isHuawei -> "ro.build.version.emui"
                matches("vivo") -> "ro.vivo.os.build.display.id"
                matches("xiaomi") -> "ro.build.version.incremental"
                matches("oppo") -> "ro.build.version.opporom"
                matches("leeco", "letv") -> "ro.letv.release.version"
                matches("360", "qiku") -> "ro.build.uiversion"
                matches("zte") -> "ro.build.MiFavor_version"
                matches("oneplus") -> "ro.rom.version"
                matches("nubia") -> "ro.build.rom.id"
                else -> ""
            }
            val raw = if (propKey.isNotEmpty()) readSystemProp(propKey) else ""
            val resolved = if (raw.isNotEmpty() && raw != Build.UNKNOWN) {
                raw
            } else {
                Build.DISPLAY.orEmpty().lowercase(Locale.ROOT).ifEmpty { Build.UNKNOWN }
            }
            return if (isHuawei && '_' in resolved) {
                resolved.substringAfter('_').substringBefore('_')
            } else {
                resolved
            }
        }

        private fun readSystemProp(name: String): String {
            systemPropertiesGetMethod?.let { method ->
                runCatching {
                    return (method.invoke(null, name, "") as? String)?.trim().orEmpty()
                }
            }
            return runCatching {
                val process = Runtime.getRuntime().exec(arrayOf("getprop", name))
                try {
                    process.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
                } finally {
                    process.destroy()
                }
            }.getOrDefault("")
        }
    }

    private data class Battery(
        val capacity: Int,
        val state: String,
        val present: Boolean,
        val technology: String,
        val temperature: Int,
        val voltage: Int,
        val plugged: Int,
        val health: Int
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(DEVICE_INFO_CACHE, Context.MODE_PRIVATE)
    private val sensorManager = appContext.getSystemService<SensorManager>()
    private val sensorSampling = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val cachedRoSerialNo by lazy { readSystemProp("ro.serialno").ifEmpty { Build.UNKNOWN } }
    private val cachedUiVersion by lazy { readUiVersion() }
    private val cachedCpuInfo by lazy { readCpuInfo() }
    private val cachedSysMap by lazy { buildSysMap(cachedCpuInfo) }
    private val cachedSensors by lazy {
        runCatching { sensorManager?.getSensorList(Sensor.TYPE_ALL).orEmpty() }.getOrDefault(emptyList())
    }
    private val cachedSensorNames by lazy {
        cachedSensors.joinToString(prefix = "[", postfix = "]") { "\"${it.name.orEmpty()},${it.vendor.orEmpty()}\"" }
    }
    private val cachedSensorProtos by lazy {
        cachedSensors.map { s ->
            AndroidDeviceInfoOuterClass.SensorInfo.newBuilder()
                .setName(s.name.orEmpty())
                .setVendor(s.vendor.orEmpty())
                .setVersion(s.version)
                .setType(s.type)
                .setMaxRange(s.maximumRange)
                .setResolution(s.resolution)
                .setPower(s.power)
                .setMinDelay(s.minDelay)
                .build()
        }
    }
    private val cachedSensorsInfoJson by lazy {
        JSONArray().apply {
            cachedSensors.forEach { s ->
                put(JSONObject().apply {
                    put("name", s.name.orEmpty())
                    put("vendor", s.vendor.orEmpty())
                    put("version", s.version)
                    put("type", s.type.toString())
                    put("maxRange", s.maximumRange.toString())
                    put("resolution", s.resolution.toString())
                    put("power", s.power.toString())
                    put("minDelay", s.minDelay.toString())
                })
            }
        }.toString()
    }

    fun collect(mid: Long = 0): AndroidDeviceInfoOuterClass.AndroidDeviceInfo {
        triggerSensorSampling()
        val battery = readBattery()
        val (totalMem, availMem) = readMemory()
        val (totalStorage, freeStorage) = readStorage()
        val biometrics = readBiometrics()
        val brightness = readBrightness()
        val locale = Locale.getDefault()
        val telephony = appContext.getSystemService<TelephonyManager>()
        val deviceAngle = prefs.getString(PREF_SENSOR_DEVICE_ANGLE, "").orEmpty()

        val app = ClientApp.ANDROID
        return AndroidDeviceInfoOuterClass.AndroidDeviceInfo.newBuilder().apply {
            sdkver = "0.2.4"
            appId = app.appId
            appVersion = app.version
            appVersionCode = app.build
            if (mid > 0) this.mid = mid.toString()
            chid = BiliConstants.CHANNEL
            fts = deviceIdentity.firstRunTimeSeconds
            buvidLocal = deviceIdentity.fp
            proc = app.packageName
            band = Build.getRadioVersion().orEmpty()
            osver = deviceIdentity.osVer
            t = System.currentTimeMillis()
            cpuCount = Runtime.getRuntime().availableProcessors()
            model = deviceIdentity.model
            brand = deviceIdentity.brand
            screen = readScreen()
            cpuModel = cachedCpuInfo["model name"].orEmpty()
            boot = SystemClock.elapsedRealtime()
            emu = "000"
            mem = totalMem
            sensor = cachedSensorNames
            cpuFreq = readCpuMaxFreq()
            cpuVendor = resolveCpuVendor(cachedCpuInfo)
            this.brightness = brightness
            putAllProps(readProps())
            putAllSys(cachedSysMap)
            adid = deviceIdentity.androidId
            os = BiliConstants.PLATFORM
            totalSpace = totalStorage
            axposed = "false"
            files = app.filesPath
            virtual = "0"
            virtualproc = "[]"
            apps = "[]"
            guid = readGuid()
            uid = Process.myUid().toString()
            oaid = DEFAULT_OAID
            androidapp20 = "[]"
            androidsysapp20 = "[]"
            this.battery = battery.capacity
            batteryState = battery.state
            buildId = deviceIdentity.buildId
            countryIso = locale.country
            freeMemory = availMem
            fstorage = freeStorage.toString()
            kernelVersion = System.getProperty("os.version").orEmpty()
            languages = locale.language
            systemvolume = readSystemVolume()
            memory = totalMem
            strBattery = battery.capacity.toString()
            strBrightness = brightness.toString()
            strAppId = app.appId
            lightIntensity = prefs.getString(PREF_SENSOR_LIGHT_INTENSITY, "").orEmpty()
            if (deviceAngle.isNotEmpty()) {
                deviceAngle.split(",").forEach { addDeviceAngle(it.toFloatOrNull() ?: 0f) }
            }
            gpsSensor = readGpsSensor()
            speedSensor = hasSensor(Sensor.TYPE_ACCELEROMETER)
            linearSpeedSensor = hasSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            gyroscopeSensor = hasSensor(Sensor.TYPE_GYROSCOPE)
            biometric = if (biometrics.isNotEmpty()) 1L else 0L
            addAllBiometrics(biometrics)
            lastDumpTs = prefs.getLong(PREF_SENSOR_LAST_DUMP_TS, 0L)
            dataActivityState = runCatching { telephony?.dataActivity ?: 0 }.getOrDefault(0)
            dataConnectState = runCatching { telephony?.dataState ?: 0 }.getOrDefault(0)
            adbEnabled = readAdbEnabled()
            uiVersion = cachedUiVersion
            addAllSensorsInfo(cachedSensorProtos)
            drmid = deviceIdentity.drmId
            batteryPresent = battery.present
            batteryTechnology = battery.technology
            batteryTemperature = battery.temperature
            batteryVoltage = battery.voltage
            batteryPlugged = battery.plugged
            batteryHealth = battery.health
        }.build()
    }

    fun buildGuestDeviceInfoJson(): String {
        return JSONObject().apply {
            put("DeviceType", "Android")
            put("Buvid", deviceIdentity.buvid)
            put("fts", deviceIdentity.firstRunTimeSeconds.toString())
            put("BuildHost", Build.HOST)
            put("BuildDisplay", deviceIdentity.buildId)
            put("BuildFingerprint", deviceIdentity.buildFingerprint)
            put("BuildBrand", deviceIdentity.brand)
            if (deviceIdentity.mac.isNotEmpty()) put("MAC", deviceIdentity.mac)
            if (deviceIdentity.androidId.isNotEmpty()) put("AndroidID", deviceIdentity.androidId)
        }.toString()
    }

    fun buildLoginDeviceMetaJson(
        mid: Long = 0,
        guestId: String = "",
        app: ClientApp = ClientApp.ANDROID
    ): String {
        triggerSensorSampling()
        val now = System.currentTimeMillis()
        val battery = readBattery()
        val (totalMem, availMem) = readMemory()
        val (totalStorage, freeStorage) = readStorage()
        val biometrics = readBiometrics()
        val brightness = readBrightness()
        val cpuFreq = readCpuMaxFreq()
        val lastDumpTs = prefs.getLong(PREF_SENSOR_LAST_DUMP_TS, 0L)
        val buvid = deviceIdentity.buvid
        val telephony = appContext.getSystemService<TelephonyManager>()
        val installTime = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).firstInstallTime.toString()
        }.getOrDefault("")

        return JSONObject().apply {
            put("sdkver", "0.2.4")
            put("app_id", app.appId)
            put("app_version", app.version)
            put("app_version_code", app.build)
            put("mid", if (mid > 0) mid.toString() else "")
            put("chid", BiliConstants.CHANNEL)
            put("fts", deviceIdentity.firstRunTimeSeconds.toString())
            put("first", "false")
            put("guid", readGuid())
            put("build_id", deviceIdentity.buildId)
            put("t", now.toString())
            put("uid", Process.myUid().toString())
            put("str_app_id", app.appId)
            put("os", BiliConstants.PLATFORM)
            put("osver", deviceIdentity.osVer)
            put("brand", deviceIdentity.brand)
            put("model", deviceIdentity.model)
            put("band", Build.getRadioVersion().orEmpty())
            put("ui_version", cachedUiVersion)
            put("sys_ts", now.toString())
            put("axposed", "false")
            put("maps", "")
            put("virtual", "0")
            put("virtualproc", "[]")
            put("androidappcnt", 0)
            put("apps", "[]")
            put("androidsysapp20", "[]")
            put("androidapp20", "[]")
            put("sys_app_cnt", "0")
            put("emu", "000")
            put("boot", SystemClock.elapsedRealtime().toString())
            put("adid", deviceIdentity.androidId)
            put("drmid", deviceIdentity.drmId)
            put("proc", app.packageName)
            put("files", app.filesPath)
            put("root", false)
            put("is_root", "false")
            put("cpuCount", Runtime.getRuntime().availableProcessors().toString())
            put("cpuModel", cachedCpuInfo["model name"].orEmpty())
            put("cpuVendor", resolveCpuVendor(cachedCpuInfo))
            put("cpuFreq", if (cpuFreq > 0L) cpuFreq.toString() else "")
            put("kernel_version", System.getProperty("os.version").orEmpty())
            put("mem", totalMem.toString())
            put("memory", totalMem.toString())
            put("free_memory", availMem.toString())
            put("totalSpace", totalStorage)
            put("fstorage", freeStorage)
            put("screen", readScreen())
            put("brightness", brightness.toString())
            put("str_brightness", brightness.toString())
            put("light_intensity", prefs.getString(PREF_SENSOR_LIGHT_INTENSITY, "").orEmpty())
            put("device_angle", prefs.getString(PREF_SENSOR_DEVICE_ANGLE, "").orEmpty())
            put("last_dump_ts", if (lastDumpTs > 0L) lastDumpTs.toString() else "")
            put("sensor", cachedSensorNames)
            put("sensors_info", cachedSensorsInfoJson)
            put("gps_sensor", readGpsSensor().toString())
            put("speed_sensor", hasSensor(Sensor.TYPE_ACCELEROMETER).toString())
            put("linear_speed_sensor", hasSensor(Sensor.TYPE_LINEAR_ACCELERATION).toString())
            put("gyroscope_sensor", hasSensor(Sensor.TYPE_GYROSCOPE).toString())
            put("biometric", if (biometrics.isNotEmpty()) "1" else "0")
            put("biometrics", biometrics.joinToString(","))
            put("battery", battery.capacity)
            put("str_battery", battery.capacity.toString())
            put("batteryState", battery.state)
            put("battery_present", battery.present.toString())
            put("battery_technology", battery.technology)
            put("battery_temperature", battery.temperature.toString())
            put("battery_voltage", battery.voltage.toString())
            put("battery_plugged", battery.plugged.toString())
            put("battery_health", battery.health.toString())
            put("languages", Locale.getDefault().language)
            put("countryIso", telephony?.simCountryIso.orEmpty())
            put("systemvolume", readSystemVolume())
            put("adb_enabled", readAdbEnabled().toString())
            put("data_connect_state", runCatching { telephony?.dataState ?: 0 }.getOrDefault(0).toString())
            put("data_activity_state", runCatching { telephony?.dataActivity ?: 0 }.getOrDefault(0).toString())
            put("usb_connected", "0")
            put("gadid", "")
            put("glimit", "")
            put("oaid", DEFAULT_OAID)
            put("vaid", "")
            put("aaid", "")
            put("accessibility_service", "[]")
            put("props", JSONObject(readProps()))
            put("sys", JSONObject(cachedSysMap))
            put("buvid_local", buvid)
            put("udid", deviceIdentity.androidId)
            put("ssid", "")
            put("bssid", "")
            put("wifimaclist", JSONArray())
            put("rc_app_code", "0")
            put("guest_id", guestId)
            put("buvid", buvid)
            put(
                "user_agent",
                UserAgentBuilder.buildRestfulUserAgent(
                    model = deviceIdentity.model,
                    osVer = deviceIdentity.osVer,
                    version = app.version,
                    mobiApp = app.mobiApp,
                    build = app.build
                )
            )
            put("ts", System.currentTimeMillis())
            put("app_install_time", installTime)
        }.toString()
    }

    private fun readScreen(): String {
        val dm = appContext.resources.displayMetrics
        return "${dm.widthPixels},${dm.heightPixels},${dm.densityDpi}"
    }

    private fun readBrightness(): Int = runCatching {
        Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 125)
    }.getOrDefault(125)

    private fun readSystemVolume(): Int = runCatching {
        appContext.getSystemService<AudioManager>()?.getStreamVolume(AudioManager.STREAM_SYSTEM) ?: 0
    }.getOrDefault(0)

    private fun readAdbEnabled(): Int = runCatching {
        if (Settings.Global.getInt(appContext.contentResolver, Settings.Global.ADB_ENABLED, 0) != 0) 1 else 0
    }.getOrDefault(0)

    private fun readProps(): Map<String, String> = mapOf(
        "ro.build.date.utc" to Build.TIME.takeIf { it > 0L }?.div(1000)?.toString().orEmpty(),
        "ro.product.device" to deviceIdentity.device,
        "ro.serialno" to cachedRoSerialNo,
        "ro.build.fingerprint" to deviceIdentity.buildFingerprint,
        "ro.product.manufacturer" to deviceIdentity.manufacturer,
        "ro.build.display.id" to deviceIdentity.buildId
    )

    private fun readGpsSensor(): Long = runCatching {
        val providers = appContext.getSystemService<LocationManager>()?.allProviders ?: return -1L
        if (providers.any { it.contains("gps", ignoreCase = true) }) 1L else 0L
    }.getOrDefault(-1L)

    private fun hasSensor(type: Int): Long = runCatching {
        val manager = sensorManager ?: return -1L
        if (manager.getDefaultSensor(type) != null) 1L else 0L
    }.getOrDefault(-1L)

    private fun readBiometrics(): List<String> = buildList {
        val pm = appContext.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) add("touchid")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (pm.hasSystemFeature(PackageManager.FEATURE_FACE)) add("faceid")
            if (pm.hasSystemFeature(PackageManager.FEATURE_IRIS)) add("irisid")
        }
    }

    private fun readBattery(): Battery {
        val intent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        return Battery(
            capacity = if (level >= 0 && scale > 0) ((level * 1.0f / scale) * 100).toInt() else 0,
            state = when (status) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "BATTERY_STATUS_CHARGING"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "BATTERY_STATUS_DISCHARGING"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "BATTERY_STATUS_NOT_CHARGING"
                BatteryManager.BATTERY_STATUS_FULL -> "BATTERY_STATUS_FULL"
                else -> "BATTERY_STATUS_UNKNOWN"
            },
            present = intent?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) ?: false,
            technology = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty(),
            temperature = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0,
            voltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0,
            plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
            health = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0) ?: 0
        )
    }

    private fun readStorage(): Pair<Long, Long> = runCatching {
        val statFs = StatFs(Environment.getExternalStorageDirectory().absolutePath)
        val blockSize = statFs.blockSizeLong
        (statFs.blockCountLong * blockSize) to (statFs.availableBlocksLong * blockSize)
    }.getOrDefault(0L to 0L)

    private fun readMemory(): Pair<Long, Long> = runCatching {
        val memInfo = ActivityManager.MemoryInfo()
        appContext.getSystemService<ActivityManager>()!!.getMemoryInfo(memInfo)
        memInfo.totalMem to memInfo.availMem
    }.getOrDefault(0L to 0L)

    private fun readCpuMaxFreq(): Long = runCatching {
        File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
    }.getOrDefault(0L)

    private fun readGuid(): String {
        return prefs.getString("guid", null)
            ?: UUID.randomUUID().toString().also { prefs.edit { putString("guid", it) } }
    }

    private fun triggerSensorSampling() {
        val manager = sensorManager ?: return
        val lastDumpTs = prefs.getLong(PREF_SENSOR_LAST_DUMP_TS, 0L)
        val elapsed = System.currentTimeMillis() - lastDumpTs
        if (lastDumpTs > 0L && elapsed in 0 until SENSOR_SAMPLE_INTERVAL_MS) return
        if (!sensorSampling.compareAndSet(false, true)) return
        val posted = runCatching {
            mainHandler.post {
                val light = runCatching { manager.getDefaultSensor(Sensor.TYPE_LIGHT) }.getOrNull()
                val accel = runCatching { manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }.getOrNull()
                val mag = runCatching { manager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) }.getOrNull()
                val needAngle = accel != null && mag != null
                if (light == null && !needAngle) {
                    sensorSampling.set(false)
                    return@post
                }

                var wantLight = false
                var wantAngle = false
                var lightVal: String? = null
                var angleVal: String? = null
                var accelVals: FloatArray? = null
                var magVals: FloatArray? = null
                var done = false

                lateinit var listener: SensorEventListener
                lateinit var timeout: Runnable
                fun finish() {
                    if (done) return
                    done = true
                    mainHandler.removeCallbacks(timeout)
                    runCatching { manager.unregisterListener(listener) }
                    if (lightVal != null || angleVal != null) {
                        prefs.edit {
                            lightVal?.let { putString(PREF_SENSOR_LIGHT_INTENSITY, it) }
                            angleVal?.let { putString(PREF_SENSOR_DEVICE_ANGLE, it) }
                            putLong(PREF_SENSOR_LAST_DUMP_TS, System.currentTimeMillis())
                        }
                    }
                    sensorSampling.set(false)
                }

                timeout = Runnable { finish() }
                listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        when (event.sensor.type) {
                            Sensor.TYPE_LIGHT -> if (lightVal == null && event.values.isNotEmpty()) {
                                lightVal = event.values[0].toString()
                            }
                            Sensor.TYPE_ACCELEROMETER -> if (angleVal == null) accelVals = event.values.copyOf()
                            Sensor.TYPE_MAGNETIC_FIELD -> if (angleVal == null) magVals = event.values.copyOf()
                        }
                        if (angleVal == null && accelVals != null && magVals != null) {
                            val r = FloatArray(9)
                            if (SensorManager.getRotationMatrix(r, null, accelVals, magVals)) {
                                val o = FloatArray(3)
                                SensorManager.getOrientation(r, o)
                                angleVal = "${o[1]},${o[0]},${o[2]}"
                            }
                        }
                        if ((!wantLight || lightVal != null) && (!wantAngle || angleVal != null)) finish()
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }

                val ok = runCatching {
                    if (light != null) {
                        wantLight = manager.registerListener(listener, light, SensorManager.SENSOR_DELAY_UI, mainHandler)
                    }
                    if (needAngle) {
                        val aOk = manager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI, mainHandler)
                        val mOk = manager.registerListener(listener, mag, SensorManager.SENSOR_DELAY_UI, mainHandler)
                        if (aOk && mOk) {
                            wantAngle = true
                        } else {
                            if (aOk) manager.unregisterListener(listener, accel)
                            if (mOk) manager.unregisterListener(listener, mag)
                        }
                    }
                    wantLight || wantAngle
                }.getOrDefault(false)

                if (!ok) finish() else mainHandler.postDelayed(timeout, SENSOR_SAMPLE_TIMEOUT_MS)
            }
        }.getOrDefault(false)
        if (!posted) sensorSampling.set(false)
    }
}
