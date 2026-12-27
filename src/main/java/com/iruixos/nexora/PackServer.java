package com.iruixos.nexora;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One bounded listener serving only the active pack and its compatibility alias. */
final class PackServer implements AutoCloseable {
  private final HttpServer server;
  private final ExecutorService executor;

  PackServer(InetSocketAddress bind, byte[] pack) throws IOException {
    server = HttpServer.create(bind, 32);
    server.createContext("/", exchange -> serve(exchange, pack));
    executor =
        new ThreadPoolExecutor(
            2,
            2,
            0L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32),
            runnable -> {
              Thread thread = new Thread(runnable, "Nexora-Pack-HTTP");
              thread.setDaemon(true);
              return thread;
            });
    server.setExecutor(executor);
    try {
      server.start();
    } catch (RuntimeException failure) {
      close();
      throw failure;
    }
  }

  int port() {
    return server.getAddress().getPort();
  }

  private static void serve(HttpExchange exchange, byte[] data) throws IOException {
    try {
      URI uri = exchange.getRequestURI();
      if (!NexoraResourcePack.packPath(uri.getRawPath()) || uri.getRawQuery() != null) {
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
      if (!method.equals("GET") && !method.equals("HEAD")) {
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        exchange.sendResponseHeaders(405, -1);
        return;
      }
      exchange.getResponseHeaders().set("Content-Type", "application/zip");
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
      if (method.equals("HEAD")) {
        exchange.getResponseHeaders().set("Content-Length", Integer.toString(data.length));
        exchange.sendResponseHeaders(200, -1);
        return;
      }
      exchange.sendResponseHeaders(200, data.length);
      exchange.getResponseBody().write(data);
    } finally {
      exchange.close();
    }
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }
}
