package com.vector.messenger.signal

/*
 * Copyright (C) 2014-2017 Open Whisper Systems
 * Adapted from Signal-Android a012ce59 AttachmentCipherInputStream.kt, AGPL-3.0-only.
 * Full MAC and digest path only. Rewind the same descriptor after verification.
 */
import java.io.*
import java.security.*
import javax.crypto.*
import javax.crypto.spec.*
import kotlin.math.min
import org.signal.libsignal.protocol.InvalidMessageException

internal object AttachmentCipherInputStream {
  fun open(file: File, key: ByteArray, digest: ByteArray, size: Long): InputStream {
    require(key.size == 64 && digest.size == 32)
    val raw = FileInputStream(file)
    try {
      val length = raw.channel.size()
      require(length in (size + 49)..MAX_CIPHER && length % 16 == 0L)
      verifyMacAndMaybeEncryptedDigest(raw, length, initMac(key.copyOfRange(32, 64)), digest)
      raw.channel.position(0)
      val limited = Limited(raw, length - 32)
      val cipher = createCipher(limited, key.copyOfRange(0, 32))
      return Limited(CipherInputStream(limited, cipher), size)
    } catch (e: Throwable) {
      raw.close()
      throw e
    }
  }

  private class Limited(input: InputStream, var left: Long) : FilterInputStream(input) {
    override fun read(): Int {
      if (left == 0L) return -1
      val b = super.read()
      if (b < 0) throw EOFException()
      left--
      return b
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (len == 0) return 0
      if (left == 0L) return -1
      val n = super.read(b, off, min(left, len.toLong()).toInt())
      if (n < 0) throw EOFException()
      left -= n
      return n
    }
    override fun skip(n: Long): Long = super.skip(n.coerceIn(0, left)).also { left -= it }
  }

  private fun createCipher(inputStream: InputStream, aesKey: ByteArray): Cipher {
    val iv = ByteArray(16).also { DataInputStream(inputStream).readFully(it) }

    return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
      init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
    }
  }

  private fun sha256Digest(): MessageDigest {
    try {
      return MessageDigest.getInstance("SHA-256")
    } catch (e: NoSuchAlgorithmException) {
      throw AssertionError(e)
    }
  }

  private fun initMac(key: ByteArray): Mac {
    try {
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(SecretKeySpec(key, "HmacSHA256"))
      return mac
    } catch (e: NoSuchAlgorithmException) {
      throw AssertionError(e)
    } catch (e: InvalidKeyException) {
      throw AssertionError(e)
    }
  }

  @Throws(InvalidMessageException::class)
  private fun verifyMacAndMaybeEncryptedDigest(inputStream: InputStream, length: Long, mac: Mac, theirDigest: ByteArray?) {
    try {
      val digest = MessageDigest.getInstance("SHA-256")
      var remainingData = Math.toIntExact(length) - mac.macLength
      val buffer = ByteArray(4096)

      while (remainingData > 0) {
        val read = inputStream.read(buffer, 0, min(buffer.size, remainingData))
        if (read <= 0) throw EOFException()
        mac.update(buffer, 0, read)
        digest.update(buffer, 0, read)
        remainingData -= read
      }

      val ourMac = mac.doFinal()
      val theirMac = ByteArray(mac.macLength)
      DataInputStream(inputStream).readFully(theirMac)

      if (!MessageDigest.isEqual(ourMac, theirMac)) {
        throw InvalidMessageException("MAC doesn't match!")
      }

      val ourDigest = digest.digest(theirMac)

      if (theirDigest != null && !MessageDigest.isEqual(ourDigest, theirDigest)) {
        throw InvalidMessageException("Digest doesn't match!")
      }
    } catch (e: IOException) {
      throw InvalidMessageException(e)
    } catch (e: ArithmeticException) {
      throw InvalidMessageException(e)
    } catch (e: NoSuchAlgorithmException) {
      throw AssertionError(e)
    }
  }
}
