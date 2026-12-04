package com.iruixos.nexora;

import java.sql.SQLException;

/** The database records the intent before world writes; every transition is safe to retry. */
final class GateLifecycle {
    enum Surface { AIR, WATER, OBSTRUCTED }

    interface Cells {
        boolean solid(String cell);
        Surface read(String cell);
        void write(String cell, Gate.Mode mode);
    }

    private GateLifecycle() {}

    static void reconcile(Gate gate, Gate.Mode target, GateStore store, Cells cells) throws SQLException {
        if (gate.removing()) throw new IllegalStateException("Gate removal has already started");
        boolean conversion = gate.appliedMode != target || gate.state == Gate.State.PENDING;
        // A hard shutdown can save SQLite before Minecraft flushes the edited chunk.
        // On the first loaded observation, replay only a recognized portal surface.
        boolean replay = conversion || gate.verifyLoadedSurface || gate.state==Gate.State.SUSPENDED;
        if (conversion) store.persist(gate, Gate.State.PENDING, gate.appliedMode);
        Gate.State unavailable = conversion ? Gate.State.PENDING : Gate.State.SUSPENDED;
        for (String cell : gate.boundary) {
            if (!cells.solid(cell)) {
                store.persist(gate, unavailable, gate.appliedMode);
                return;
            }
        }
        Surface expected = target == Gate.Mode.WATER ? Surface.WATER : Surface.AIR;
        for (String cell : gate.cells) {
            Surface actual = cells.read(cell);
            if (actual == Surface.OBSTRUCTED || (!replay && actual != expected)) {
                store.persist(gate, unavailable, gate.appliedMode);
                return;
            }
        }
        if (replay) {
            for (String cell : gate.cells) {
                if (cells.read(cell) != expected) cells.write(cell, target);
            }
        }
        store.persist(gate, Gate.State.ACTIVE, target);
        gate.verifyLoadedSurface=false;
    }
}
