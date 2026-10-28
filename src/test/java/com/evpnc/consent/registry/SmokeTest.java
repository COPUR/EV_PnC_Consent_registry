package com.evpnc.consent.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** End-to-end smoke test: boots the app on a real port and calls it over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SmokeTest {

	@LocalServerPort
	private int port;

	@Test
	void healthEndpointReportsUp() throws Exception {
		HttpResponse<String> response;
		try (HttpClient client = HttpClient.newHttpClient()) {
			URI health = URI.create("http://localhost:" + port + "/actuator/health");
			HttpRequest request = HttpRequest.newBuilder(health)
					.GET()
					.build();
			response = client.send(request, HttpResponse.BodyHandlers.ofString());
		}

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"UP\"");
	}

}
