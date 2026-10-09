package com.tenantledger.ledger

import com.fasterxml.jackson.databind.ObjectMapper
import com.tenantledger.account.LedgerAccount
import com.tenantledger.account.LedgerAccountRepository
import com.tenantledger.audit.AuditRepository
import com.tenantledger.tenant.ActorContext
import com.tenantledger.tenant.TenantContext
import com.tenantledger.web.BadRequestException
import com.tenantledger.web.ConflictException
import com.tenantledger.web.NotFoundException
import com.tenantledger.web.UnprocessableEntityException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Service
class LedgerService(
    private val entries: LedgerEntryRepository,
    private val accounts: LedgerAccountRepository,
    private val idempotency: IdempotencyRepository,
    private val audit: AuditRepository,
    private val objectMapper: ObjectMapper,
) {
    @Transactional
    fun createSingle(
        key: String,
        request: CreateEntryRequest,
    ): IngestOutcome {
        val tenantId = TenantContext.require()
        val hash = RequestHashing.single(request)
        maybeReplay(tenantId, key, hash)?.let { return it }

        val direction = normalizeDirection(request.direction)
        val account =
            accounts.findByTenantAndCode(tenantId, request.accountCode)
                ?: throw NotFoundException("Account '${request.accountCode}' not found for tenant")

        val entry =
            LedgerEntry(
                id = UUID.randomUUID(),
                tenantId = tenantId,
                accountId = account.id,
                occurredAt = request.occurredAt,
                amountMinor = request.amountMinor,
                direction = direction,
                externalRef = request.externalRef,
                version = 0,
                createdAt = Instant.now(),
            )
        entries.insert(entry)

        val body = objectMapper.writeValueAsString(entry.toResponse(account.code))
        // jsonb normalises formatting/key order; return exactly what was stored so
        // a later replay is byte-for-byte identical.
        val storedBody = idempotency.insert(tenantId, key, hash, body)
        audit.insert(
            tenantId,
            ActorContext.get(),
            ACTION_CREATED,
            ENTITY_TYPE,
            entry.id.toString(),
            null,
            storedBody,
        )
        return IngestOutcome(storedBody, replayed = false, created = true)
    }

    @Transactional
    fun createBatch(
        key: String,
        request: BatchRequest,
    ): IngestOutcome {
        val tenantId = TenantContext.require()
        if (request.entries.size > MAX_BATCH) {
            throw UnprocessableEntityException("A batch may contain at most $MAX_BATCH entries")
        }
        val hash = RequestHashing.batch(request.entries)
        maybeReplay(tenantId, key, hash)?.let { return it }

        val accountByCode: Map<String, LedgerAccount> = accounts.findAllByTenant(tenantId).associateBy { it.code }
        val accepted = ArrayList<LedgerEntry>(request.entries.size)
        val results = ArrayList<BatchRowResult>(request.entries.size)

        request.entries.forEachIndexed { index, row ->
            val reason = validateBatchRow(row, accountByCode)
            if (reason != null) {
                results.add(BatchRowResult(index, "REJECTED", null, reason))
            } else {
                val account = accountByCode.getValue(row.accountCode!!)
                val entry =
                    LedgerEntry(
                        id = UUID.randomUUID(),
                        tenantId = tenantId,
                        accountId = account.id,
                        occurredAt = row.occurredAt!!,
                        amountMinor = row.amountMinor!!,
                        direction = row.direction!!.uppercase(),
                        externalRef = row.externalRef,
                        version = 0,
                        createdAt = Instant.now(),
                    )
                accepted.add(entry)
                results.add(BatchRowResult(index, "ACCEPTED", entry.id.toString(), null))
            }
        }

        entries.batchInsert(accepted)

        val response =
            BatchResponse(
                requested = request.entries.size,
                accepted = accepted.size,
                rejected = results.size - accepted.size,
                results = results,
            )
        val body = objectMapper.writeValueAsString(response)
        val storedBody = idempotency.insert(tenantId, key, hash, body)
        audit.insert(
            tenantId,
            ActorContext.get(),
            ACTION_BATCH_INGESTED,
            "LedgerBatch",
            key,
            null,
            objectMapper.writeValueAsString(mapOf("accepted" to accepted.size, "rejected" to response.rejected)),
        )
        return IngestOutcome(storedBody, replayed = false, created = true)
    }

    @Transactional
    fun update(
        id: UUID,
        request: UpdateEntryRequest,
    ): IngestOutcome {
        val tenantId = TenantContext.require()
        val before =
            entries.findByIdAndTenant(tenantId, id)
                ?: throw NotFoundException("Entry $id not found")
        val direction = normalizeDirection(request.direction)

        val affected =
            entries.updateOptimistic(
                tenantId = tenantId,
                id = id,
                expectedVersion = request.version,
                amountMinor = request.amountMinor,
                direction = direction,
                externalRef = request.externalRef,
            )
        if (affected == 0) {
            val currentVersion = entries.findByIdAndTenant(tenantId, id)?.version ?: 0
            throw ConflictException(
                "Version conflict updating entry $id: expected version ${request.version} but current is $currentVersion",
            )
        }

        val after = entries.findByIdAndTenant(tenantId, id)!!
        val beforeJson = objectMapper.writeValueAsString(before)
        val afterJson = objectMapper.writeValueAsString(after)
        audit.insert(
            tenantId,
            ActorContext.get(),
            ACTION_UPDATED,
            ENTITY_TYPE,
            id.toString(),
            beforeJson,
            afterJson,
        )
        return IngestOutcome(afterJson, replayed = false, created = false)
    }

    fun page(
        accountCode: String?,
        from: Instant?,
        to: Instant?,
        cursor: String?,
        limit: Int,
    ): EntryPage {
        val tenantId = TenantContext.require()
        if (accountCode.isNullOrBlank()) {
            throw BadRequestException("accountCode query parameter is required")
        }
        val account =
            accounts.findByTenantAndCode(tenantId, accountCode)
                ?: throw NotFoundException("Account '$accountCode' not found for tenant")

        val safeLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
        val decoded = decodeCursor(cursor)
        val rows =
            entries.page(
                tenantId = tenantId,
                accountId = account.id,
                from = from ?: Instant.EPOCH,
                to = to ?: FAR_FUTURE,
                cursorOccurredAt = decoded?.first,
                cursorId = decoded?.second,
                limitPlusOne = safeLimit + 1,
            )
        val hasMore = rows.size > safeLimit
        val pageRows = if (hasMore) rows.subList(0, safeLimit) else rows
        val nextCursor =
            if (hasMore && pageRows.isNotEmpty()) {
                val last = pageRows.last().entry
                encodeCursor(last.occurredAt, last.id)
            } else {
                null
            }
        return EntryPage(pageRows.map { it.entry.toResponse(it.accountCode) }, nextCursor)
    }

    private fun maybeReplay(
        tenantId: UUID,
        key: String,
        hash: String,
    ): IngestOutcome? {
        val existing = idempotency.find(tenantId, key) ?: return null
        if (existing.requestHash != hash) {
            throw ConflictException(
                "Idempotency-Key '$key' was already used with a different request body",
            )
        }
        return IngestOutcome(existing.responseBody, replayed = true, created = false)
    }

    private fun validateBatchRow(
        row: BatchEntry,
        accountByCode: Map<String, LedgerAccount>,
    ): String? {
        if (row.accountCode.isNullOrBlank()) return "accountCode is required"
        if (!accountByCode.containsKey(row.accountCode)) return "unknown account code '${row.accountCode}'"
        if (row.occurredAt == null) return "occurredAt is required"
        if (row.amountMinor == null || row.amountMinor <= 0) return "amountMinor must be a positive integer"
        if (row.direction?.uppercase() !in VALID_DIRECTIONS) return "direction must be DEBIT or CREDIT"
        return null
    }

    private fun normalizeDirection(raw: String): String {
        val direction = raw.uppercase()
        if (direction !in VALID_DIRECTIONS) {
            throw UnprocessableEntityException("direction must be DEBIT or CREDIT")
        }
        return direction
    }

    private fun encodeCursor(
        occurredAt: Instant,
        id: UUID,
    ): String {
        val raw = "${occurredAt.epochSecond}:${occurredAt.nano}:$id"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())
    }

    private fun decodeCursor(cursor: String?): Pair<Instant, UUID>? {
        if (cursor.isNullOrBlank()) return null
        return try {
            val raw = String(Base64.getUrlDecoder().decode(cursor))
            val parts = raw.split(":")
            val instant = Instant.ofEpochSecond(parts[0].toLong(), parts[1].toLong())
            instant to UUID.fromString(parts[2])
        } catch (ex: Exception) {
            throw BadRequestException("Invalid cursor")
        }
    }

    companion object {
        const val MAX_BATCH = 5000
        const val MAX_PAGE_SIZE = 500
        val FAR_FUTURE: Instant = Instant.parse("9999-12-31T00:00:00Z")
        const val ACTION_CREATED = "LEDGER_ENTRY_CREATED"
        const val ACTION_UPDATED = "LEDGER_ENTRY_UPDATED"
        const val ACTION_BATCH_INGESTED = "LEDGER_BATCH_INGESTED"
        const val ENTITY_TYPE = "LedgerEntry"
        private val VALID_DIRECTIONS = setOf("DEBIT", "CREDIT")
    }
}
