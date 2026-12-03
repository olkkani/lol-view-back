package io.olkkani.lolviewback.application.auth

import io.jsonwebtoken.ExpiredJwtException
import io.jsonwebtoken.JwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Role
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.util.Base64
import java.util.Date

sealed class JwtParseResult {
    data class Valid(
        val userId: Long,
        val role: Role,
    ) : JwtParseResult()

    object Expired : JwtParseResult()

    object Invalid : JwtParseResult()
}

@Service
class JwtService(
    @Value("\${jwt.secret}") private val secret: String,
    @Value("\${jwt.access-expiration-minutes}") private val accessExpirationMinutes: Long,
) {
    private val key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(secret))

    fun issueToken(
        userId: Long,
        role: Role,
    ): String {
        val now = Date()
        val expiry = Date(now.time + accessExpirationMinutes * 60_000)
        return Jwts
            .builder()
            .subject(userId.toString())
            .claim("role", role.name)
            .issuedAt(now)
            .expiration(expiry)
            .signWith(key)
            .compact()
    }

    fun parseUserId(token: String): Long? {
        val result = parseResult(token)
        return (result as? JwtParseResult.Valid)?.userId
    }

    fun parseResult(token: String): JwtParseResult =
        try {
            val claims =
                Jwts
                    .parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .payload
            val role =
                runCatching { Role.valueOf(claims["role"] as? String ?: Role.USER.name) }
                    .getOrDefault(Role.USER)
            JwtParseResult.Valid(claims.subject.toLong(), role)
        } catch (expected: ExpiredJwtException) {
            JwtParseResult.Expired
        } catch (expected: JwtException) {
            JwtParseResult.Invalid
        } catch (expected: IllegalArgumentException) {
            JwtParseResult.Invalid
        }
}
