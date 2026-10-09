package com.tenantledger.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.ConstraintViolationException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

/**
 * RFC7807-style problem responses for the 400/404/409/422 family.
 */
@RestControllerAdvice
class GlobalExceptionHandler {
    @ExceptionHandler(ApiException::class)
    fun handleApi(
        ex: ApiException,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> = problem(ex.status, ex.title, ex.message, request)

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidation(
        ex: MethodArgumentNotValidException,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> {
        val detail =
            ex.bindingResult.fieldErrors
                .joinToString("; ") { "${it.field} ${it.defaultMessage}" }
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Validation failed", detail, request)
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadable(
        ex: HttpMessageNotReadableException,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> =
        problem(HttpStatus.BAD_REQUEST, "Malformed request body", ex.mostSpecificCause.message ?: "unreadable", request)

    @ExceptionHandler(MissingRequestHeaderException::class)
    fun handleMissingHeader(
        ex: MissingRequestHeaderException,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> =
        problem(HttpStatus.BAD_REQUEST, "Missing required header", "The '${ex.headerName}' header is required", request)

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(
        ex: MethodArgumentTypeMismatchException,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> =
        problem(HttpStatus.BAD_REQUEST, "Invalid parameter", "Parameter '${ex.name}' has an invalid value", request)

    @ExceptionHandler(ConstraintViolationException::class)
    fun handleConstraint(
        ex: ConstraintViolationException,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> =
        problem(HttpStatus.UNPROCESSABLE_ENTITY, "Validation failed", ex.message ?: "constraint violation", request)

    private fun problem(
        status: HttpStatus,
        title: String,
        detail: String,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> {
        val body =
            linkedMapOf<String, Any?>(
                "type" to "about:blank",
                "title" to title,
                "status" to status.value(),
                "detail" to detail,
                "instance" to request.requestURI,
            )
        return ResponseEntity
            .status(status)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(body)
    }
}
