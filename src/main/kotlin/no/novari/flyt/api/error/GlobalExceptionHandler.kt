package no.novari.flyt.api.error

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.ConstraintViolationException
import no.novari.flyt.files.domain.exception.FileNotFoundException
import no.novari.flyt.files.domain.exception.FileStorageException
import org.apache.tomcat.util.http.fileupload.FileUploadException
import org.apache.tomcat.util.http.fileupload.InvalidFileNameException
import org.apache.tomcat.util.http.fileupload.MultipartStream
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.context.request.WebRequest
import org.springframework.web.multipart.MultipartException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.io.IOException
import java.time.Instant

/** Spring MVC's own exceptions, such as 413, 415 and a missing part, get their status from the base class. */
@RestControllerAdvice
class GlobalExceptionHandler : ResponseEntityExceptionHandler() {
    private val log = KotlinLogging.logger {}

    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        // For exceptions that are an ErrorResponse, the base class creates the body here, so add to its result.
        val response = super.handleExceptionInternal(ex, body, headers, statusCode, request)
        val problemDetail = response?.body as? ProblemDetail
        if (problemDetail != null && request is ServletWebRequest) {
            problemDetail.addPathAndTimestamp(request.request)
        }
        return response
    }

    @ExceptionHandler(FileNotFoundException::class)
    fun handleFileNotFound(
        exception: FileNotFoundException,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> {
        log.atWarn {
            message = "File not found for request path={}"
            arguments = arrayOf(request.requestURI)
            cause = exception
        }
        return buildResponse(HttpStatus.NOT_FOUND, "File not found", request)
    }

    // Its subclass MaxUploadSizeExceededException still gets 413 from the base class.
    @ExceptionHandler(MultipartException::class)
    fun handleMultipart(
        exception: MultipartException,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> =
        if (exception.isMalformedRequest()) {
            handleBadRequest(exception, request)
        } else {
            handleUnexpectedException(exception, request)
        }

    @ExceptionHandler(IllegalArgumentException::class, ConstraintViolationException::class)
    fun handleBadRequest(
        exception: Exception,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> {
        log.atWarn {
            message = "Invalid request for path={}"
            arguments = arrayOf(request.requestURI)
            cause = exception
        }
        return buildResponse(HttpStatus.BAD_REQUEST, "Invalid request", request)
    }

    @ExceptionHandler(FileStorageException::class)
    fun handleStorageException(
        exception: FileStorageException,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> {
        log.atError {
            message = "File storage operation failed for path={}"
            arguments = arrayOf(request.requestURI)
            cause = exception
        }
        return buildResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Failed to process file operation",
            request,
        )
    }

    @ExceptionHandler(Exception::class)
    fun handleUnexpectedException(
        exception: Exception,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> {
        log.atError {
            message = "Unexpected error for path={}"
            arguments = arrayOf(request.requestURI)
            cause = exception
        }
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error", request)
    }

    private fun buildResponse(
        status: HttpStatus,
        message: String,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> {
        val problemDetail = ProblemDetail.forStatusAndDetail(status, message)
        problemDetail.title = status.reasonPhrase
        problemDetail.addPathAndTimestamp(request)
        return ResponseEntity.status(status).body(problemDetail)
    }

    /**
     * True when the request body or its part headers are malformed. The parsers wrap their verdicts in other
     * exceptions, and wrap I/O failures in their own, so the whole cause chain is checked: a plain I/O failure
     * (storing the parts, the upload folder) or an unknown failure stays 500.
     */
    private fun MultipartException.isMalformedRequest(): Boolean {
        val seen = mutableSetOf<Throwable>()
        val chain = generateSequence<Throwable>(this) { it.cause }.takeWhile(seen::add).toList()
        val ioFailure = chain.any { it is IOException && !it.isParserVerdict() }
        val clientError =
            cause == null ||
                chain.any { it.isParserVerdict() || it is InvalidFileNameException || it is IllegalArgumentException }
        return clientError && !ioFailure
    }

    private fun Throwable.isParserVerdict(): Boolean =
        this is FileUploadException ||
            this is MultipartStream.MalformedStreamException ||
            this is MultipartStream.IllegalBoundaryException

    private fun ProblemDetail.addPathAndTimestamp(request: HttpServletRequest) {
        setProperty("path", request.requestURI)
        setProperty("timestamp", Instant.now().toString())
    }
}
