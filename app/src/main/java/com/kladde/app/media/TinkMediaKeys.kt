package com.kladde.app.media

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB
import com.google.crypto.tink.streamingaead.StreamingAeadConfig

internal object TinkMediaKeys {
    private val configuration =
        run {
            StreamingAeadConfig.register()
            RegistryConfiguration.get()
        }

    fun generate(): ByteArray =
        TinkProtoKeysetFormat.serializeKeyset(
            KeysetHandle.generateNew(AES256_GCM_HKDF_4KB, configuration),
            InsecureSecretKeyAccess.get(),
            configuration,
        )

    fun primitive(proto: ByteArray): StreamingAead =
        TinkProtoKeysetFormat
            .parseKeyset(proto, InsecureSecretKeyAccess.get(), configuration)
            .getPrimitive(configuration, StreamingAead::class.java)
}
