package no.novari.flyt.api.error

import no.novari.Application
import no.novari.ApplicationContextTest
import org.apache.coyote.http11.AbstractHttp11Protocol
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.tomcat.TomcatWebServer
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.util.unit.DataSize

/** Tomcat takes the swallow size as an int, where a negative value means no limit. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = [Application::class, ApplicationContextTest.KafkaListenerTestConfiguration::class],
    properties = [
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
    ],
)
@ActiveProfiles("local-staging")
class TomcatSwallowSizeTest(
    private val context: WebServerApplicationContext,
    @param:Value("\${novari.flyt.file-service.max-swallow-size}") private val maxSwallowSize: DataSize,
) {
    @Test
    fun `connector gets the configured swallow size`() {
        val tomcat = (context.webServer as TomcatWebServer).tomcat
        val protocol = tomcat.connector.protocolHandler as AbstractHttp11Protocol<*>

        assertThat(protocol.maxSwallowSize.toLong()).isEqualTo(maxSwallowSize.toBytes())
    }
}
