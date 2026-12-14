package no.novari.flyt.api.error

import no.novari.Application
import no.novari.ApplicationContextTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.io.ByteArrayResource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory
import org.springframework.test.context.ActiveProfiles
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * Error statuses through a real Tomcat, which parses multipart and enforces the size limit. The app's limits are
 * scaled down to 1KB and a 32MB swallow size; [TomcatSwallowSizeTest] checks the default swallow size.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = [Application::class, ApplicationContextTest.KafkaListenerTestConfiguration::class],
    properties = [
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "novari.flyt.file-service.max-request-size=1KB",
        "novari.flyt.file-service.max-swallow-size=32MB",
    ],
)
@ActiveProfiles("local-staging")
class ErrorStatusHttpTest(
    @param:LocalServerPort private val port: Int,
) {
    // The gateways' transport, which sends the whole body before it reads the response.
    private val restClient = RestClient.builder().requestFactory(HttpComponentsClientHttpRequestFactory()).build()

    @Test
    fun `file above the limit gives 413`() {
        // Over localhost, socket buffers hold a few MB, so a smaller file would hide a closed connection.
        val response = postMultipart(metadata = METADATA, file = ByteArray(16 * 1024 * 1024) { 1 })

        assertThat(response.status).isEqualTo(HttpStatus.CONTENT_TOO_LARGE)
        assertProblemDetail(response, PATH)
    }

    @Test
    fun `body above the swallow size gets a closed connection`() {
        assertThatThrownBy { postMultipart(metadata = METADATA, file = ByteArray(64 * 1024 * 1024) { 1 }) }
            .isInstanceOf(ResourceAccessException::class.java)
    }

    @Test
    fun `missing file part gives 400`() {
        val response = postMultipart(metadata = METADATA, file = null)

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertProblemDetail(response, PATH)
    }

    @Test
    fun `missing metadata part gives 400`() {
        val response = postMultipart(metadata = null, file = byteArrayOf(1))

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `malformed multipart gives 400`() {
        val response = exchange(HttpMethod.POST, PATH, MediaType.MULTIPART_FORM_DATA, "no parts")

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertProblemDetail(response, PATH)
    }

    @Test
    fun `truncated multipart gives 400`() {
        val contentType = MediaType.parseMediaType("multipart/form-data;boundary=xyz")
        val body = "--xyz\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.pdf\"\r\n\r\nabc"

        val response = exchange(HttpMethod.POST, PATH, contentType, body)

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `empty multipart file gives 400`() {
        val response = postMultipart(metadata = METADATA, file = ByteArray(0))

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(response.body?.get("detail")?.asString()).isEqualTo("File is empty")
    }

    @Test
    fun `empty JSON file gives 400`() {
        val response = exchange(HttpMethod.POST, PATH, MediaType.APPLICATION_JSON, JSON_FILE.format(""))

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `unreadable JSON gives 400`() {
        val response = exchange(HttpMethod.POST, PATH, MediaType.APPLICATION_JSON, "{")

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertProblemDetail(response, PATH)
    }

    @Test
    fun `wrong content type gives 415`() {
        val response = exchange(HttpMethod.POST, PATH, MediaType.TEXT_PLAIN, "contents")

        assertThat(response.status).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        assertProblemDetail(response, PATH)
    }

    @Test
    fun `unknown path gives 404`() {
        val response = exchange(HttpMethod.GET, "/api/intern-klient/ukjent")

        assertThat(response.status).isEqualTo(HttpStatus.NOT_FOUND)
        assertProblemDetail(response, "/api/intern-klient/ukjent")
    }

    @Test
    fun `file id that is not a UUID gives 400`() {
        val response = exchange(HttpMethod.GET, "$PATH/abc")

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `unsupported method gives 405 with Allow header`() {
        val response = exchange(HttpMethod.DELETE, PATH)

        assertThat(response.status).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED)
        assertThat(response.headers.allow).containsExactly(HttpMethod.POST)
        assertProblemDetail(response, PATH)
    }

    private fun assertProblemDetail(
        response: Response,
        path: String,
    ) {
        assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response.body?.get("status")?.asInt()).isEqualTo(response.status.value())
        assertThat(response.body?.get("path")?.asString()).isEqualTo(path)
        assertThat(response.body?.get("timestamp")).isNotNull
    }

    private fun postMultipart(
        metadata: String?,
        file: ByteArray?,
    ): Response {
        val body = LinkedMultiValueMap<String, Any>()
        metadata?.let { body.add("metadata", HttpEntity(it, jsonHeaders())) }
        file?.let { body.add("file", HttpEntity(NamedResource(it), HttpHeaders())) }
        return exchange(HttpMethod.POST, PATH, MediaType.MULTIPART_FORM_DATA, body)
    }

    private fun exchange(
        method: HttpMethod,
        path: String,
        contentType: MediaType? = null,
        body: Any? = null,
    ): Response {
        val request = restClient.method(method).uri("http://localhost:$port$path")
        contentType?.let(request::contentType)
        body?.let(request::body)
        return request.exchange { _, response ->
            val bytes = response.body.readAllBytes()
            Response(
                status = HttpStatus.valueOf(response.statusCode.value()),
                headers = response.headers,
                body = bytes.takeIf { it.isNotEmpty() }?.let { jsonMapper.readTree(it) },
            )
        }
    }

    private fun jsonHeaders() = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }

    private class NamedResource(
        bytes: ByteArray,
    ) : ByteArrayResource(bytes) {
        override fun getFilename(): String = "a.pdf"
    }

    private data class Response(
        val status: HttpStatus,
        val headers: HttpHeaders,
        val body: JsonNode?,
    )

    private companion object {
        const val PATH = "/api/intern-klient/filer"
        const val METADATA =
            """{"name":"a.pdf","sourceApplicationId":1,"sourceApplicationInstanceId":"instance"}"""
        const val JSON_FILE =
            """{"name":"a.pdf","sourceApplicationId":1,"sourceApplicationInstanceId":"instance","contents":"%s"}"""
        val jsonMapper = JsonMapper()
    }
}
