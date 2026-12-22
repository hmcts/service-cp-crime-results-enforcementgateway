package uk.gov.hmcts.cp.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class RestClientConfig {

    /**
     * The Libra/APIM call has no TLS customisation or client auth: APIM is the trust boundary and
     * does the real work authenticating onward to Libra (OAuth2, per the architect). It does have
     * bounded timeouts. The hearing-result call waits for a response body inside the workflow's
     * call chain, and the timeout budget (workflow research.md R20) requires this hop (5s + 40s) to
     * give up before the workflow's 50s read timeout, and APIM's 35s forward timeout to give up
     * before this one.
     *
     * <p>Prototype-scoped: {@link RestClient.Builder} is mutable ({@code baseUrl(...)} mutates in
     * place rather than returning a copy), so each client needs its own instance rather than
     * sharing (and clobbering) a singleton's base URL.
     */
    @Bean(name = "libraRestClientBuilder")
    @Scope("prototype")
    public RestClient.Builder libraRestClientBuilder(
            @Value("${cp.libra.connect-timeout-ms:5000}") final long connectTimeoutMs,
            @Value("${cp.libra.read-timeout-ms:40000}") final long readTimeoutMs) {
        @SuppressWarnings("PMD.CloseResource") // wrapped into requestFactory below and kept open for the bean's lifetime, not closed here
        final HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        final JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder().requestFactory(requestFactory);
    }
}
