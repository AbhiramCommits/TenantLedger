package com.tenantledger.web

import com.tenantledger.ledger.BatchRequest
import com.tenantledger.ledger.CreateEntryRequest
import com.tenantledger.ledger.EntryPage
import com.tenantledger.ledger.IngestOutcome
import com.tenantledger.ledger.LedgerService
import com.tenantledger.ledger.UpdateEntryRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/ledger")
class LedgerEntryController(
    private val ledgerService: LedgerService,
) {
    @PostMapping("/entries")
    fun create(
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @Valid @RequestBody request: CreateEntryRequest,
    ): ResponseEntity<String> = ingestResponse(ledgerService.createSingle(idempotencyKey, request))

    @PostMapping(value = ["/entries:batch", "/entries/batch"])
    fun createBatch(
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @Valid @RequestBody request: BatchRequest,
    ): ResponseEntity<String> = ingestResponse(ledgerService.createBatch(idempotencyKey, request))

    @PutMapping("/entries/{id}")
    fun update(
        @PathVariable id: String,
        @Valid @RequestBody request: UpdateEntryRequest,
    ): ResponseEntity<String> {
        val uuid = parseUuid(id)
        val outcome = ledgerService.update(uuid, request)
        return ResponseEntity
            .ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(outcome.body)
    }

    @GetMapping("/entries")
    fun list(
        @RequestParam(required = false) accountCode: String?,
        @RequestParam(required = false) from: String?,
        @RequestParam(required = false) to: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "50") limit: Int,
    ): EntryPage =
        ledgerService.page(
            accountCode = accountCode,
            from = from?.let { parseInstant(it) },
            to = to?.let { parseInstant(it) },
            cursor = cursor,
            limit = limit,
        )

    private fun ingestResponse(outcome: IngestOutcome): ResponseEntity<String> {
        val builder = if (outcome.created) ResponseEntity.status(HttpStatus.CREATED) else ResponseEntity.ok()
        if (outcome.replayed) {
            builder.header("Idempotency-Replayed", "true")
        }
        return builder.contentType(MediaType.APPLICATION_JSON).body(outcome.body)
    }

    private fun parseUuid(id: String): UUID =
        runCatching { UUID.fromString(id) }.getOrNull()
            ?: throw NotFoundException("Entry $id not found")

    private fun parseInstant(value: String): java.time.Instant =
        runCatching { java.time.Instant.parse(value) }.getOrNull()
            ?: throw BadRequestException("Invalid ISO-8601 timestamp '$value'")
}
