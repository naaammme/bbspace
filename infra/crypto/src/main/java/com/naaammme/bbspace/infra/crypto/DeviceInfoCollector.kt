package com.naaammme.bbspace.infra.crypto

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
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
import java.util.Locale
import java.util.UUID
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

class DeviceInfoCollector(context: Context, private val deviceIdentity: DeviceIdentity) {
    @SuppressLint("SdCardPath", "PrivateApi")
    companion object {
        private const val BILI_FILES_PATH = "/data/user/0/tv.danmaku.bili/files"
        private const val DEFAULT_OAID = "00000000-0000-0000-0000-000000000000"

        private val systemPropertiesGetMethod by lazy {
            runCatching {
                Class.forName("android.os.SystemProperties")
                    .getMethod("get", String::class.java, String::class.java)
            }.getOrNull()
        }

        private val cachedRoSerialNo by lazy {
            readSystemProp("ro.serialno").ifEmpty { Build.UNKNOWN }
        }

        private val cachedUiVersion by lazy {
            readUiVersion()
        }

        private fun readUiVersion(): String {
            val brand = Build.BRAND.orEmpty().lowercase(Locale.ROOT)
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
            fun matches(vararg names: String) = names.any { it in brand || it in manufacturer }

            val propKey = when {
                matches("huawei") -> "ro.build.version.emui"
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
            val parsed = if (propKey == "ro.build.version.emui" && '_' in raw) {
                raw.substringAfter('_').substringBefore('_')
            } else {
                raw
            }
            if (parsed.isNotEmpty() && parsed != Build.UNKNOWN) return parsed
            return Build.DISPLAY.orEmpty().lowercase(Locale.ROOT).ifEmpty { Build.UNKNOWN }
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

    private data class Sensors(
        val names: String,
        val infoList: List<AndroidDeviceInfoOuterClass.SensorInfo>
    )

    private data class Snapshot(
        val battery: Battery,
        val brightness: Int,
        val totalMem: Long,
        val freeMem: Long,
        val totalSpace: Long,
        val freeStorage: Long,
        val sensorList: String,
        val sensorInfoList: List<AndroidDeviceInfoOuterClass.SensorInfo>,
        val cpuFreq: Long,
        val cpuModel: String,
        val cpuVendor: String,
        val language: String,
        val countryIso: String,
        val systemVolume: Int,
        val gpsSensor: Long,
        val speedSensor: Long,
        val linearSpeedSensor: Long,
        val gyroscopeSensor: Long,
        val biometrics: List<String>,
        val lightIntensity: String,
        val deviceAngles: List<Float>,
        val uid: String,
        val lastDumpTs: Long
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(DEVICE_INFO_CACHE, Context.MODE_PRIVATE)
    private val displayMetrics = appContext.resources.displayMetrics
    private val sensorManager = appContext.getSystemService<SensorManager>()!!

    fun collect(mid: Long = 0): AndroidDeviceInfoOuterClass.AndroidDeviceInfo {
        val snapshot = snapshot()
        return AndroidDeviceInfoOuterClass.AndroidDeviceInfo.newBuilder().apply {
            sdkver = "0.2.4"
            appId = BiliConstants.APP_ID.toString()
            appVersion = BiliConstants.VERSION
            appVersionCode = BiliConstants.BUILD_STR
            if (mid > 0) {
                this.mid = mid.toString()
            }
            chid = BiliConstants.CHANNEL
            fts = deviceIdentity.firstRunTimeSeconds
            buvidLocal = deviceIdentity.fp
            first = 0
            proc = "tv.danmaku.bili"
            net = ""
            band = Build.getRadioVersion() ?: ""

            osver = deviceIdentity.osVer
            t = System.currentTimeMillis()
            cpuCount = Runtime.getRuntime().availableProcessors()
            model = deviceIdentity.model
            brand = deviceIdentity.brand
            screen = "${displayMetrics.widthPixels},${displayMetrics.heightPixels},${displayMetrics.densityDpi}"
            cpuModel = snapshot.cpuModel
            btmac = ""
            boot = SystemClock.elapsedRealtime()
            emu = "000"
            oid = "46000"
            network = "WIFI"
            mem = snapshot.totalMem
            sensor = snapshot.sensorList
            cpuFreq = snapshot.cpuFreq
            cpuVendor = snapshot.cpuVendor
            sim = ""
            brightness = snapshot.brightness

            putProps("ro.build.date.utc", buildDateUtc())
            putProps("ro.product.device", deviceIdentity.device)
            putProps("ro.serialno", cachedRoSerialNo)
            putProps("ro.build.fingerprint", deviceIdentity.buildFingerprint)
            putProps("ro.product.manufacturer", deviceIdentity.manufacturer)
            putProps("ro.build.display.id", deviceIdentity.buildId)

            wifimac = ""
            mac = deviceIdentity.mac
            adid = deviceIdentity.androidId
            os = BiliConstants.PLATFORM
            imei = ""
            cell = ""
            imsi = ""
            iccid = ""
            camcnt = 0
            campx = ""
            totalSpace = snapshot.totalSpace
            axposed = "false"
            maps = ""
            files = BILI_FILES_PATH
            virtual = "0"
            virtualproc = "[]"
            gadid = ""
            glimit = ""
            apps = "[]"
            guid = readGuid()
            uid = snapshot.uid
            root = 0
            camzoom = ""
            camlight = ""
            oaid = DEFAULT_OAID
            udid = deviceIdentity.androidId
            vaid = ""
            aaid = ""

            androidapp20 = "[]"
            androidappcnt = 0
            androidsysapp20 = "[]"
            this.battery = snapshot.battery.capacity
            batteryState = snapshot.battery.state
            bssid = ""
            buildId = deviceIdentity.buildId
            countryIso = snapshot.countryIso
            freeMemory = snapshot.freeMem
            fstorage = snapshot.freeStorage.toString()
            kernelVersion = System.getProperty("os.version") ?: ""
            languages = snapshot.language
            ssid = ""
            systemvolume = snapshot.systemVolume
            wifimaclist = ""
            memory = snapshot.totalMem
            strBattery = snapshot.battery.capacity.toString()
            isRoot = false
            strBrightness = snapshot.brightness.toString()
            strAppId = BiliConstants.APP_ID.toString()
            ip = ""
            userAgent = ""
            lightIntensity = snapshot.lightIntensity

            snapshot.deviceAngles.forEach(::addDeviceAngle)

            gpsSensor = snapshot.gpsSensor
            speedSensor = snapshot.speedSensor
            linearSpeedSensor = snapshot.linearSpeedSensor
            gyroscopeSensor = snapshot.gyroscopeSensor
            biometric = if (snapshot.biometrics.isNotEmpty()) 1L else 0L
            snapshot.biometrics.forEach(::addBiometrics)
            lastDumpTs = snapshot.lastDumpTs
            location = ""
            country = ""
            city = ""
            dataActivityState = 0
            dataConnectState = 0
            dataNetworkType = 0
            voiceNetworkType = 0
            voiceServiceState = 0
            usbConnected = 0
            adbEnabled = readAdbEnabled()
            uiVersion = cachedUiVersion
            addAllSensorsInfo(snapshot.sensorInfoList)

            drmid = DeviceIdentity.getDrmId()
            batteryPresent = snapshot.battery.present
            batteryTechnology = snapshot.battery.technology
            batteryTemperature = snapshot.battery.temperature
            batteryVoltage = snapshot.battery.voltage
            batteryPlugged = snapshot.battery.plugged
            batteryHealth = snapshot.battery.health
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

    fun buildLoginDeviceMetaJson(mid: Long = 0, guestId: String? = null): String {
        val info = collect(mid)
        return JSONObject().apply {
            put("sdkver", info.sdkver)
            put("app_id", info.appId)
            put("app_version", info.appVersion)
            put("app_version_code", info.appVersionCode)
            if (info.mid.isNotEmpty()) put("mid", info.mid)
            put("chid", info.chid)
            put("fts", info.fts)
            put("buvid_local", info.buvidLocal)
            put("first", info.first)
            put("proc", info.proc)
            put("net", info.net)
            put("band", info.band)
            put("osver", info.osver)
            put("t", info.t)
            put("cpuCount", info.cpuCount)
            put("model", info.model)
            put("brand", info.brand)
            put("screen", info.screen)
            put("cpuModel", info.cpuModel)
            put("btmac", info.btmac)
            put("boot", info.boot)
            put("emu", info.emu)
            put("oid", info.oid)
            put("network", info.network)
            put("mem", info.mem)
            put("sensor", info.sensor)
            put("cpuFreq", info.cpuFreq)
            put("cpuVendor", info.cpuVendor)
            put("sim", info.sim)
            put("brightness", info.brightness)
            put("wifimac", info.wifimac)
            put("adid", info.adid)
            put("os", info.os)
            put("imei", info.imei)
            put("cell", info.cell)
            put("imsi", info.imsi)
            put("iccid", info.iccid)
            put("camcnt", info.camcnt)
            put("campx", info.campx)
            put("totalSpace", info.totalSpace)
            put("axposed", info.axposed)
            put("maps", info.maps)
            put("files", info.files)
            put("virtual", info.virtual)
            put("virtualproc", info.virtualproc)
            put("gadid", info.gadid)
            put("glimit", info.glimit)
            put("apps", info.apps)
            put("guid", info.guid)
            put("uid", info.uid)
            put("root", info.root)
            put("camzoom", info.camzoom)
            put("camlight", info.camlight)
            put("oaid", info.oaid)
            put("udid", info.udid)
            put("vaid", info.vaid)
            put("aaid", info.aaid)
            put("androidapp20", info.androidapp20)
            put("androidappcnt", info.androidappcnt)
            put("androidsysapp20", info.androidsysapp20)
            put("battery", info.battery)
            put("batteryState", info.batteryState)
            put("bssid", info.bssid)
            put("build_id", info.buildId)
            put("countryIso", info.countryIso)
            put("free_memory", info.freeMemory)
            put("fstorage", info.fstorage)
            put("kernel_version", info.kernelVersion)
            put("languages", info.languages)
            put("mac", info.mac)
            put("ssid", info.ssid)
            put("systemvolume", info.systemvolume)
            put("wifimaclist", info.wifimaclist)
            put("memory", info.memory)
            put("str_battery", info.strBattery)
            put("is_root", info.isRoot)
            put("str_brightness", info.strBrightness)
            put("str_app_id", info.strAppId)
            put("ip", info.ip)
            put("user_agent", info.userAgent)
            put("light_intensity", info.lightIntensity)
            put("device_angle", JSONArray().apply {
                info.deviceAngleList.forEach { put(it) }
            })
            put("gps_sensor", info.gpsSensor)
            put("speed_sensor", info.speedSensor)
            put("linear_speed_sensor", info.linearSpeedSensor)
            put("gyroscope_sensor", info.gyroscopeSensor)
            put("biometric", info.biometric)
            put("biometrics", JSONArray().apply {
                info.biometricsList.forEach { put(it) }
            })
            put("last_dump_ts", info.lastDumpTs)
            put("location", info.location)
            put("country", info.country)
            put("city", info.city)
            put("data_activity_state", info.dataActivityState)
            put("data_connect_state", info.dataConnectState)
            put("data_network_type", info.dataNetworkType)
            put("voice_network_type", info.voiceNetworkType)
            put("voice_service_state", info.voiceServiceState)
            put("usb_connected", info.usbConnected)
            put("adb_enabled", info.adbEnabled)
            put("ui_version", info.uiVersion)
            put("drmid", info.drmid)
            put("battery_present", info.batteryPresent)
            put("battery_technology", info.batteryTechnology)
            put("battery_temperature", info.batteryTemperature)
            put("battery_voltage", info.batteryVoltage)
            put("battery_plugged", info.batteryPlugged)
            put("battery_health", info.batteryHealth)
            put("props", JSONObject(info.propsMap))
            put("sys", JSONObject().apply {
                put("fingerprint", Build.FINGERPRINT)
                put("device", Build.DEVICE)
                put("display", Build.DISPLAY)
                put("manufacturer", Build.MANUFACTURER)
                put("hardware", Build.HARDWARE)
                put("product", Build.PRODUCT)
                put("cpu_model_name", info.cpuModel)
                put("cpu_abi_list", Build.SUPPORTED_ABIS.joinToString(","))
            })
            if (guestId != null) {
                val buvid = deviceIdentity.buvid
                put("buvid_local", buvid)
                put("buvid", buvid)
                put("guest_id", guestId)
                val userAgent = UserAgentBuilder.buildRestfulUserAgent(deviceIdentity.model, deviceIdentity.osVer)
                put("user_agent", userAgent)
                put("ts", System.currentTimeMillis())
                val appInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                put("app_install_time", appInfo.firstInstallTime.toString())
                put("free_memory", info.freeMemory.toString())
                val storage = runCatching { StatFs(Environment.getExternalStorageDirectory().path) }.getOrNull()
                put("totalSpace", storage?.totalBytes ?: 0L)
                put("fstorage", storage?.availableBytes ?: 0L)
                put("countryIso", appContext.getSystemService<TelephonyManager>()?.simCountryIso.orEmpty())
            }
        }.toString()
    }

    private fun snapshot(): Snapshot {
        val battery = readBattery()
        val sensors = readSensors()
        val (language, countryIso) = readLocale()
        return Snapshot(
            battery = battery,
            brightness = readBrightness(),
            totalMem = readTotalMem(),
            freeMem = readFreeMem(),
            totalSpace = readTotalSpace(),
            freeStorage = readFreeStorage(),
            sensorList = sensors.names,
            sensorInfoList = sensors.infoList,
            cpuFreq = readCpuMaxFreq(),
            cpuModel = readCpuModel(),
            cpuVendor = readCpuVendor(),
            language = language,
            countryIso = countryIso,
            systemVolume = readSystemVolume(),
            gpsSensor = readGpsSensor(),
            speedSensor = hasSensor(Sensor.TYPE_ACCELEROMETER),
            linearSpeedSensor = hasSensor(Sensor.TYPE_LINEAR_ACCELERATION),
            gyroscopeSensor = hasSensor(Sensor.TYPE_GYROSCOPE),
            biometrics = readBiometrics(),
            lightIntensity = readLightIntensity(),
            deviceAngles = listOf(
                Random.nextDouble(-180.0, 180.0).toFloat(),
                Random.nextDouble(-180.0, 180.0).toFloat(),
                Random.nextDouble(-180.0, 180.0).toFloat()
            ),
            uid = Process.myUid().toString(),
            lastDumpTs = readLastDumpTs()
        )
    }

    private fun readBrightness(): Int {
        return runCatching {
            Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 125)
        }.getOrDefault(125)
    }

    private fun readLocale(): Pair<String, String> {
        val locale = Locale.getDefault()
        return locale.language to locale.country
    }

    private fun readSystemVolume(): Int {
        return runCatching {
            appContext.getSystemService<AudioManager>()
                ?.getStreamVolume(AudioManager.STREAM_SYSTEM)
                ?: 0
        }.getOrDefault(0)
    }

    private fun readGpsSensor(): Long {
        return runCatching {
            val providers = appContext.getSystemService<LocationManager>()?.allProviders ?: return -1L
            if (providers.any { it.contains("gps", ignoreCase = true) }) 1L else 0L
        }.getOrDefault(-1L)
    }

    private fun hasSensor(type: Int): Long {
        return runCatching {
            if (sensorManager.getDefaultSensor(type) != null) 1L else 0L
        }.getOrDefault(-1L)
    }

    private fun readBiometrics(): List<String> {
        val pm = appContext.packageManager
        return buildList {
            if (pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) add("touchid")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (pm.hasSystemFeature(PackageManager.FEATURE_FACE)) add("faceid")
                if (pm.hasSystemFeature(PackageManager.FEATURE_IRIS)) add("irisid")
            }
        }
    }

    private fun buildDateUtc(): String {
        return Build.TIME.takeIf { it > 0L }?.div(1000)?.toString().orEmpty()
    }

    private fun readBattery(): Battery {
        val intent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val capacity = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
        val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val voltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val status = intent?.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_DISCHARGING
        ) ?: BatteryManager.BATTERY_STATUS_DISCHARGING
        val state = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "BATTERY_STATUS_CHARGING"
            BatteryManager.BATTERY_STATUS_FULL -> "BATTERY_STATUS_FULL"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "BATTERY_STATUS_NOT_CHARGING"
            else -> "BATTERY_STATUS_DISCHARGING"
        }
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val present = intent?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) ?: true
        val technology = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "Li-ion"
        val health = intent?.getIntExtra(
            BatteryManager.EXTRA_HEALTH,
            BatteryManager.BATTERY_HEALTH_GOOD
        ) ?: BatteryManager.BATTERY_HEALTH_GOOD

        return Battery(
            capacity = capacity,
            state = state,
            present = present,
            technology = technology,
            temperature = rawTemp,
            voltage = voltage,
            plugged = plugged,
            health = health
        )
    }

    private fun readTotalSpace(): Long {
        return runCatching {
            StatFs(Environment.getDataDirectory().path).let {
                it.blockCountLong * it.blockSizeLong
            }
        }.getOrDefault(32_000_000_000L)
    }

    private fun readFreeStorage(): Long {
        return runCatching {
            StatFs(Environment.getDataDirectory().path).let {
                it.availableBlocksLong * it.blockSizeLong
            }
        }.getOrDefault(16_000_000_000L)
    }

    private fun readTotalMem(): Long {
        return runCatching {
            val memInfo = android.app.ActivityManager.MemoryInfo()
            (appContext.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
                .getMemoryInfo(memInfo)
            memInfo.totalMem
        }.getOrDefault(Runtime.getRuntime().maxMemory())
    }

    private fun readFreeMem(): Long {
        return runCatching {
            val memInfo = android.app.ActivityManager.MemoryInfo()
            (appContext.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
                .getMemoryInfo(memInfo)
            memInfo.availMem
        }.getOrDefault(Runtime.getRuntime().maxMemory() / 2)
    }

    private fun readSensors(): Sensors {
        return runCatching {
            val sensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
            Sensors(
                names = sensors.map { sensor -> "\"${sensor.name}-${sensor.vendor}\"" }.toString(),
                infoList = sensors.map { sensor ->
                    AndroidDeviceInfoOuterClass.SensorInfo.newBuilder().apply {
                        name = sensor.name
                        vendor = sensor.vendor
                        version = sensor.version
                        type = sensor.type
                        maxRange = sensor.maximumRange
                        resolution = sensor.resolution
                        power = sensor.power
                        minDelay = sensor.minDelay
                    }.build()
                }
            )
        }.getOrDefault(Sensors("[\"accelerometer\", \"gyroscope\", \"magnetometer\"]", emptyList()))
    }

    private fun readCpuMaxFreq(): Long {
        return runCatching {
            java.io.File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq")
                .readText().trim().toLong()
        }.getOrDefault(2450000L)
    }

    private fun readCpuModel(): String {
        return runCatching {
            java.io.File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { "model name" in it }
                    ?.substringAfter(": ")
                    ?.trim()
                    ?: ""
            }
        }.getOrDefault("")
    }

    private fun readCpuVendor(): String {
        val abis = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
        return when {
            abis.contains("arm64", ignoreCase = true) || abis.contains("aarch64", ignoreCase = true) -> "ARM"
            abis.contains("x86_64", ignoreCase = true) || abis.contains("x86", ignoreCase = true) -> "Intel"
            else -> "ARM"
        }
    }

    private fun readAdbEnabled(): Int {
        return if (Settings.Global.getInt(appContext.contentResolver, Settings.Global.ADB_ENABLED, 0) != 0) 1 else 0
    }

    private fun readGuid(): String {
        return prefs.getString("guid", null)
            ?: UUID.randomUUID().toString().also { prefs.edit { putString("guid", it) } }
    }

    private fun readLastDumpTs(): Long {
        if (prefs.contains("last_dump_ts")) return prefs.getLong("last_dump_ts", 0)
        return System.currentTimeMillis().also { prefs.edit { putLong("last_dump_ts", it) } }
    }

    private fun readLightIntensity(): String {
        val value = if (prefs.contains("light_intensity")) {
            java.lang.Double.longBitsToDouble(prefs.getLong("light_intensity", 0))
        } else {
            Random.nextDouble(50.0, 600.0).also {
                prefs.edit { putLong("light_intensity", java.lang.Double.doubleToRawLongBits(it)) }
            }
        }
        return "%.3f".format(value)
    }
}
