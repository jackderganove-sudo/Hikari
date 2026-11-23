package dev.emil.hikari.core.api

import kotlin.jvm.JvmInline

/*
 * Secret-bearing values are wrapped so that string templates, logs, exceptions
 * and data-class toString() never reveal them. Use `.reveal()` only at the
 * single place where the value is written into a request.
 */

@JvmInline
value class AccessToken(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "AccessToken(***)"
}

@JvmInline
value class RefreshToken(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "RefreshToken(***)"
}

/** Short-lived proof that the profile PIN was entered; sent once as `CrPassToken`. */
@JvmInline
value class PassToken(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "PassToken(***)"
}

/** Held only while the sign-in request is being built; never persisted. */
class Password(chars: CharArray) {
    private val chars: CharArray = chars.copyOf()

    fun reveal(): String = chars.concatToString()

    /** Overwrites the in-memory copy once the request is sent. */
    fun wipe() = chars.fill('\u0000')

    override fun toString(): String = "Password(***)"
}
