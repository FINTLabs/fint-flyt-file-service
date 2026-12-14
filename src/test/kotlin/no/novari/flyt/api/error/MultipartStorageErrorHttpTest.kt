package no.novari.flyt.api.error

import no.novari.Application
import no.novari.ApplicationContextTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.io.ByteArrayResource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient

/** A valid upload that Tomcat cannot store is a server error, not a malformed request. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = [Application::class, ApplicationContextTest.KafkaListenerTestConfiguration::class],
    properties = [
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "spring.servlet.multipart.location=/nonexistent/upload",
    ],
)
@ActiveProfiles("local-staging")
class MultipartStorageErrorHttpTest(
    @param:LocalServerPort private val port: Int,
) {
    @Test
    fun `missing upload folder gives 500`() {
        val body = LinkedMultiValueMap<String, Any>()
        body.add("metadata", HttpEntity(METADATA, HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }))
        body.add("file", HttpEntity(NamedResource(byteArrayOf(1)), HttpHeaders()))

        val status =
            RestClient
                .create()
                .post()
                .uri("http://localhost:$port/api/intern-klient/filer")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .exchange { _, response -> response.statusCode.value() }

        assertThat(status).isEqualTo(500)
    }

    private class NamedResource(
        bytes: ByteArray,
    ) : ByteArrayResource(bytes) {
        override fun getFilename(): String = "a.pdf"
    }

    private companion object {
        const val METADATA =
            """{"name":"a.pdf","sourceApplicationId":1,"sourceApplicationInstanceId":"instance"}"""
    }
}
