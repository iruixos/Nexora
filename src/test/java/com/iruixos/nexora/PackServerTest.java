package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PackServerTest {
  private static final String ACTIVE = "/Nexora-Resources.zip";
  private static final String LEGACY = "/Nexora-EventHorizon-Pack.zip";

  @Test
  void listenerServesOnlyTheTwoDocumentedPaths() throws Exception {
    byte[] pack;
    try (var in = getClass().getResourceAsStream(ACTIVE)) {
      assertNotNull(in);
      pack = in.readAllBytes();
    }
    try (var server = new PackServer(new InetSocketAddress("127.0.0.1", 0), pack);
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()) {
      String root = "http://127.0.0.1:" + server.port();
      for (String path : List.of(ACTIVE, LEGACY)) {
        var get = request(client, root + path, "GET");
        assertEquals(200, get.statusCode());
        assertEquals("application/zip", get.headers().firstValue("Content-Type").orElseThrow());
        assertArrayEquals(pack, get.body());
        var head = request(client, root + path, "HEAD");
        assertEquals(200, head.statusCode());
        assertEquals(pack.length, head.headers().firstValueAsLong("Content-Length").orElseThrow());
        assertEquals(0, head.body().length);
      }
      for (String path :
          List.of("/", "/other.zip", ACTIVE + "/extra", LEGACY + ".old", ACTIVE + "?test=1"))
        assertEquals(404, request(client, root + path, "GET").statusCode(), path);
      var post = request(client, root + ACTIVE, "POST");
      assertEquals(405, post.statusCode());
      assertEquals("GET, HEAD", post.headers().firstValue("Allow").orElseThrow());
    }
  }

  private HttpResponse<byte[]> request(HttpClient client, String url, String method)
      throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(5))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build(),
        HttpResponse.BodyHandlers.ofByteArray());
  }

  @Test
  void urlsRequireAnHttpHostAndAUsablePort() {
    assertTrue(NexoraResourcePack.validUrl("https://resources.iruixos.com" + LEGACY));
    assertTrue(NexoraResourcePack.validUrl("http://assets.example.org:25778" + ACTIVE));
    assertFalse(NexoraResourcePack.validUrl(null));
    for (String prefix :
        List.of(
            "ftp://host",
            "https://example.org:0",
            "https://example.org:65536",
            "https://user@host",
            "https://example.org:",
            "https://YOUR-SERVER-IP",
            "http://0.0.0.0")) assertFalse(NexoraResourcePack.validUrl(prefix + ACTIVE), prefix);
    assertEquals("http://example.org:80" + ACTIVE, NexoraResourcePack.autoUrl("example.org", 80));
    for (String ip : List.of("2001:db8::1", "[2001:db8::1]"))
      assertEquals("http://[2001:db8::1]:80" + ACTIVE, NexoraResourcePack.autoUrl(ip, 80));
    for (String host :
        List.of("localhost", "0.0.0.0", "[::]", "bad name", "host/path", "user@site"))
      assertNull(NexoraResourcePack.autoUrl(host, 80));
  }
}
