package br.com.mineirinho.achados.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class HttpClientConfig {

    @Bean
    @Qualifier("mercadoLivreRestClient")
    public RestClient mercadoLivreRestClient(AppProperties properties) {
        Duration timeout = Duration.ofMillis(properties.scraper().timeoutMs());
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);

        return RestClient.builder()
                .baseUrl(properties.scraper().mlApiBaseUrl())
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent", properties.scraper().userAgent())
                .defaultHeader("Accept", "application/json")
                .defaultHeader("Accept-Language", "pt-BR,pt;q=0.9")
                .build();
    }

    @Bean
    @Qualifier("telegramApiRestClient")
    public RestClient telegramApiRestClient(AppProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(15));

        return RestClient.builder()
                .baseUrl(properties.telegram().apiBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    @Qualifier("telegramPollingRestClient")
    public RestClient telegramPollingRestClient(AppProperties properties) {
        int pollSeconds = Math.max(5, properties.telegram().pollTimeoutSeconds());
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(pollSeconds + 15L));

        return RestClient.builder()
                .baseUrl(properties.telegram().apiBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    @Qualifier("wahaRestClient")
    public RestClient wahaRestClient(AppProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(20));

        return RestClient.builder()
                .baseUrl(properties.waha().normalizedBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
