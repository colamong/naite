package io.github.colamong.naite.example;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.TestDatabase;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ExampleAppTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    @Value("${local.server.port}")
    private int port;

    @TestConfiguration(proxyBeanMethods = false)
    static class OwnSchema {

        @Bean(destroyMethod = "")
        DataSource dataSource() {
            return DATABASE.dataSource();
        }
    }

    private HttpResponse<String> send(String method, String path, String json)
            throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                            .header("Content-Type", "application/json")
                            .method(method, json == null ? BodyPublishers.noBody() : BodyPublishers.ofString(json))
                            .build(),
                    BodyHandlers.ofString());
        }
    }

    @Test
    void savesListsComparesAndRestores() throws Exception {
        assertThat(send("GET", "/", null).body()).contains("Team handbook");
        assertThat(send("GET", "/api/handbook", null).body()).contains("\"version\":4", "Meet your buddy");

        String edit = """
                {"basedOn": 4, "documents": {"a.md": "one\\n"}, "author": "Ada", "message": "Start over"}""";
        assertThat(send("PUT", "/api/handbook", edit).body()).isEqualTo("{\"version\":5}");
        HttpResponse<String> late = send("PUT", "/api/handbook", edit);
        assertThat(late.statusCode()).isEqualTo(409);
        assertThat(late.body()).contains("newer version");

        assertThat(send("GET", "/api/versions", null).body()).contains("\"author\":\"Ada\",\"message\":\"Start over\"");
        assertThat(send("GET", "/api/diff?before=4&after=5", null).body())
                .contains("\"documents\":[\"a.md\",\"on-call.md\",\"onboarding.md\",\"reviews.md\"]", "+one");
        assertThat(send("GET", "/api/diff?before=4&after=99", null).statusCode()).isEqualTo(404);

        String restore = "{\"version\":4,\"basedOn\":5,\"author\":\"Ada\"}";
        assertThat(send("POST", "/api/restore", restore).body()).isEqualTo("{\"version\":6}");
        assertThat(send("GET", "/api/handbook", null).body()).contains("\"version\":6", "Meet your buddy");
        assertThat(send("GET", "/api/diff?before=4&after=6", null).body()).contains("\"documents\":[]");

        String noName = """
                {"basedOn": 6, "documents": {"": "x"}}""";
        assertThat(send("PUT", "/api/handbook", noName).statusCode()).isEqualTo(400);
    }
}
