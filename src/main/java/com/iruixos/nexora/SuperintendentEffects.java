package com.iruixos.nexora;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

/** Optional ambient preferences. Cache the API per provider, never a service registration. */
final class SuperintendentEffects {
  private static final String SERVICE = "com.iruixos.superintendent.api.SuperintendentService";
  private static final Predicate<UUID> SKIP = id -> false;
  private final Logger logger;
  private Plugin provider;
  private Binding binding;
  private boolean warned;

  SuperintendentEffects(Logger logger) {
    this.logger = logger;
  }

  record Binding(Class<?> api, Method enabled, Method allowed) {
    Binding(Class<?> api) throws NoSuchMethodException {
      this(
          api,
          api.getMethod("isAmbientAudienceEnabled"),
          api.getMethod("allowsAmbientEffects", UUID.class));
    }
  }

  Predicate<UUID> audience(Server server) {
    Plugin current = server.getPluginManager().getPlugin("Superintendent");
    if (current == null || !current.isEnabled()) {
      provider = null;
      binding = null;
      return null;
    }
    try {
      if (current != provider) {
        provider = current;
        binding = null;
        warned = false;
        binding = new Binding(Class.forName(SERVICE, false, current.getClass().getClassLoader()));
      }
      if (binding == null) return SKIP;
      return audience(binding, server.getServicesManager().load(binding.api()));
    } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
      warn(failure);
      return SKIP;
    }
  }

  Predicate<UUID> audience(Binding api, Object service) throws ReflectiveOperationException {
    if (service == null || !(boolean) api.enabled().invoke(service)) return null;
    return player -> {
      try {
        return (boolean) api.allowed().invoke(service, player);
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
        warn(failure);
        return false;
      }
    };
  }

  private void warn(Throwable failure) {
    if (!warned) {
      warned = true;
      logger.warning(
          "Skipping ambient effects where Superintendent preferences are unavailable: " + failure);
    }
  }
}
