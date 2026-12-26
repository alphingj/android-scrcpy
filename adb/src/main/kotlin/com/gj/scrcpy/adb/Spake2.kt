package com.gj.scrcpy.adb

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * BoringSSL-compatible SPAKE2 over Ed25519 for Android wireless-debugging
 * pairing. Ported from the Apache-2.0 reference implementation in
 * /tmp/opencode/wifi/Spake2.java (see NOTICE.md).
 *
 * Client = Alice ("adb pair client"), server = Bob ("adb pair server").
 */
class Spake2 private constructor(
    private val role: Int,
    private val myName: ByteArray,
    private val theirName: ByteArray,
) {
    private var privateKey: BigInteger? = null
    private var passwordScalar: BigInteger? = null
    private var passwordHash: ByteArray? = null
    private var myMsg: ByteArray? = null
    private var state = 0

    /** Generates our 32-byte SPAKE2 message and stores password scalar/hash. */
    fun generateMsg(password: ByteArray): ByteArray {
        val rnd = ByteArray(64)
        SecureRandom().nextBytes(rnd)
        return generateMsgWithRandom(password, rnd)
    }

    fun generateMsgWithRandom(password: ByteArray, rnd64: ByteArray): ByteArray {
        check(state == 0) { "state" }
        require(rnd64.size >= 64) { "random input must be at least 64 bytes" }
        val priv = scReduce(rnd64.copyOf(64)).shiftLeft(3)
        privateKey = priv
        val pwdHash = sha512(password)
        passwordHash = pwdHash
        var scalar = scReduce(pwdHash)
        if (scalar.testBit(0)) scalar = scalar.add(L)
        if (scalar.testBit(1)) scalar = scalar.add(L.shiftLeft(1))
        if (scalar.testBit(2)) scalar = scalar.add(L.shiftLeft(2))
        check(scalar.and(BigInteger.valueOf(7)).signum() == 0) { "password scalar adjustment failed" }
        passwordScalar = scalar
        val p = scalarmultBase(priv)
        val mask = scalarmult(
            scalar,
            if (role == ROLE_ALICE) arrayOf(MX, MY) else arrayOf(NX, NY),
        )
        val msg = encode(add(p, mask))
        myMsg = msg
        state = 1
        return msg
    }

    /** Processes the peer's 32-byte message and returns 64 bytes of key material. */
    fun processMsg(theirMsg: ByteArray, maxOut: Int = 64): ByteArray {
        check(state == 1) { "state" }
        require(theirMsg.size == 32) { "bad msg len" }
        val myMsg = myMsg ?: error("message not generated")
        val passwordHash = passwordHash ?: error("password not set")
        val privateKey = privateKey ?: error("private key not set")
        val passwordScalar = passwordScalar ?: error("password scalar not set")
        val qStar = decode(theirMsg)
        val peersMask = scalarmult(
            passwordScalar,
            if (role == ROLE_ALICE) arrayOf(NX, NY) else arrayOf(MX, MY),
        )
        val q = sub(fromAffine(qStar), peersMask)
        val dh = scalarmult(privateKey, q)
        val dhEnc = encode(dh)
        val md = sha512Digest()
        if (role == ROLE_ALICE) {
            updateLenPref(md, myName)
            updateLenPref(md, theirName)
            updateLenPref(md, myMsg)
            updateLenPref(md, theirMsg)
        } else {
            updateLenPref(md, theirName)
            updateLenPref(md, myName)
            updateLenPref(md, theirMsg)
            updateLenPref(md, myMsg)
        }
        updateLenPref(md, dhEnc)
        updateLenPref(md, passwordHash)
        val key = md.digest()
        return if (maxOut < key.size) key.copyOf(maxOut) else key
    }

    private fun fromAffine(aff: Array<BigInteger>): Array<BigInteger> {
        val x = aff[0].mod(P)
        val y = aff[1].mod(P)
        return arrayOf(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun identity(): Array<BigInteger> =
        arrayOf(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    private fun dbl(q: Array<BigInteger>): Array<BigInteger> {
        val x1 = q[0]
        val y1 = q[1]
        val z1 = q[2]
        val a = x1.multiply(x1).mod(P)
        val b = y1.multiply(y1).mod(P)
        val c = z1.multiply(z1).shiftLeft(1).mod(P)
        val d = P.subtract(a)
        val e = x1.add(y1).mod(P).pow(2).subtract(a).subtract(b).mod(P)
        val g = d.add(b).mod(P)
        val f = g.subtract(c).mod(P)
        val h = d.subtract(b).mod(P)
        return arrayOf(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun add(p: Array<BigInteger>, q: Array<BigInteger>): Array<BigInteger> {
        val x1 = p[0]
        val y1 = p[1]
        val z1 = p[2]
        val t1 = p[3]
        val x2 = q[0]
        val y2 = q[1]
        val z2 = q[2]
        val t2 = q[3]
        val a = y1.subtract(x1).multiply(y2.subtract(x2)).mod(P)
        val b = y1.add(x1).multiply(y2.add(x2)).mod(P)
        val c = t1.multiply(TWO_D).multiply(t2).mod(P)
        val d = z1.shiftLeft(1).multiply(z2).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return arrayOf(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun sub(p: Array<BigInteger>, q: Array<BigInteger>): Array<BigInteger> {
        val x1 = p[0]
        val y1 = p[1]
        val z1 = p[2]
        val t1 = p[3]
        val x2 = q[0].negate().mod(P)
        val y2 = q[1]
        val z2 = q[2]
        val t2 = q[3].negate().mod(P)
        val a = y1.subtract(x1).multiply(y2.subtract(x2)).mod(P)
        val b = y1.add(x1).multiply(y2.add(x2)).mod(P)
        val c = t1.multiply(TWO_D).multiply(t2).mod(P)
        val d = z1.shiftLeft(1).multiply(z2).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return arrayOf(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun scalarmult(s: BigInteger, point: Array<BigInteger>): Array<BigInteger> {
        val q = if (point.size == 4) point else fromAffine(point)
        var r = identity()
        for (i in s.bitLength() - 1 downTo 0) {
            r = dbl(r)
            if (s.testBit(i)) r = add(r, q)
        }
        return r
    }

    private fun scalarmultBase(s: BigInteger): Array<BigInteger> = scalarmult(s, decode(BASE_POINT_ENC))

    private fun encode(pt: Array<BigInteger>): ByteArray {
        val aff = toAffine(pt)
        val out = ByteArray(32)
        val yb = aff[1].toByteArray()
        val count = minOf(yb.size, 32)
        for (i in 0 until count) out[i] = yb[yb.size - 1 - i]
        if (aff[0].testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun toAffine(pt: Array<BigInteger>): Array<BigInteger> {
        val zInv = pt[2].modInverse(P)
        return arrayOf(pt[0].multiply(zInv).mod(P), pt[1].multiply(zInv).mod(P))
    }

    private fun decode(b: ByteArray): Array<BigInteger> {
        require(b.size == 32) { "point must be 32 bytes" }
        var y = leBytes(b).and(BigInteger.ONE.shiftLeft(255).subtract(BigInteger.ONE))
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val vInv = v.modInverse(P)
        var x = u.multiply(vInv).mod(P).modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).mod(P).multiply(v).mod(P) != u) {
            x = x.multiply(SQRT_M1).mod(P)
            require(x.multiply(x).mod(P).multiply(v).mod(P) == u) { "point not on curve" }
        }
        val sign = (b[31].toInt() and 0x80) != 0
        if (x.testBit(0) != sign) x = P.subtract(x)
        val x2 = x.multiply(x).mod(P)
        require(y2.subtract(x2).mod(P) == BigInteger.ONE.add(D.multiply(x2).multiply(y2)).mod(P)) {
            "point not on curve"
        }
        return arrayOf(x, y)
    }

    companion object {
        const val ROLE_ALICE = 0
        const val ROLE_BOB = 1

        private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        private val D: BigInteger = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val TWO_D: BigInteger = D.shiftLeft(1).mod(P)
        private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
            .add(BigInteger("27742317777372353535851937790883648493"))
        private val SQRT_M1: BigInteger = BigInteger.valueOf(2)
            .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

        private val MX: BigInteger = leHex("c8a663c597f1ee40ab6242ee256f326c752ca7d3bd323b1e119cbd04a9786f45")
        private val MY: BigInteger = leHex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        private val NX: BigInteger = leHex("201bc5b343177110441e73b3ae3fbf9ff544c8138fd101c28a1a6dea4d005d6e")
        private val NY: BigInteger = leHex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

        private val BASE_POINT_ENC = ByteArray(32).also {
            it[0] = 0x58
            for (i in 1 until 32) it[i] = 0x66
        }

        fun newClient(): Spake2 = Spake2(
            ROLE_ALICE,
            "adb pair client\u0000".toByteArray(StandardCharsets.US_ASCII),
            "adb pair server\u0000".toByteArray(StandardCharsets.US_ASCII),
        )

        fun newServer(): Spake2 = Spake2(
            ROLE_BOB,
            "adb pair server\u0000".toByteArray(StandardCharsets.US_ASCII),
            "adb pair client\u0000".toByteArray(StandardCharsets.US_ASCII),
        )

        internal fun scReduce(b64: ByteArray): BigInteger = leBytes(b64).mod(L)

        private fun leBytes(b: ByteArray): BigInteger {
            val reversed = ByteArray(b.size)
            for (i in b.indices) reversed[i] = b[b.size - 1 - i]
            return BigInteger(1, reversed)
        }

        private fun leHex(hex: String): BigInteger {
            val bytes = ByteArray(hex.length / 2)
            for (i in bytes.indices) {
                bytes[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return leBytes(bytes)
        }

        private fun sha512(input: ByteArray): ByteArray = sha512Digest().digest(input)

        private fun sha512Digest(): MessageDigest = MessageDigest.getInstance("SHA-512")

        private fun updateLenPref(md: MessageDigest, data: ByteArray) {
            val len = ByteArray(8)
            var value = data.size.toLong()
            for (i in 0 until 8) {
                len[i] = (value and 0xFF).toByte()
                value = value shr 8
            }
            md.update(len)
            md.update(data)
        }
    }
}
