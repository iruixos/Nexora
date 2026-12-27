package com.iruixos.nexora;

import com.iruixos.superintendent.api.SuperintendentService;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Server;

/** Only loaded when the optional Superintendent plugin is enabled. */
final class SuperintendentEffects {
  private SuperintendentEffects() {}

  static Predicate<UUID> audience(Server server) {
    SuperintendentService service = server.getServicesManager().load(SuperintendentService.class);
    return service != null && service.isAmbientAudienceEnabled()
        ? service::allowsAmbientEffects
        : null;
  }
}
