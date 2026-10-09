package com.tenantledger.ledger

import com.fasterxml.jackson.annotation.JsonInclude
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

data class LedgerEntry(
    val id: UUID,
    val tenantId: UUID,
    val accountId: UUID,
    val occurredAt: Instant,
    val amountMinor: Long,
    val direction: String,
    val externalRef: String?,
    val version: Long,
    val createdAt: Instant,
)

data class LedgerEntryRow(
    val entry: LedgerEntry,
    val accountCode: String,
)

data class CreateEntryRequest(
    @field:NotBlank val accountCode: String,
    @field:NotNull val occurredAt: Instant,
    @field:NotNull @field:Positive val amountMinor: Long,
    @field:NotBlank val direction: String,
    val externalRef: String? = null,
)

data class UpdateEntryRequest(
    @field:NotNull @field:Positive val amountMinor: Long,
    @field:NotBlank val direction: String,
    val externalRef: String? = null,
    @field:NotNull val version: Long,
)

data class BatchEntry(
    val accountCode: String? = null,
    val occurredAt: Instant? = null,
    val amountMinor: Long? = null,
    val direction: String? = null,
    val externalRef: String? = null,
)

data class BatchRequest(
    @field:Valid @field:Size(min = 1, message = "at least one entry is required")
    val entries: List<BatchEntry>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LedgerEntryResponse(
    val id: String,
    val accountId: String,
    val accountCode: String,
    val occurredAt: String,
    val amountMinor: Long,
    val direction: String,
    val externalRef: String?,
    val version: Long,
    val createdAt: String,
)

data class EntryPage(
    val items: List<LedgerEntryResponse>,
    val nextCursor: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class BatchRowResult(
    val index: Int,
    val status: String,
    val id: String?,
    val reason: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class BatchResponse(
    val requested: Int,
    val accepted: Int,
    val rejected: Int,
    val results: List<BatchRowResult>,
)

/** Outcome of an idempotent ingest call. */
data class IngestOutcome(
    val body: String,
    val replayed: Boolean,
    val created: Boolean,
)

fun LedgerEntry.toResponse(accountCode: String): LedgerEntryResponse =
    LedgerEntryResponse(
        id = id.toString(),
        accountId = accountId.toString(),
        accountCode = accountCode,
        occurredAt = occurredAt.toString(),
        amountMinor = amountMinor,
        direction = direction,
        externalRef = externalRef,
        version = version,
        createdAt = createdAt.toString(),
    )

/**
 * Canonical, deterministic representation of a request used for idempotency
 * hash matching. Field order is fixed so the same logical request always hashes
 * to the same value regardless of JSON key order.
 */
object RequestHashing {
    fun single(request: CreateEntryRequest): String =
        sha256(
            canonical(request.accountCode, request.occurredAt, request.amountMinor, request.direction, request.externalRef),
        )

    fun batch(entries: List<BatchEntry>): String =
        sha256(
            entries.joinToString(separator = "\n") { entry ->
                canonical(
                    entry.accountCode ?: "",
                    entry.occurredAt,
                    entry.amountMinor,
                    entry.direction ?: "",
                    entry.externalRef,
                )
            },
        )

    private fun canonical(
        accountCode: String,
        occurredAt: Instant?,
        amountMinor: Long?,
        direction: String,
        externalRef: String?,
    ): String =
        listOf(
            accountCode,
            occurredAt?.toString() ?: "",
            amountMinor?.toString() ?: "",
            direction.uppercase(),
            externalRef ?: "",
        ).joinToString("|")

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
