package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class SuperintendentEffectsTest {
  private final SuperintendentEffects effects =
      new SuperintendentEffects(Logger.getAnonymousLogger());

  record Service(boolean active, UUID reduced) {
    public boolean isAmbientAudienceEnabled() {
      return active;
    }

    public boolean allowsAmbientEffects(UUID player) {
      return !player.equals(reduced);
    }
  }

  @Test
  void preferencesFollowCurrentRegistrationAndRespectOptOut() throws Exception {
    var api = new SuperintendentEffects.Binding(Service.class);
    var player = UUID.randomUUID();
    var audience = effects.audience(api, new Service(true, player));
    assertFalse(audience.test(player));
    assertTrue(audience.test(UUID.randomUUID()));
    assertFalse(audience.test(null)); // A failed preference lookup must not stop future cycles.
    assertNull(effects.audience(api, null));
    assertNull(effects.audience(api, new Service(false, player)));
    assertTrue(effects.audience(api, new Service(true, null)).test(player));
  }

  @Test
  void incompatibleProvidersCannotBeMistakenForAnAudience() {
    assertThrows(
        NoSuchMethodException.class, () -> new SuperintendentEffects.Binding(Object.class));
  }
}
