package com.tenantledger.web

import org.springframework.http.HttpStatus

open class ApiException(
    val status: HttpStatus,
    val title: String,
    override val message: String,
) : RuntimeException(message)

class BadRequestException(
    message: String,
    title: String = "Bad request",
) : ApiException(HttpStatus.BAD_REQUEST, title, message)

class NotFoundException(
    message: String,
    title: String = "Not found",
) : ApiException(HttpStatus.NOT_FOUND, title, message)

class ConflictException(
    message: String,
    title: String = "Conflict",
) : ApiException(HttpStatus.CONFLICT, title, message)

class UnprocessableEntityException(
    message: String,
    title: String = "Unprocessable entity",
) : ApiException(HttpStatus.UNPROCESSABLE_ENTITY, title, message)
