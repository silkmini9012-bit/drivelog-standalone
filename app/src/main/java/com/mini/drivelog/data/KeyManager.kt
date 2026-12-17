package com.mini.drivelog.data

import android.util.Base64
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec

/**
 * Tesla Fleet API용 EC prime256v1(secp256r1) 키쌍 생성.
 * 공개키는 도메인의 /.well-known/appspecific/com.tesla.3p.public-key.pem 에 올려야 하고,
 * 개인키는 기기 안에만 보관한다(현재 앱은 명령 전송을 하지 않으므로 개인키를 실제로 쓰지는 않지만,
 * 나중에 가상키/명령 기능을 붙일 때를 위해 보관한다).
 */
object KeyManager {

    data class KeyPairPem(val publicKeyPem: String, val privateKeyPem: String)

    fun generate(): KeyPairPem {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val keyPair = generator.generateKeyPair()
        // public.encoded = X.509 SubjectPublicKeyInfo DER, private.encoded = PKCS#8 DER
        val publicPem = toPem("PUBLIC KEY", keyPair.public.encoded)
        val privatePem = toPem("PRIVATE KEY", keyPair.private.encoded)
        return KeyPairPem(publicPem, privatePem)
    }

    private fun toPem(label: String, der: ByteArray): String {
        val b64 = Base64.encodeToString(der, Base64.NO_WRAP)
        val body = b64.chunked(64).joinToString("\n")
        return "-----BEGIN $label-----\n$body\n-----END $label-----\n"
    }

    /** PEM 비교용 정규화: 공백/줄바꿈 차이를 무시한다. */
    fun normalizePem(pem: String): String =
        pem.replace(Regex("\\s+"), "").trim()
}
