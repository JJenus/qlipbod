package dev.qlipbod.sync.pairing

import dev.qlipbod.sync.crypto.Hex
import dev.qlipbod.sync.crypto.Sha256
import dev.qlipbod.sync.crypto.randomHex
import dev.qlipbod.sync.protocol.FrameCodec
import dev.qlipbod.sync.protocol.readFrameBody
import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.io.DataInputStream
import java.io.OutputStream
import java.math.BigInteger

/**
 * BouncyCastle's NIST-3072 J-PAKE with mandatory key confirmation (§4/§10).
 * A passive capture cannot verify guesses of a short PIN. Identity MACs use the fresh,
 * transcript-bound HKDF session key, never the PIN itself. No custom PAKE arithmetic.
 */
internal object PakeExchange {
    @Serializable
    private data class Round(
        val version: Int = 2,
        val round: Int,
        val id: String,
        val values: List<String>,
    )

    fun establish(input: DataInputStream, output: OutputStream, pin: String): String {
        require(pin.isNotEmpty() && pin.length <= 128) { "pairing PIN must contain 1–128 characters" }
        val password = pin.toCharArray()
        val participant = try { JPAKEParticipant(randomHex(16), password) } finally { password.fill('\u0000') }
        val transcript = mutableListOf<Round>()
        fun exchange(own: Round, count: Int): Round {
            output.write(FrameCodec.encodeFrameBytes(FrameCodec.json.encodeToString(Round.serializer(), own).encodeToByteArray()))
            output.flush()
            val other = FrameCodec.json.decodeFromString(
                Round.serializer(), readFrameBody(input, 16 * 1024, "PAKE round").decodeToString(),
            )
            require(other.version == 2 && other.round == own.round && other.id.length == 32 &&
                other.values.size == count && other.values.all { it.length in 1..770 }) { "invalid PAKE round" }
            transcript += listOf(own, other).sortedBy { it.id }
            return other
        }
        fun encode(vararg numbers: BigInteger) = numbers.map { it.toString(16) }
        fun Round.n(index: Int) = BigInteger(values[index], 16)

        val first = participant.createRound1PayloadToSend()
        val remoteFirst = exchange(Round(round = 1, id = first.participantId, values = encode(
            first.gx1, first.gx2, *first.knowledgeProofForX1, *first.knowledgeProofForX2,
        )), 6)
        participant.validateRound1PayloadReceived(JPAKERound1Payload(
            remoteFirst.id, remoteFirst.n(0), remoteFirst.n(1),
            arrayOf(remoteFirst.n(2), remoteFirst.n(3)), arrayOf(remoteFirst.n(4), remoteFirst.n(5)),
        ))
        val second = participant.createRound2PayloadToSend()
        val remoteSecond = exchange(Round(round = 2, id = second.participantId,
            values = encode(second.a, *second.knowledgeProofForX2s)), 3)
        participant.validateRound2PayloadReceived(JPAKERound2Payload(remoteSecond.id, remoteSecond.n(0),
            arrayOf(remoteSecond.n(1), remoteSecond.n(2))))

        val material = participant.calculateKeyingMaterial()
        val third = participant.createRound3PayloadToSend(material)
        val remoteThird = exchange(Round(round = 3, id = third.participantId, values = encode(third.macTag)), 1)
        participant.validateRound3PayloadReceived(JPAKERound3Payload(remoteThird.id, remoteThird.n(0)), material)

        val salt = Sha256.digest(transcript.joinToString("\n") {
            FrameCodec.json.encodeToString(Round.serializer(), it)
        }.encodeToByteArray())
        val key = ByteArray(32)
        val materialBytes = material.toByteArray()
        try {
            HKDFBytesGenerator(SHA256Digest()).apply {
                init(HKDFParameters(materialBytes, salt, "qlipbod-pair-v2".encodeToByteArray()))
                generateBytes(key, 0, key.size)
            }
            return Hex.encode(key)
        } finally {
            materialBytes.fill(0)
            key.fill(0)
        }
    }
}
