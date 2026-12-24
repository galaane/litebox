package com.galaane.litebox.core.database

import app.cash.sqldelight.ColumnAdapter
import com.galaane.litebox.core.database.blocker.BlockList as DbBlockList
import com.galaane.litebox.core.database.litebox.Endpoint as DbEndpoint
import com.galaane.litebox.core.database.litebox.LiteApp as DbLiteApp
import com.galaane.litebox.core.database.litebox.LiteAppUserScript as DbLiteAppUserScript
import com.galaane.litebox.core.database.litebox.SandboxPolicy as DbSandboxPolicy
import com.galaane.litebox.core.database.litebox.UserAgentPreset as DbUserAgentPreset
import com.galaane.litebox.core.model.BlockListSource
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.ProxyScheme
import com.galaane.litebox.core.model.UserAgentSource
import com.galaane.litebox.core.model.UserScriptRef
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Shared JSON codec and SQLDelight `ColumnAdapter` factories for all LiteBox databases. */
internal object DatabaseAdapters {
    @OptIn(ExperimentalSerializationApi::class)
    val dbJson: Json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        isLenient = true
        decodeEnumsCaseInsensitive = true
        encodeDefaults = false
    }

    val liteAppAdapter: DbLiteApp.Adapter by lazy {
        DbLiteApp.Adapter(
            settingsAdapter = jsonColumnAdapter(CoreWebViewSettings.serializer()),
            permissionsAdapter = jsonColumnAdapter(Permissions.serializer()),
        )
    }

    val endpointAdapter: DbEndpoint.Adapter by lazy {
        DbEndpoint.Adapter(
            roleAdapter = caseInsensitiveEnumAdapter(),
        )
    }

    val liteAppUserScriptAdapter: DbLiteAppUserScript.Adapter by lazy {
        DbLiteAppUserScript.Adapter(
            userScriptFileAdapter = jsonColumnAdapter(UserScriptRef.serializer()),
        )
    }

    val userAgentPresetAdapter: DbUserAgentPreset.Adapter by lazy {
        DbUserAgentPreset.Adapter(
            sourceAdapter = caseInsensitiveEnumAdapter<UserAgentSource>(),
        )
    }

    val blockListAdapter: DbBlockList.Adapter by lazy {
        DbBlockList.Adapter(
            sourceAdapter = caseInsensitiveEnumAdapter<BlockListSource>(),
        )
    }

    private val stringListSerializer = ListSerializer(String.serializer())

    val sandboxPolicyAdapter: DbSandboxPolicy.Adapter by lazy {
        DbSandboxPolicy.Adapter(
            proxySchemeAdapter = caseInsensitiveEnumAdapter<ProxyScheme>(fallback = ProxyScheme.HTTP),
            proxyBypassRulesAdapter = stringListColumnAdapter,
            outboundModeAdapter = caseInsensitiveEnumAdapter<OutboundContainmentMode>(
                fallback = OutboundContainmentMode.ALLOW_ALL,
            ),
        )
    }

    private val stringListColumnAdapter: ColumnAdapter<List<String>, String> =
        object : ColumnAdapter<List<String>, String> {
            override fun decode(databaseValue: String): List<String> {
                if (databaseValue.isBlank()) return emptyList()
                return try {
                    dbJson.decodeFromString(stringListSerializer, databaseValue)
                } catch (_: SerializationException) {
                    emptyList()
                } catch (_: IllegalArgumentException) {
                    emptyList()
                }
            }

            override fun encode(value: List<String>): String =
                dbJson.encodeToString(stringListSerializer, value)
        }

    private fun <T : Any> jsonColumnAdapter(serializer: KSerializer<T>): ColumnAdapter<T, String> =
        object : ColumnAdapter<T, String> {
            override fun decode(databaseValue: String): T =
                dbJson.decodeFromString(serializer, databaseValue)

            override fun encode(value: T): String =
                dbJson.encodeToString(serializer, value)
        }

    private inline fun <reified E : Enum<E>> caseInsensitiveEnumAdapter(
        fallback: E? = null,
    ): ColumnAdapter<E, String> =
        object : ColumnAdapter<E, String> {
            private val entries = enumValues<E>()

            override fun decode(databaseValue: String): E =
                entries.firstOrNull { it.name.equals(databaseValue.trim(), ignoreCase = true) }
                    ?: fallback
                    ?: throw IllegalArgumentException(
                        "Unknown ${E::class.simpleName} database value: '$databaseValue'"
                    )

            override fun encode(value: E): String = value.name
        }
}
