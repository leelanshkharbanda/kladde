package com.kladde.app.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreSpi
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration

class KeyWrapperTest {
    private class UnrecoverableKeyStoreSpi : KeyStoreSpi() {
        override fun engineGetKey(
            alias: String?,
            password: CharArray?,
        ): Key = throw UnrecoverableKeyException("key lost")

        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null

        override fun engineGetCertificate(alias: String?): Certificate? = null

        override fun engineGetCreationDate(alias: String?): Date? = null

        override fun engineSetKeyEntry(
            alias: String?,
            key: Key?,
            password: CharArray?,
            chain: Array<out Certificate>?,
        ) = Unit

        override fun engineSetKeyEntry(
            alias: String?,
            key: ByteArray?,
            chain: Array<out Certificate>?,
        ) = Unit

        override fun engineSetCertificateEntry(
            alias: String?,
            cert: Certificate?,
        ) = Unit

        override fun engineDeleteEntry(alias: String?) = Unit

        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()

        override fun engineContainsAlias(alias: String?): Boolean = true

        override fun engineSize(): Int = 1

        override fun engineIsKeyEntry(alias: String?): Boolean = true

        override fun engineIsCertificateEntry(alias: String?): Boolean = false

        override fun engineGetCertificateAlias(cert: Certificate?): String? = null

        override fun engineStore(
            stream: OutputStream?,
            password: CharArray?,
        ) = Unit

        override fun engineLoad(
            stream: InputStream?,
            password: CharArray?,
        ) = Unit
    }

    private fun wrapper(): AndroidKeystoreKeyWrapper {
        val keyStore = object : KeyStore(UnrecoverableKeyStoreSpi(), null, "Test") {}.apply { load(null) }
        return AndroidKeystoreKeyWrapper(keyStoreProvider = { keyStore })
    }

    @Test
    fun wrapAndUnwrapMapUnrecoverableKeyExceptionToKeyInvalidatedException() {
        val subject = wrapper()
        val wrapError =
            assertThrows(KeyInvalidatedException::class.java) {
                subject.wrap("kladde_vault_wrap_test", byteArrayOf(1, 2, 3))
            }
        assertTrue(wrapError.cause is UnrecoverableKeyException)
        assertEquals("key lost", wrapError.cause?.message)

        val unwrapError =
            assertThrows(KeyInvalidatedException::class.java) {
                subject.unwrap("kladde_vault_wrap_test", WrappedSecret("AA==", "AA=="))
            }
        assertTrue(unwrapError.cause is UnrecoverableKeyException)
        assertEquals("key lost", unwrapError.cause?.message)
    }
}
