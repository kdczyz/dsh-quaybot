package com.dsh.remote.net

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 客户端 ↔ 宿主机静态身份公钥/指纹本地固定（Pinning）与撤销墓碑存储（Fail Closed）。
 *
 * 与服务端 `modules/remote/src/identity-pin-store.mjs` 语义严格一致：
 * - 首次通过账号 membership 校验后自动固定远端 `fingerprint` / `spk`；
 * - 已知设备若指纹或公钥突变，返回 [PinResult.Mismatch] 并拒连；
 * - 已撤销设备写入永久墓碑（`revoked = true`），返回 [PinResult.Revoked]。
 */
class HostIdentityPinStore(private val backingFile: File? = null) {

    @Serializable
    data class PinRecord(
        val deviceId: String,
        val fingerprint: String = "",
        val spk: String = "",
        val kid: String = "",
        val pinnedAtMs: Long = System.currentTimeMillis(),
        val revoked: Boolean = false,
        val revokedAtMs: Long = 0L,
        val revokeReason: String = "",
    )

    @Serializable
    private data class PinFile(
        val version: Int = 1,
        val pins: Map<String, PinRecord> = emptyMap(),
    )

    sealed class PinResult {
        data class Trusted(val firstUse: Boolean, val record: PinRecord) : PinResult()
        data class Mismatch(
            val reason: String,
            val code: String = "PEER_IDENTITY_MISMATCH",
            val deviceId: String = "",
            val pinnedFingerprint: String = "",
            val remoteFingerprint: String = "",
            val remoteSpk: String = "",
            val remoteKid: String = "",
        ) : PinResult()
        data class Revoked(val reason: String, val code: String = "DEVICE_REVOKED") : PinResult()
        data class Invalid(val reason: String, val code: String = "INVALID_IDENTITY") : PinResult()
    }

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val records = linkedMapOf<String, PinRecord>()

    init {
        load()
    }

    private fun load() {
        val file = backingFile ?: return
        if (!file.exists()) return
        runCatching {
            val parsed = json.decodeFromString<PinFile>(file.readText(Charsets.UTF_8))
            synchronized(lock) {
                records.clear()
                parsed.pins.forEach { (k, v) -> records[k.lowercase()] = v }
            }
        }
    }

    private fun saveLocked() {
        val file = backingFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(PinFile(pins = records.toMap())), Charsets.UTF_8)
            tmp.renameTo(file)
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun get(deviceId: String): PinRecord? = synchronized(lock) {
        records[deviceId.trim().lowercase()]
    }

    fun verifyOrPin(
        deviceId: String,
        fingerprint: String = "",
        spk: String = "",
        kid: String = "",
    ): PinResult {
        val key = deviceId.trim().lowercase()
        val fp = fingerprint.trim().lowercase()
        val pub = spk.trim()
        if (key.isEmpty()) return PinResult.Invalid("设备标识为空")
        if (fp.isEmpty() && pub.isEmpty()) return PinResult.Invalid("缺少远端身份公钥或指纹")

        synchronized(lock) {
            val existing = records[key]
            if (existing?.revoked == true) {
                return PinResult.Revoked("设备 $key 已被撤销（墓碑记录）")
            }
            if (existing == null) {
                val created = PinRecord(deviceId = key, fingerprint = fp, spk = pub, kid = kid.trim())
                records[key] = created
                saveLocked()
                return PinResult.Trusted(firstUse = true, record = created)
            }
            if (existing.fingerprint.isNotEmpty() && fp.isNotEmpty() && !constantTimeEquals(existing.fingerprint, fp)) {
                return PinResult.Mismatch(
                    reason = "设备 $key 指纹突变（固定 ${existing.fingerprint.take(12)}… ≠ 远端 ${fp.take(12)}…）",
                    deviceId = key,
                    pinnedFingerprint = existing.fingerprint,
                    remoteFingerprint = fp,
                    remoteSpk = pub,
                    remoteKid = kid.trim(),
                )
            }
            if (existing.spk.isNotEmpty() && pub.isNotEmpty() && !constantTimeEquals(existing.spk, pub)) {
                return PinResult.Mismatch(
                    reason = "设备 $key 公钥突变（拒绝静默替换身份）",
                    deviceId = key,
                    pinnedFingerprint = existing.fingerprint,
                    remoteFingerprint = fp,
                    remoteSpk = pub,
                    remoteKid = kid.trim(),
                )
            }
            val merged = existing.copy(
                fingerprint = existing.fingerprint.ifEmpty { fp },
                spk = existing.spk.ifEmpty { pub },
                kid = kid.trim().ifEmpty { existing.kid },
            )
            if (merged != existing) {
                records[key] = merged
                saveLocked()
            }
            return PinResult.Trusted(firstUse = false, record = merged)
        }
    }

    /**
     * 用户确认后显式重新固定设备身份指纹/公钥（如宿主机重装或历史轮换）。
     * 已撤销墓碑记录（revoked=true）绝不允许通过 repin 覆盖。
     */
    fun repin(
        deviceId: String,
        fingerprint: String = "",
        spk: String = "",
        kid: String = "",
    ): PinResult {
        val key = deviceId.trim().lowercase()
        val fp = fingerprint.trim().lowercase()
        val pub = spk.trim()
        if (key.isEmpty()) return PinResult.Invalid("设备标识为空")
        if (fp.isEmpty() && pub.isEmpty()) return PinResult.Invalid("缺少新的远端身份公钥或指纹")
        synchronized(lock) {
            val existing = records[key]
            if (existing?.revoked == true) {
                return PinResult.Revoked("设备 $key 已被撤销（墓碑记录），禁止重新信任")
            }
            val updated = PinRecord(
                deviceId = key,
                fingerprint = fp,
                spk = pub,
                kid = kid.trim(),
                pinnedAtMs = System.currentTimeMillis(),
            )
            records[key] = updated
            saveLocked()
            return PinResult.Trusted(firstUse = false, record = updated)
        }
    }

    /** 清除非撤销设备的固定记录，下次连接重新执行 TOFU 首次固定。 */
    fun clearPin(deviceId: String): Boolean {
        val key = deviceId.trim().lowercase()
        if (key.isEmpty()) return false
        synchronized(lock) {
            val existing = records[key] ?: return false
            if (existing.revoked) return false
            records.remove(key)
            saveLocked()
            return true
        }
    }

    fun revoke(deviceId: String, reason: String = "manual"): PinRecord? {
        val key = deviceId.trim().lowercase()
        if (key.isEmpty()) return null
        synchronized(lock) {
            val existing = records[key] ?: PinRecord(deviceId = key)
            val updated = existing.copy(
                revoked = true,
                revokedAtMs = System.currentTimeMillis(),
                revokeReason = reason,
            )
            records[key] = updated
            saveLocked()
            return updated
        }
    }

    companion object {
        fun forContext(context: Context): HostIdentityPinStore =
            HostIdentityPinStore(File(context.noBackupFilesDir, "quay_identity_pins_v1.json"))
    }
}
