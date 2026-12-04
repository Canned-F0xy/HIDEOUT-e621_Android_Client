package com.CannedF0xy.hideout.vpn

import android.content.Context
import android.content.Intent
import com.CannedF0xy.hideout.data.AppPreferences
import com.CannedF0xy.hideout.network.MullvadNetwork
import com.CannedF0xy.hideout.network.MullvadRelay
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

sealed class MullvadResult {
    object Success : MullvadResult()
    data class InvalidNumber(val digits: Int) : MullvadResult()
    object InvalidAccount : MullvadResult()
    object TooManyDevices : MullvadResult()
    object AccountExpired : MullvadResult()
    object Network : MullvadResult()
    object NoRelay : MullvadResult()
    data class Failed(val message: String?) : MullvadResult()
}

object MullvadAccountInput {
    const val LENGTH = 16

    fun normalize(input: String): String {
        val builder = StringBuilder()
        for (ch in input) {
            val digit = Character.digit(ch, 10)
            if (digit >= 0) builder.append(('0'.code + digit).toChar())
        }
        return builder.toString()
    }
}

private val tunnelAddressRegex = Regex("""^[0-9a-fA-F:/.,]+$""")

private fun classifyMullvadMessage(message: String?): MullvadResult {
    val lower = message?.lowercase().orEmpty()
    return when {
        "too many" in lower || "max" in lower && "key" in lower -> MullvadResult.TooManyDevices
        "expired" in lower || "no time" in lower -> MullvadResult.AccountExpired
        "invalid" in lower || "not found" in lower || "account" in lower -> MullvadResult.InvalidAccount
        else -> MullvadResult.Failed(message?.take(200))
    }
}

private fun JsonElement?.stringOrNull(name: String): String? =
    this?.takeIf { it.isJsonObject }?.asJsonObject?.get(name)?.takeIf { it.isJsonPrimitive }?.asString

private fun JsonElement?.boolOr(name: String, default: Boolean): Boolean =
    this?.takeIf { it.isJsonObject }?.asJsonObject?.get(name)?.takeIf { it.isJsonPrimitive }?.let {
        runCatching { it.asBoolean }.getOrNull()
    } ?: default

@Suppress("DEPRECATION")
internal fun parseMullvadRelays(body: String): List<MullvadRelay> {
    val root = JsonParser().parse(body)
    val relays = mutableListOf<MullvadRelay>()
    if (root.isJsonArray) {
        root.asJsonArray.forEach { item ->
            val hostname = item.stringOrNull("hostname") ?: return@forEach
            val ip = item.stringOrNull("ipv4_addr_in") ?: return@forEach
            val key = item.stringOrNull("pubkey") ?: item.stringOrNull("public_key") ?: return@forEach
            relays += MullvadRelay(hostname, item.stringOrNull("country_code").orEmpty().lowercase(), item.boolOr("active", true), ip, key)
        }
    } else if (root.isJsonObject) {
        root.asJsonObject.getAsJsonArray("countries")?.forEach { country ->
            val code = country.stringOrNull("code").orEmpty().lowercase()
            country.asJsonObject.getAsJsonArray("cities")?.forEach { city ->
                city.asJsonObject.getAsJsonArray("relays")?.forEach { relay ->
                    val hostname = relay.stringOrNull("hostname") ?: return@forEach
                    val ip = relay.stringOrNull("ipv4_addr_in") ?: return@forEach
                    val key = relay.stringOrNull("public_key") ?: relay.stringOrNull("pubkey") ?: return@forEach
                    val countryCode = code.ifBlank { hostname.substringBefore('-').lowercase() }
                    relays += MullvadRelay(hostname, countryCode, relay.boolOr("active", true), ip, key)
                }
            }
        }
    }
    return relays
}

private suspend fun fetchRelays(): List<MullvadRelay> {
    val attempts = listOf(
        suspend { MullvadNetwork.api.getRelaysV1() },
        suspend { MullvadNetwork.api.getRelaysLegacy() }
    )
    for (attempt in attempts) {
        val relays = runCatching {
            val response = attempt()
            if (!response.isSuccessful) emptyList() else parseMullvadRelays(response.body()?.string().orEmpty())
        }.getOrDefault(emptyList())
        if (relays.isNotEmpty()) return relays
    }
    return emptyList()
}

suspend fun autoConnectMullvad(
    accountNumber: String,
    context: Context,
    appPrefs: AppPreferences
): MullvadResult {
    return withContext(Dispatchers.IO) {
        val cleanAccount = MullvadAccountInput.normalize(accountNumber)
        if (cleanAccount.length != MullvadAccountInput.LENGTH) {
            return@withContext MullvadResult.InvalidNumber(cleanAccount.length)
        }
        try {
            val keyPair = KeyPair()
            val privKey = keyPair.privateKey.toBase64()
            val pubKey = keyPair.publicKey.toBase64()

            val response = MullvadNetwork.api.registerKey(cleanAccount, pubKey)
            val bodyText = (if (response.isSuccessful) response.body()?.string() else response.errorBody()?.string())?.trim().orEmpty()

            if (!response.isSuccessful || !tunnelAddressRegex.matches(bodyText)) {
                return@withContext classifyMullvadMessage(bodyText.ifBlank { "HTTP ${response.code()}" })
            }
            appPrefs.setMullvadKeys(privKey, pubKey)

            val relays = fetchRelays()
            val targetServer = relays.firstOrNull { it.country_code == "jp" && it.active }
                ?: relays.firstOrNull { it.active }
                ?: return@withContext MullvadResult.NoRelay

            val configText = """
                [Interface]
                PrivateKey = $privKey
                Address = $bodyText
                DNS = 10.64.0.1

                [Peer]
                PublicKey = ${targetServer.pubkey}
                Endpoint = ${targetServer.ipv4_addr_in}:51820
                AllowedIPs = 0.0.0.0/0
            """.trimIndent()

            appPrefs.setVpnConfig(configText)

            val config = Config.parse(configText.byteInputStream(Charsets.UTF_8))
            val backend = VpnManager.getBackend(context)

            backend.setState(VpnManager.tunnel, Tunnel.State.UP, config)
            context.startService(Intent(context, VpnCleanupService::class.java))

            MullvadResult.Success
        } catch (e: IOException) {
            MullvadResult.Network
        } catch (e: Exception) {
            MullvadResult.Failed(e.localizedMessage)
        }
    }
}
